package ma.atlaswings.backoffice.payment;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.mail.MailSender;
import ma.atlaswings.backoffice.product.PaymentRules;
import ma.atlaswings.backoffice.product.ProductRequest;
import ma.atlaswings.backoffice.publicform.PublicFormException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.HtmlUtils;

/**
 * Online payment (design/batch-11-payments/api-contract.md): starts a Stripe Checkout for new form bookings
 * (AWAITING_PAYMENT, seats held), handles the webhook (paid = CONFIRMED, expired = CANCELLED, refunds) once per
 * event, and cancels unpaid bookings when their time to pay is over.
 */
@Service
public class OnlinePaymentService {

	private static final Logger logger = LoggerFactory.getLogger(OnlinePaymentService.class);

	static final String CURRENCY = "EUR";

	private static final String TARGET = "BOOKING";

	private final JdbcTemplate jdbc;

	private final PaymentGateway gateway;

	private final AuditLog auditLog;

	private final MailSender mail;

	private final Clock clock;

	private final JsonMapper json = JsonMapper.builder().build();

	private final SecureRandom random = new SecureRandom();

	private final ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.product.ProductCalendarService> calendar;

	/** Batch 22: the owner's email templates. */
	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.mail.templates.EmailTemplateService> templates;

	/** Batch 22: the owner's version of an email when there is one (it never stops the email). */
	private MailMessage templated(String key, Map<String, String> values, MailMessage standard) {
		ma.atlaswings.backoffice.mail.templates.EmailTemplateService t = this.templates.getIfAvailable();
		if (t == null) {
			return standard;
		}
		return t.override(key, values, Map.of())
			.map((r) -> new MailMessage(standard.to(), r.subject(), r.html(), r.text()))
			.orElse(standard);
	}

	public OnlinePaymentService(JdbcTemplate jdbc, PaymentGateway gateway, AuditLog auditLog, MailSender mail,
			Clock clock, ma.atlaswings.backoffice.booking.BookingEmails bookingEmails,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.product.ProductCalendarService> calendar,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.mail.templates.EmailTemplateService> templates) {
		this.templates = templates;
		this.calendar = calendar;
		this.bookingEmails = bookingEmails;
		this.jdbc = jdbc;
		this.gateway = gateway;
		this.auditLog = auditLog;
		this.mail = mail;
		this.clock = clock;
	}

	// ---------------------------------------------------------------- starting a payment

	/**
	 * Checks a request's "payment" choice before anything is saved. @return null = fine (or no payment asked),
	 * else the reason code for reasons.payment: not_available, full_not_allowed or invalid
	 */
	public static String check(String choice, boolean available, ProductRequest.Payment effective) {
		if (choice == null) {
			return null;
		}
		if (!"deposit".equals(choice) && !"full".equals(choice)) {
			return "invalid";
		}
		if (!available || effective == null || "none".equals(effective.depositType())) {
			return "not_available";
		}
		if ("full".equals(choice) && !PaymentRules.fullAllowed(effective)) {
			return "full_not_allowed";
		}
		return null;
	}

	/**
	 * The bookings wait for their payment (AWAITING_PAYMENT) and a Stripe Checkout opens for the deposit (or the
	 * whole total). One session for all the bookings (a transfer round trip). Stripe failing: the bookings are
	 * cancelled and 502 payment_unavailable.
	 * @param bookingIds in order (the outbound leg first)
	 * @param total the total of all the bookings
	 * @param formUrl the form's site (return URLs: ?paid=REF, ?cancelled=REF&token=...)
	 */
	// The cancel on a Stripe failure must stay saved (the booking form saved the booking before).
	@Transactional(noRollbackFor = PublicFormException.class)
	public Start start(List<UUID> bookingIds, String reference, String choice, ProductRequest.Payment effective,
			BigDecimal total, String customerEmail, String description, String formUrl, int minutes) {
		BigDecimal amount = "full".equals(choice) ? total.setScale(2, RoundingMode.HALF_UP)
				: PaymentRules.deposit(effective, total);
		if (amount == null || amount.signum() <= 0) {
			return null;
		}
		Instant now = this.clock.instant();
		// Whole seconds (Stripe's unit): a repeated request gets the same value back from the database.
		Instant expiresAt = now.plusSeconds(Math.max(30, minutes) * 60L).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		String token = token();
		String base = (formUrl != null && !formUrl.isBlank()) ? formUrl.strip() : "https://book.atlaswings.ma";
		String sep = base.contains("?") ? "&" : "?";
		for (UUID id : bookingIds) {
			this.jdbc.update("UPDATE bookings SET status = 'AWAITING_PAYMENT' WHERE id = ? AND status = 'NEW'", id);
		}
		Map<String, String> metadata = new LinkedHashMap<>();
		metadata.put("reference", reference);
		metadata.put("bookingIds", String.join(",", bookingIds.stream().map(UUID::toString).toList()));
		PaymentGateway.Checkout checkout;
		try {
			checkout = this.gateway.createCheckout(amount, description, customerEmail, reference,
					base + sep + "paid=" + reference, base + sep + "cancelled=" + reference + "&token=" + token,
					expiresAt, metadata);
		}
		catch (PaymentGateway.PaymentException ex) {
			logger.warn("Online payment: Stripe did not create the session for {} ({})", reference,
					(ex.getCause() != null) ? ex.getCause().getClass().getSimpleName() : "error");
			for (UUID id : bookingIds) {
				cancelBooking(id, "payment_failed");
			}
			throw new PublicFormException(HttpStatus.BAD_GATEWAY, "payment_unavailable",
					"Online payment is not available right now. Please try again or send a request.");
		}
		this.jdbc.update("""
				INSERT INTO payment_checkouts (id, kind, stripe_session_id, url, booking_ids, amount, choice, status,
				                               cancel_token, expires_at, created_at)
				VALUES (?, 'form', ?, ?, ?, ?, ?, 'open', ?, ?, ?)""", UUID.randomUUID(), checkout.sessionId(),
				checkout.url(), bookingIds.toArray(new UUID[0]), amount, choice, token, Timestamp.from(expiresAt),
				Timestamp.from(now));
		return new Start(checkout.url(), amount, CURRENCY, choice, expiresAt);
	}

	/**
	 * What the form gets: checkoutUrl (Stripe Checkout: the transfer form) or clientSecret + mode (the booking form's
	 * own card fields, batch 14).
	 */
	public record Start(@JsonInclude(JsonInclude.Include.NON_NULL) String checkoutUrl, BigDecimal amount,
			String currency, String choice, Instant expiresAt,
			@JsonInclude(JsonInclude.Include.NON_NULL) String clientSecret,
			@JsonInclude(JsonInclude.Include.NON_NULL) String mode) {

		public Start(String checkoutUrl, BigDecimal amount, String currency, String choice, Instant expiresAt) {
			this(checkoutUrl, amount, currency, choice, expiresAt, null, null);
		}

	}

	/**
	 * The booking form pays on its own page (batch 14, design/batch-14/onpage-payment-contract.md): the bookings
	 * wait for their payment (AWAITING_PAYMENT, seats held) and one PaymentIntent is made for the deposit (or the
	 * whole total); the form confirms it with Stripe.js. Stripe failing: the bookings are cancelled and 502
	 * payment_unavailable.
	 */
	@Transactional(noRollbackFor = PublicFormException.class)
	public Start startIntent(List<UUID> bookingIds, String reference, String choice, ProductRequest.Payment effective,
			BigDecimal total, String customerEmail, String description, Instant deadline) {
		BigDecimal amount = "full".equals(choice) ? total.setScale(2, RoundingMode.HALF_UP)
				: PaymentRules.deposit(effective, total);
		if (amount == null || amount.signum() <= 0) {
			return null;
		}
		Instant now = this.clock.instant();
		Instant expiresAt = deadline.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		for (UUID id : bookingIds) {
			this.jdbc.update("UPDATE bookings SET status = 'AWAITING_PAYMENT' WHERE id = ? AND status = 'NEW'", id);
		}
		Map<String, String> metadata = new LinkedHashMap<>();
		metadata.put("reference", reference);
		metadata.put("bookingIds", String.join(",", bookingIds.stream().map(UUID::toString).toList()));
		metadata.put("choice", choice);
		PaymentGateway.Intent intent;
		try {
			intent = this.gateway.createIntent(amount, description, customerEmail, metadata);
		}
		catch (PaymentGateway.PaymentException ex) {
			logger.warn("Online payment: Stripe did not create the payment for {} ({})", reference,
					(ex.getCause() != null) ? ex.getCause().getClass().getSimpleName() : "error");
			for (UUID id : bookingIds) {
				cancelBooking(id, "payment_failed");
			}
			throw new PublicFormException(HttpStatus.BAD_GATEWAY, "payment_unavailable",
					"Online payment is not available right now. Please try again or send a request.");
		}
		this.jdbc.update("""
				INSERT INTO payment_checkouts (id, kind, stripe_session_id, url, booking_ids, amount, choice, status,
				                               cancel_token, expires_at, created_at)
				VALUES (?, 'intent', ?, NULL, ?, ?, ?, 'open', ?, ?, ?)""", UUID.randomUUID(), intent.id(),
				bookingIds.toArray(new UUID[0]), amount, choice, token(), Timestamp.from(expiresAt),
				Timestamp.from(now));
		return new Start(null, amount, CURRENCY, choice, expiresAt, intent.clientSecret(), this.gateway.mode());
	}

	// ---------------------------------------------------------------- the client cancels, the form polls

	/**
	 * Cancel from the payment page's "back" link: the bookings still awaiting payment are cancelled at once.
	 * @throws PublicFormException 404 payment_not_found (wrong token, or nothing to cancel)
	 */
	@Transactional
	public Map<String, Object> cancel(String reference, String token) {
		if (reference == null || token == null || reference.isBlank() || token.isBlank()) {
			throw notFound();
		}
		List<Map<String, Object>> found = this.jdbc.queryForList("""
				SELECT c.id, c.kind, c.stripe_session_id, c.booking_ids FROM payment_checkouts c
				WHERE c.cancel_token = ? AND c.status = 'open'
				  AND EXISTS (SELECT 1 FROM bookings b WHERE b.id = ANY (c.booking_ids) AND b.reference = ?)
				FOR UPDATE""", token.strip(), reference.strip());
		if (found.isEmpty()) {
			throw notFound();
		}
		Map<String, Object> checkout = found.get(0);
		this.jdbc.update("UPDATE payment_checkouts SET status = 'cancelled' WHERE id = ?", checkout.get("id"));
		for (UUID id : ids(checkout.get("booking_ids"))) {
			cancelBooking(id, "payment_cancelled");
		}
		endAtStripe((String) checkout.get("kind"), (String) checkout.get("stripe_session_id"));
		return Map.of("reference", reference.strip(), "status", "CANCELLED");
	}

	/** The booking's status for the "Booked" page (no personal data). @throws PublicFormException 404 */
	@Transactional(readOnly = true)
	public Map<String, Object> status(String reference) {
		List<Map<String, Object>> found = (reference == null) ? List.of() : this.jdbc.queryForList(
				"SELECT reference, status, payment_status FROM bookings WHERE reference = ?", reference.strip());
		if (found.isEmpty()) {
			throw notFound();
		}
		Map<String, Object> row = found.get(0);
		return Map.of("reference", row.get("reference"), "status", row.get("status"), "paymentStatus",
				row.get("payment_status"));
	}

	// ---------------------------------------------------------------- the webhook

	/**
	 * A Stripe event, verified, handled once. @return what happened (for the log)
	 * @throws PublicFormException 503 payments_unavailable (no webhook secret), 400 invalid_signature
	 */
	@Transactional
	public String webhook(String payload, String signature) {
		if (!this.gateway.webhookReady()) {
			throw new PublicFormException(HttpStatus.SERVICE_UNAVAILABLE, "payments_unavailable",
					"Online payment is not set up on this server");
		}
		try {
			this.gateway.verifyWebhook(payload, (signature != null) ? signature : "");
		}
		catch (PaymentGateway.PaymentException ex) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "invalid_signature", "Invalid signature");
		}
		JsonNode event = this.json.readTree(payload);
		String id = event.path("id").asString("");
		String type = event.path("type").asString("");
		if (id.isEmpty()) {
			return "no id";
		}
		int fresh = this.jdbc.update("""
				INSERT INTO stripe_events (id, type, received_at) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING""",
				id, type, Timestamp.from(this.clock.instant()));
		if (fresh == 0) {
			return "already handled";
		}
		JsonNode object = event.path("data").path("object");
		return switch (type) {
			case "checkout.session.completed", "checkout.session.async_payment_succeeded" -> paid(object);
			case "checkout.session.expired", "checkout.session.async_payment_failed" -> expired(
					object.path("id").asString(""), "payment_expired");
			case "payment_intent.succeeded" -> paidIntent(object);
			case "payment_intent.payment_failed" -> failedIntent(object);
			case "payment_intent.canceled" -> expired(object.path("id").asString(""), "payment_cancelled");
			case "charge.refunded" -> refunded(object);
			default -> "ignored";
		};
	}

	/**
	 * Paid: the amount on the bookings (each leg's deposit first, then outbound first up to each total, the rest on
	 * the last), CONFIRMED, the confirmation email.
	 */
	private String paid(JsonNode session) {
		if (!"paid".equals(session.path("payment_status").asString(""))) {
			return "not paid yet";
		}
		String intent = session.path("payment_intent").isString() ? session.path("payment_intent").asString() : null;
		return paid(session.path("id").asString(""), session.path("amount_total").asLong(0), intent, true);
	}

	/**
	 * The booking form's PaymentIntent succeeded (batch 14). PaymentIntents made by a Checkout (links, transfer
	 * form) are not in payment_checkouts under their own id: their checkout.session.completed counts, not this.
	 */
	private String paidIntent(JsonNode intent) {
		if (!"succeeded".equals(intent.path("status").asString(""))) {
			return "not paid yet";
		}
		String id = intent.path("id").asString("");
		return paid(id, intent.path("amount_received").asLong(0), id, false);
	}

	/** A card was refused: the booking keeps waiting (the customer may try another card until the time is over). */
	private String failedIntent(JsonNode intent) {
		List<Map<String, Object>> found = this.jdbc.queryForList("""
				SELECT booking_ids FROM payment_checkouts WHERE stripe_session_id = ? AND kind = 'intent'
				  AND status = 'open'""", intent.path("id").asString(""));
		if (found.isEmpty()) {
			return "unknown payment intent";
		}
		String why = intent.path("last_payment_error").path("code").asString("");
		for (UUID id : ids(found.get(0).get("booking_ids"))) {
			this.auditLog.record(AuditAction.BOOKING_PAYMENT_CHANGED, null, TARGET, id, null,
					Map.of("warning", "card payment failed" + (why.isEmpty() ? "" : " (" + why + ")")
							+ ": the client may try again"));
		}
		return "failed";
	}

	/** Paid: a Checkout session, or the booking form's PaymentIntent (id = the PaymentIntent). cents = the amount. */
	private String paid(String sessionId, long cents, String intent, boolean isSession) {
		List<Map<String, Object>> found = this.jdbc.queryForList(
				"SELECT id, booking_ids, status FROM payment_checkouts WHERE stripe_session_id = ? FOR UPDATE", sessionId);
		if (found.isEmpty()) {
			return isSession ? "unknown session" : "unknown payment intent";
		}
		Map<String, Object> checkout = found.get(0);
		if ("paid".equals(checkout.get("status"))) {
			return "already paid";
		}
		this.jdbc.update("UPDATE payment_checkouts SET status = 'paid' WHERE id = ?", checkout.get("id"));
		BigDecimal left = BigDecimal.valueOf(cents).movePointLeft(2);
		List<UUID> ids = new ArrayList<>();
		List<Map<String, Object>> rows = new ArrayList<>();
		for (UUID id : ids(checkout.get("booking_ids"))) {
			Map<String, Object> b = booking(id);
			if (b != null) {
				ids.add(id);
				rows.add(b);
			}
		}
		BigDecimal[] shares = shares(rows, left);
		// Batch 16b: how it was paid (card, Google Pay, Apple Pay…), read once from Stripe.
		PaymentGateway.PaymentDetails how = (intent != null) ? this.gateway.paymentDetails(intent) : null;
		boolean formBooking = false;
		boolean cancelled = false;
		boolean revived = false;
		for (int i = 0; i < ids.size(); i++) {
			UUID id = ids.get(i);
			Map<String, Object> b = rows.get(i);
			BigDecimal total = (BigDecimal) b.get("total");
			BigDecimal paid = (BigDecimal) b.get("amount_paid");
			BigDecimal share = shares[i];
			BigDecimal nowPaid = paid;
			if (share.signum() > 0) {
				recordPayment(id, "payment", share, isSession ? sessionId : null, intent, null, how);
				nowPaid = paid.add(share).min(total);
				moveAmount(id, b, nowPaid);
			}
			String status = (String) b.get("status");
			formBooking |= "AWAITING_PAYMENT".equals(status);
			BigDecimal deposit = (BigDecimal) b.get("deposit_due");
			// A form booking awaiting payment, or a NEW booking paid by link up to its deposit: confirmed.
			if ("AWAITING_PAYMENT".equals(status)
					|| ("NEW".equals(status) && deposit != null && nowPaid.compareTo(deposit) >= 0)) {
				this.jdbc.update("UPDATE bookings SET status = 'CONFIRMED', updated_at = ? WHERE id = ?",
						Timestamp.from(this.clock.instant()), id);
				this.auditLog.record(AuditAction.BOOKING_CONFIRMED, null, TARGET, id, Map.of("status", status),
						Map.of("status", "CONFIRMED", "reason", "paid online"));
			}
			else if ("CANCELLED".equals(status) && !isSession && intent != null
					&& LATE_REASONS.contains(String.valueOf(b.get("cancel_reason")))) {
				// Batch 16: paid just after the time to pay ran out (the cancel came too late).
				if (lateSuccess(id, b, intent)) {
					revived = true;
				}
				else {
					cancelled = true;
				}
			}
			else if ("CANCELLED".equals(status)) {
				cancelled = true;
				logger.warn("Online payment: booking {} was paid after it was cancelled (refund it in Stripe)",
						b.get("reference"));
				this.auditLog.record(AuditAction.BOOKING_PAYMENT_CHANGED, null, TARGET, id, null,
						Map.of("warning", "paid online after the booking was cancelled: refund it in Stripe"));
			}
		}
		// Batch 15: the receipt to the customer (as before, on every payment), and "New booking" to the staff
		// when a form booking got paid (not for a payment that came after the cancel: refund it).
		if (!ids.isEmpty() && !cancelled) {
			if (formBooking || revived) {
				this.bookingEmails.customerAndStaff(ids.get(0));
			}
			else {
				this.bookingEmails.customer(ids.get(0));
			}
		}
		return "paid";
	}

	/** Not paid in time (or failed): the bookings still awaiting payment are cancelled, seats freed. */
	private String expired(String sessionId, String reason) {
		List<Map<String, Object>> found = this.jdbc.queryForList("""
				SELECT id, kind, booking_ids FROM payment_checkouts WHERE stripe_session_id = ? AND status = 'open'
				FOR UPDATE""", sessionId);
		if (found.isEmpty()) {
			return "not open";
		}
		this.jdbc.update("UPDATE payment_checkouts SET status = 'expired' WHERE id = ?", found.get(0).get("id"));
		// A staff payment link that runs out changes nothing on the booking.
		if (!"link".equals(found.get(0).get("kind"))) {
			for (UUID id : ids(found.get(0).get("booking_ids"))) {
				cancelBooking(id, reason);
			}
		}
		return "expired";
	}

	/** A refund made in Stripe: the newly refunded part is recorded and taken off the amount paid. */
	private String refunded(JsonNode charge) {
		String intent = charge.path("payment_intent").isString() ? charge.path("payment_intent").asString() : null;
		String chargeId = charge.path("id").asString("");
		if (intent == null) {
			return "no payment intent";
		}
		List<Map<String, Object>> payments = this.jdbc.queryForList("""
				SELECT booking_id, amount, stripe_session_id FROM booking_payments
				WHERE stripe_payment_intent = ? AND kind = 'payment' ORDER BY created_at DESC""", intent);
		if (payments.isEmpty()) {
			return "unknown payment";
		}
		BigDecimal refundedTotal = BigDecimal.valueOf(charge.path("amount_refunded").asLong(0)).movePointLeft(2);
		BigDecimal already = this.jdbc.queryForObject("""
				SELECT coalesce(sum(amount), 0) FROM booking_payments WHERE stripe_payment_intent = ? AND kind = 'refund'""",
				BigDecimal.class, intent);
		BigDecimal left = refundedTotal.subtract((already != null) ? already : BigDecimal.ZERO);
		for (Map<String, Object> payment : payments) {
			if (left.signum() <= 0) {
				break;
			}
			UUID id = (UUID) payment.get("booking_id");
			BigDecimal share = left.min((BigDecimal) payment.get("amount"));
			left = left.subtract(share);
			recordPayment(id, "refund", share, (String) payment.get("stripe_session_id"), intent, chargeId);
			Map<String, Object> b = booking(id);
			if (b != null) {
				moveAmount(id, b, ((BigDecimal) b.get("amount_paid")).subtract(share).max(BigDecimal.ZERO));
			}
		}
		return "refunded";
	}

	/** Batch 16: a PaymentIntent still being paid at the deadline (3-D Secure open, processing) gets this long more. */
	static final java.time.Duration GRACE = java.time.Duration.ofMinutes(5);

	/** The Stripe statuses that wait for the grace (a "succeeded" one: its webhook is on the way). */
	private static final java.util.Set<String> STILL_PAYING = java.util.Set.of("processing", "requires_action",
			"succeeded");

	/** Why a booking was cancelled for its time to pay (a late payment may bring it back, batch 16). */
	private static final java.util.Set<String> LATE_REASONS = java.util.Set.of("payment_expired", "payment_cancelled");

	/**
	 * Every 30 s (batch 16; was 1 min): open sessions and PaymentIntents past their time to pay = expired, the
	 * bookings cancelled, the PaymentIntent cancelled at Stripe (the card can't be charged any more). A
	 * PaymentIntent still processing or in 3-D Secure waits up to GRACE more.
	 */
	@Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
	@Transactional
	public void expireOverdue() {
		Instant now = this.clock.instant();
		List<Map<String, Object>> overdue = this.jdbc.queryForList(
				"SELECT kind, stripe_session_id, expires_at FROM payment_checkouts WHERE status = 'open' AND expires_at < ?",
				Timestamp.from(now));
		for (Map<String, Object> row : overdue) {
			String session = (String) row.get("stripe_session_id");
			String kind = (String) row.get("kind");
			Instant deadline = ((Timestamp) row.get("expires_at")).toInstant();
			if ("intent".equals(kind) && now.isBefore(deadline.plus(GRACE))
					&& STILL_PAYING.contains(String.valueOf(this.gateway.intentStatus(session)))) {
				continue;
			}
			expired(session, "payment_expired");
			endAtStripe(kind, session);
		}
	}

	/**
	 * A booking cancelled because its time to pay ran out, then paid (batch 16): seats still free → CONFIRMED again
	 * (true: the normal emails follow); else a full refund, an email to the customer and a notice to the staff.
	 */
	private boolean lateSuccess(UUID id, Map<String, Object> b, String intent) {
		UUID productId = (UUID) b.get("product_id");
		UUID optionId = (UUID) b.get("option_id");
		java.time.LocalDate date = ((java.sql.Date) b.get("trip_date")).toLocalDate();
		int seats = ((Number) b.get("seats")).intValue();
		this.jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class,
				"spots:" + productId + ":" + optionId + ":" + date);
		Integer limit = this.calendar.getObject().productDay(productId, optionId, date, (UUID) b.get("brand_id"))
			.seatsLimit();
		Long booked = this.jdbc.queryForObject("""
				SELECT coalesce(sum(seats), 0) FROM bookings WHERE product_id = ? AND option_id = ? AND trip_date = ?
				  AND status <> 'CANCELLED'""", Long.class, productId, optionId, java.sql.Date.valueOf(date));
		Long held = this.jdbc.queryForObject(ma.atlaswings.backoffice.product.HoldScope.SEATS_ONE_DAY, Long.class,
				productId, optionId, java.sql.Date.valueOf(date), Timestamp.from(this.clock.instant()), "");
		long taken = ((booked != null) ? booked : 0) + ((held != null) ? held : 0);
		String reference = (String) b.get("reference");
		if (limit == null || taken + seats <= limit) {
			this.jdbc.update("""
					UPDATE bookings SET status = 'CONFIRMED', cancel_reason = NULL, cancel_note = NULL, cancelled_at = NULL,
					       cancelled_by = NULL, updated_at = ? WHERE id = ?""", Timestamp.from(this.clock.instant()), id);
			this.auditLog.record(AuditAction.BOOKING_CONFIRMED, null, TARGET, id, Map.of("status", "CANCELLED"),
					Map.of("status", "CONFIRMED", "reason", "paid just after the time to pay; the seats were still free"));
			logger.info("Online payment: booking {} was paid late and its seats were free: confirmed", reference);
			return true;
		}
		this.auditLog.record(AuditAction.BOOKING_PAYMENT_CHANGED, null, TARGET, id, null,
				Map.of("warning", "paid after the time to pay, the seats were taken: refunded in full automatically"));
		logger.warn("Online payment: booking {} was paid late and its seats were taken: refunding it", reference);
		String email = (String) b.get("customer_email");
		afterCommit(() -> {
			boolean refunded = this.gateway.refund(intent);
			if (!refunded) {
				logger.error("Online payment: the automatic refund of booking {} failed: refund it in Stripe", reference);
			}
			lateMails(reference, email, refunded);
		});
		return false;
	}

	/** The customer: "we could not keep your spot, full refund"; the staff: what happened. */
	/** The payment link email's HTML (batch 22: also its default template). */
	public static String paymentLinkHtml(String name, String amount, String reference, String product, String url,
			String expiresAt) {
		return """
				<p>Hello %s,</p>
				<p>Here is the link to pay <b>%s EUR</b> for your booking <b>%s</b> (%s):</p>
				<p><a href="%s">Pay now</a></p>
				<p>The link works until %s (UTC).</p>
				<p>Thank you,<br>Atlas Wings</p>
				""".formatted(HtmlUtils.htmlEscape(name), amount, reference, HtmlUtils.htmlEscape(product),
				HtmlUtils.htmlEscape(url), expiresAt);
	}

	/** The late-payment email to the customer (text; the HTML is made from it). Batch 22: also its default template. */
	public static String lateCustomerText(String reference) {
		return """
				Hello,

				Your payment for booking %s arrived just after the time to pay ended, and the spots were 						taken in the meantime. We could not keep your booking, so we refunded your payment in full. 						The refund can take 5 to 10 days to show on your card.

				We are sorry. You can book again on our website.
				""".formatted(reference);
	}

	/** The late-payment note to the staff. */
	public static String lateStaffNote(String reference, boolean refunded) {
		return "Booking " + reference + " was paid after its time to pay ended and its seats were taken. "
				+ lateRefundSentence(refunded);
	}

	public static String lateRefundSentence(boolean refunded) {
		return refunded ? "The payment was refunded in full automatically."
				: "The automatic refund FAILED: refund it in Stripe now.";
	}

	private void lateMails(String reference, String email, boolean refunded) {
		try {
			if (email != null && !email.isBlank()) {
				String text = lateCustomerText(reference);
				this.mail.send(templated("late_payment_customer", Map.of("booking.reference", reference),
						new MailMessage(email, "We could not keep your booking " + reference,
								"<p>" + HtmlUtils.htmlEscape(text).replace("\n\n", "</p><p>") + "</p>", text)));
			}
			String note = lateStaffNote(reference, refunded);
			for (String to : this.bookingEmails.staffEmails()) {
				this.mail.send(templated("late_payment_staff", Map.of("booking.reference", reference, "refund.status",
						refunded ? "refunded" : "to refund", "refund.sentence", lateRefundSentence(refunded)),
						new MailMessage(to, "Late payment " + (refunded ? "refunded" : "to refund") + ": " + reference,
								"<p>" + HtmlUtils.htmlEscape(note) + "</p>", note)));
			}
		}
		catch (RuntimeException ex) {
			logger.warn("Online payment: a late-payment email was not sent ({})", ex.getClass().getSimpleName());
		}
	}

	/** After the commit: the Checkout session expired, or the PaymentIntent cancelled (best effort). */
	private void endAtStripe(String kind, String id) {
		if ("intent".equals(kind)) {
			afterCommit(() -> this.gateway.cancelIntent(id));
		}
		else {
			afterCommit(() -> this.gateway.expire(id));
		}
	}

	/**
	 * How a paid amount is split over the bookings: first what is left of each deposit, then what is left of each
	 * total (in order), anything more on the last one.
	 */
	static BigDecimal[] shares(List<Map<String, Object>> bookings, BigDecimal amount) {
		BigDecimal[] shares = new BigDecimal[bookings.size()];
		java.util.Arrays.fill(shares, BigDecimal.ZERO);
		BigDecimal left = amount;
		for (String upTo : List.of("deposit_due", "total")) {
			for (int i = 0; i < bookings.size() && left.signum() > 0; i++) {
				Map<String, Object> b = bookings.get(i);
				BigDecimal limit = (BigDecimal) b.get(upTo);
				if (limit == null) {
					continue;
				}
				BigDecimal open = limit.subtract((BigDecimal) b.get("amount_paid")).subtract(shares[i]).max(BigDecimal.ZERO);
				BigDecimal take = left.min(open);
				shares[i] = shares[i].add(take);
				left = left.subtract(take);
			}
		}
		if (left.signum() > 0 && shares.length > 0) {
			shares[shares.length - 1] = shares[shares.length - 1].add(left);
		}
		return shares;
	}

	// ---------------------------------------------------------------- payment links (staff, existing bookings)

	/**
	 * A payment link for an existing booking (phone / email clients): a Stripe Checkout valid 24 h. A new link
	 * ends the open one. amount "deposit" = what is left of the deposit, "balance" = what is left to pay, or a
	 * number (0.01 up to what is left).
	 * @throws ApiException 400 invalid_payment_link / booking_cancelled / nothing_to_pay, 404, 503 payments_unavailable,
	 * 502 payment_unavailable
	 */
	@Transactional
	public Link createLink(UUID actorId, UUID bookingId, JsonNode body) {
		if (!this.gateway.available()) {
			throw new ma.atlaswings.backoffice.common.ApiException(HttpStatus.SERVICE_UNAVAILABLE, "payments_unavailable",
					"Online payment is not set up on this server");
		}
		Map<String, Object> b = linkBooking(bookingId);
		BigDecimal total = (BigDecimal) b.get("total");
		BigDecimal paid = (BigDecimal) b.get("amount_paid");
		BigDecimal left = total.subtract(paid);
		if (left.signum() <= 0) {
			throw badRequest("nothing_to_pay", "Nothing is left to pay on this booking.", "amount: nothing left to pay");
		}
		JsonNode given = (body != null && body.isObject()) ? body.get("amount") : null;
		BigDecimal amount;
		String choice;
		if (given != null && given.isString() && "deposit".equals(given.asString())) {
			amount = ((BigDecimal) b.get("deposit_due")).subtract(paid);
			choice = "deposit";
			if (amount.signum() <= 0) {
				throw badRequest("invalid_payment_link", "The link is not valid", "amount: the deposit is already paid");
			}
		}
		else if (given != null && given.isString() && "balance".equals(given.asString())) {
			amount = left;
			choice = "balance";
		}
		else if (given != null && given.isNumber()) {
			amount = given.decimalValue();
			choice = "amount";
			if (amount.signum() <= 0 || amount.compareTo(left) > 0 || amount.stripTrailingZeros().scale() > 2) {
				throw badRequest("invalid_payment_link", "The link is not valid",
						"amount: 0.01 to " + left.toPlainString() + " EUR, 2 decimals at most");
			}
		}
		else {
			throw badRequest("invalid_payment_link", "The link is not valid",
					"amount: \"deposit\", \"balance\" or a number of EUR");
		}
		amount = amount.setScale(2, RoundingMode.HALF_UP);
		endOpenLink(actorId, bookingId, false);
		Instant now = this.clock.instant();
		// Stripe allows up to 24 h; a minute less so the session is always accepted.
		Instant expiresAt = now.plusSeconds(24 * 3600 - 60);
		String reference = (String) b.get("reference");
		String base = formUrl(bookingId);
		String sep = base.contains("?") ? "&" : "?";
		PaymentGateway.Checkout checkout;
		try {
			checkout = this.gateway.createCheckout(amount, b.get("product") + " (" + reference + ")",
					(String) b.get("customer_email"), reference, base + sep + "paid=" + reference,
					base + sep + "payment=cancelled&reference=" + reference, expiresAt,
					Map.of("reference", reference, "bookingIds", bookingId.toString(), "kind", "link"));
		}
		catch (PaymentGateway.PaymentException ex) {
			throw new ma.atlaswings.backoffice.common.ApiException(HttpStatus.BAD_GATEWAY, "payment_unavailable",
					"Stripe did not make the link. Try again.");
		}
		this.jdbc.update("""
				INSERT INTO payment_checkouts (id, kind, stripe_session_id, url, booking_ids, amount, choice, status,
				                               cancel_token, expires_at, created_at, created_by)
				VALUES (?, 'link', ?, ?, ?, ?, ?, 'open', ?, ?, ?, ?)""", UUID.randomUUID(), checkout.sessionId(),
				checkout.url(), new UUID[] { bookingId }, amount, choice, token(), Timestamp.from(expiresAt),
				Timestamp.from(now), actorId);
		this.auditLog.record(AuditAction.BOOKING_PAYMENT_LINK_CREATED, actorId, TARGET, bookingId, null,
				Map.of("amount", amount.toPlainString(), "choice", choice, "expiresAt", expiresAt.toString()));
		return new Link(checkout.url(), amount, CURRENCY, choice, expiresAt);
	}

	/** Cancels the booking's open link. @throws ApiException 404 payment_link_not_found */
	@Transactional
	public void cancelLink(UUID actorId, UUID bookingId) {
		linkBooking(bookingId);
		if (!endOpenLink(actorId, bookingId, true)) {
			throw new ma.atlaswings.backoffice.common.ApiException(HttpStatus.NOT_FOUND, "payment_link_not_found",
					"This booking has no open payment link");
		}
	}

	/**
	 * Emails the open link to the client (best effort, after commit).
	 * @throws ApiException 404 payment_link_not_found, 400 no_email
	 */
	@Transactional
	public Map<String, Object> sendLink(UUID actorId, UUID bookingId) {
		Map<String, Object> b = linkBooking(bookingId);
		Link link = openLink(bookingId);
		if (link == null) {
			throw new ma.atlaswings.backoffice.common.ApiException(HttpStatus.NOT_FOUND, "payment_link_not_found",
					"This booking has no open payment link");
		}
		String to = (String) b.get("customer_email");
		if (to == null || to.isBlank()) {
			throw badRequest("no_email", "The client has no email address.", "customer.email: required to send the link");
		}
		String reference = (String) b.get("reference");
		String text = """
				Hello %s,

				Here is the link to pay %s EUR for your booking %s (%s):
				%s

				The link works until %s (UTC).

				Thank you,
				Atlas Wings
				""".formatted(b.get("customer_name"), link.amount().toPlainString(), reference, b.get("product"),
				link.url(), link.expiresAt());
		String html = paymentLinkHtml(String.valueOf(b.get("customer_name")), link.amount().toPlainString(), reference,
				String.valueOf(b.get("product")), link.url(), String.valueOf(link.expiresAt()));
		Map<String, String> values = new java.util.LinkedHashMap<>();
		values.put("customer.name", String.valueOf(b.get("customer_name")));
		values.put("payment.amount", link.amount().toPlainString());
		values.put("booking.reference", reference);
		values.put("booking.product", String.valueOf(b.get("product")));
		values.put("payment.url", link.url());
		values.put("payment.expiresAt", String.valueOf(link.expiresAt()));
		MailMessage message = templated("payment_link", values,
				new MailMessage(to, "Payment link for your Atlas Wings booking " + reference, html, text));
		afterCommit(() -> {
			try {
				this.mail.send(message);
			}
			catch (RuntimeException ex) {
				logger.warn("Payment link: the email for {} was not sent", reference);
			}
		});
		this.auditLog.record(AuditAction.BOOKING_PAYMENT_LINK_SENT, actorId, TARGET, bookingId, null, Map.of("to", to));
		return Map.of("sentTo", to);
	}

	/** The booking's open (not expired) payment link, or null. */
	@Transactional(readOnly = true)
	public Link openLink(UUID bookingId) {
		List<Map<String, Object>> found = this.jdbc.queryForList("""
				SELECT url, amount, choice, expires_at FROM payment_checkouts
				WHERE kind = 'link' AND status = 'open' AND ? = ANY (booking_ids) AND expires_at > ?
				ORDER BY created_at DESC LIMIT 1""", bookingId, Timestamp.from(this.clock.instant()));
		if (found.isEmpty()) {
			return null;
		}
		Map<String, Object> row = found.get(0);
		return new Link((String) row.get("url"), (BigDecimal) row.get("amount"), CURRENCY, (String) row.get("choice"),
				((Timestamp) row.get("expires_at")).toInstant());
	}

	/** A payment link. @param choice deposit, balance or amount */
	public record Link(String url, BigDecimal amount, String currency, String choice, Instant expiresAt) {
	}

	/** The open link of a booking ended (cancelled), and expired at Stripe after commit. @return there was one */
	private boolean endOpenLink(UUID actorId, UUID bookingId, boolean log) {
		List<Map<String, Object>> open = this.jdbc.queryForList("""
				SELECT id, stripe_session_id FROM payment_checkouts
				WHERE kind = 'link' AND status = 'open' AND ? = ANY (booking_ids) FOR UPDATE""", bookingId);
		for (Map<String, Object> link : open) {
			this.jdbc.update("UPDATE payment_checkouts SET status = 'cancelled' WHERE id = ?", link.get("id"));
			String session = (String) link.get("stripe_session_id");
			afterCommit(() -> this.gateway.expire(session));
		}
		if (log && !open.isEmpty()) {
			this.auditLog.record(AuditAction.BOOKING_PAYMENT_LINK_CANCELLED, actorId, TARGET, bookingId, null, null);
		}
		return !open.isEmpty();
	}

	/** The booking for a link: exists, not cancelled. */
	private Map<String, Object> linkBooking(UUID bookingId) {
		List<Map<String, Object>> found = this.jdbc.queryForList("""
				SELECT b.reference, b.status, b.total, b.deposit_due, b.amount_paid, b.customer_name, b.customer_email,
				       p.name AS product
				FROM bookings b JOIN products p ON p.id = b.product_id WHERE b.id = ? FOR UPDATE""", bookingId);
		if (found.isEmpty()) {
			throw new ma.atlaswings.backoffice.common.ApiException(HttpStatus.NOT_FOUND, "booking_not_found",
					"Booking not found");
		}
		if ("CANCELLED".equals(found.get(0).get("status"))) {
			throw badRequest("booking_cancelled", "A cancelled booking can't be paid.", "status: CANCELLED");
		}
		return found.get(0);
	}

	/** The site a booking's client is sent back to: its category's form, else the booking form. */
	private String formUrl(UUID bookingId) {
		List<String> found = this.jdbc.queryForList("""
				SELECT f.url FROM bookings b JOIN products p ON p.id = b.product_id
				JOIN categories c ON c.id = p.category_id
				LEFT JOIN categories parent ON parent.id = c.parent_id
				JOIN booking_forms f ON f.key = coalesce(c.booking_form_key, parent.booking_form_key)
				WHERE b.id = ? AND f.url IS NOT NULL""", String.class, bookingId);
		return found.isEmpty() ? "https://book.atlaswings.ma" : found.get(0);
	}

	private static ma.atlaswings.backoffice.common.ApiException badRequest(String code, String message, String reason) {
		return ma.atlaswings.backoffice.common.ApiException.badRequest(code, message, List.of(reason));
	}

	// ---------------------------------------------------------------- helpers

	private Map<String, Object> booking(UUID id) {
		List<Map<String, Object>> found = this.jdbc.queryForList("""
				SELECT reference, status, total, deposit_due, amount_paid, payment_status, cancel_reason, product_id,
				       option_id, trip_date, seats, brand_id, customer_email FROM bookings
				WHERE id = ? FOR UPDATE""", id);
		return found.isEmpty() ? null : found.get(0);
	}

	/** The amount paid and the status derived from it (batch 8 rules), logged. */
	private void moveAmount(UUID id, Map<String, Object> before, BigDecimal amountPaid) {
		BigDecimal total = (BigDecimal) before.get("total");
		BigDecimal deposit = (BigDecimal) before.get("deposit_due");
		String status = (amountPaid.signum() <= 0) ? "UNPAID" : (amountPaid.compareTo(total) >= 0) ? "FULLY_PAID"
				: (deposit != null && amountPaid.compareTo(deposit) == 0) ? "DEPOSIT_PAID" : "PARTIALLY_PAID";
		this.jdbc.update("""
				UPDATE bookings SET amount_paid = ?, payment_status = ?, paid_by_system = true, updated_at = ?
				WHERE id = ?""", amountPaid.setScale(2, RoundingMode.HALF_UP), status,
				Timestamp.from(this.clock.instant()), id);
		Map<String, Object> old = new LinkedHashMap<>();
		old.put("paymentStatus", before.get("payment_status"));
		old.put("amountPaid", ((BigDecimal) before.get("amount_paid")).toPlainString());
		Map<String, Object> next = new LinkedHashMap<>();
		next.put("paymentStatus", status);
		next.put("amountPaid", amountPaid.setScale(2, RoundingMode.HALF_UP).toPlainString());
		next.put("provider", "stripe");
		this.auditLog.record(AuditAction.BOOKING_PAYMENT_CHANGED, null, TARGET, id, old, next);
	}

	private void recordPayment(UUID bookingId, String kind, BigDecimal amount, String sessionId, String intent,
			String chargeId) {
		recordPayment(bookingId, kind, amount, sessionId, intent, chargeId, null);
	}

	/** @param how batch 16b: how it was paid (null = not known: shown as a card) */
	private void recordPayment(UUID bookingId, String kind, BigDecimal amount, String sessionId, String intent,
			String chargeId, PaymentGateway.PaymentDetails how) {
		this.jdbc.update("""
				INSERT INTO booking_payments (id, booking_id, provider, kind, amount, currency, stripe_session_id,
				                              stripe_payment_intent, stripe_charge_id, created_at, method, card_brand, last4)
				VALUES (?, ?, 'stripe', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), bookingId, kind,
				amount.setScale(2, RoundingMode.HALF_UP), CURRENCY, sessionId, intent, chargeId,
				Timestamp.from(this.clock.instant()), (how != null && how.method() != null) ? how.method().name() : null,
				(how != null) ? cut(how.cardBrand(), 20) : null, (how != null) ? cut(how.last4(), 4) : null);
	}

	private static String cut(String value, int max) {
		return (value == null) ? null : (value.length() > max) ? value.substring(0, max) : value;
	}

	/** AWAITING_PAYMENT → CANCELLED (seats freed), logged as SYSTEM. Other statuses stay. */
	private void cancelBooking(UUID id, String reason) {
		Instant now = this.clock.instant();
		int changed = this.jdbc.update("""
				UPDATE bookings SET status = 'CANCELLED', cancel_reason = ?, cancelled_at = ?, updated_at = ?
				WHERE id = ? AND status = 'AWAITING_PAYMENT'""", reason, Timestamp.from(now), Timestamp.from(now), id);
		if (changed > 0) {
			this.auditLog.record(AuditAction.BOOKING_CANCELLED, null, TARGET, id, Map.of("status", "AWAITING_PAYMENT"),
					Map.of("status", "CANCELLED", "reason", reason));
			// Batch 21: nothing was paid, so its unfinished booking is open again (the booking id stays as history).
			this.jdbc.update("""
					UPDATE booking_leads SET status = coalesce(previous_status, 'NEW'), previous_status = NULL,
					       updated_at = ? WHERE booking_id = ? AND status = 'CONVERTED'""", Timestamp.from(now), id);
		}
	}

	private static List<UUID> ids(Object array) {
		List<UUID> ids = new ArrayList<>();
		try {
			if (array instanceof java.sql.Array sql) {
				for (Object id : (Object[]) sql.getArray()) {
					ids.add((UUID) id);
				}
			}
			else if (array instanceof Object[] values) {
				for (Object id : values) {
					ids.add((UUID) id);
				}
			}
		}
		catch (java.sql.SQLException ex) {
			throw new IllegalStateException(ex);
		}
		return ids;
	}

	private String token() {
		byte[] bytes = new byte[24];
		this.random.nextBytes(bytes);
		return HexFormat.of().formatHex(bytes);
	}

	private static void afterCommit(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					action.run();
				}
			});
		}
		else {
			action.run();
		}
	}

	private static PublicFormException notFound() {
		return new PublicFormException(HttpStatus.NOT_FOUND, "payment_not_found", "Nothing to show for this booking");
	}

}
