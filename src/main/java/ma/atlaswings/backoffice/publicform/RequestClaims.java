package ma.atlaswings.backoffice.publicform;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.payment.OnlinePaymentService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Stops one click from making two bookings (V59). A request claims a key before it books: with the form's
 * Idempotency-Key header ("key:", 24 h), else a fingerprint of the request ("fp:", 60 s). The claim is a
 * row with a unique key, so of two requests at the same moment only one books; the other waits for its answer.
 * Runs outside a transaction (each statement commits at once, so the other request sees it).
 */
@Component
class RequestClaims {

	static final Duration KEY_LIFE = Duration.ofHours(24);

	static final Duration SAME_REQUEST = Duration.ofSeconds(60);

	/** A claim with no answer after this is dead (the server stopped mid-request). */
	private static final Duration STUCK = Duration.ofMinutes(2);

	private static final Duration WAIT = Duration.ofSeconds(15);

	private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_-]{8,100}");

	private final JdbcTemplate jdbc;

	private final Clock clock;

	RequestClaims(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** What a claim gives: mine (go and book), or the first request's answer. */
	record Claim(String key, PublicFormResponse.Created answer) {

		boolean mine() {
			return this.answer == null;
		}

	}

	/** The claim key: the header (checked), else the fingerprint of the request. */
	static String keyOf(String header, PublicRequest in) {
		if (header != null && !header.isBlank()) {
			if (!KEY.matcher(header.strip()).matches()) {
				throw PublicFormException.invalid(Map.of("idempotencyKey", "invalid"));
			}
			return "key:" + header.strip();
		}
		// The whole request (a double click sends the same body), without what changes by itself: the time the
		// form was opened, the browser and the tracking. The email is compared in small letters.
		PublicRequest same = new PublicRequest(strip(in.productRef()), in.productName(), strip(in.brandId()), null,
				strip(in.optionId()), strip(in.date()), strip(in.time()),
				(in.tickets() != null) ? new TreeMap<>(in.tickets()) : null, in.extras(), in.pickupAddress(),
				in.fullName(), in.phone(), lower(in.email()), in.messaging(), in.language(), null, null, null,
				in.pickup(), in.guide(), in.vehicleClassId(), in.payment(), in.dropoff(), null, in.note(),
				(in.promoCode() != null) ? in.promoCode().strip().toUpperCase(java.util.Locale.ROOT) : null,
				in.safety(), null);
		String text = same.toString();
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return "fp:" + HexFormat.of().formatHex(hash);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * Takes the key, or waits for the request that has it and returns its answer.
	 * @throws PublicFormException 409 request_in_progress (the first request is still working after 15 s)
	 */
	Claim claim(String key) {
		Instant end = this.clock.instant().plus(WAIT);
		while (true) {
			Instant now = this.clock.instant();
			Duration life = key.startsWith("key:") ? KEY_LIFE : SAME_REQUEST;
			this.jdbc.update("DELETE FROM public_request_claims WHERE created_at < ?",
					Timestamp.from(now.minus(KEY_LIFE)));
			// A new key, or one whose time is over (or stuck with no answer): it is ours.
			int taken = this.jdbc.update("""
					INSERT INTO public_request_claims (claim_key, created_at) VALUES (?, ?)
					ON CONFLICT (claim_key) DO UPDATE SET created_at = EXCLUDED.created_at, booking_id = NULL,
					    reference = NULL, checkout_url = NULL, client_secret = NULL, mode = NULL, amount = NULL,
					    currency = NULL, choice = NULL, expires_at = NULL
					WHERE public_request_claims.created_at < ?
					   OR (public_request_claims.reference IS NULL AND public_request_claims.created_at < ?)""",
					key, Timestamp.from(now), Timestamp.from(now.minus(life)), Timestamp.from(now.minus(STUCK)));
			if (taken == 1) {
				return new Claim(key, null);
			}
			List<Map<String, Object>> rows = this.jdbc.queryForList("""
					SELECT c.reference, c.checkout_url, c.client_secret, c.mode, c.amount, c.currency, c.choice,
					       c.expires_at, b.status
					FROM public_request_claims c LEFT JOIN bookings b ON b.id = c.booking_id
					WHERE c.claim_key = ?""", key);
			if (!rows.isEmpty() && rows.get(0).get("reference") != null) {
				Map<String, Object> row = rows.get(0);
				// Old forms: a cancelled booking (payment expired or cancelled) may be booked again.
				if (key.startsWith("fp:") && "CANCELLED".equals(row.get("status"))) {
					this.jdbc.update("DELETE FROM public_request_claims WHERE claim_key = ? AND reference = ?", key,
							row.get("reference"));
					continue;
				}
				return new Claim(key, answer(row));
			}
			if (rows.isEmpty()) {
				continue; // the first request failed and let go: try again
			}
			if (!now.isBefore(end)) {
				throw new PublicFormException(HttpStatus.CONFLICT, "request_in_progress",
						"This booking is still being sent. Please wait a moment.");
			}
			try {
				Thread.sleep(200);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
		}
	}

	/** Saves the answer: a repeat gets it. */
	void done(Claim claim, PublicFormResponse.Created answer) {
		OnlinePaymentService.Start pay = answer.payment();
		this.jdbc.update("""
				UPDATE public_request_claims SET reference = ?,
				    booking_id = (SELECT id FROM bookings WHERE reference = ?),
				    checkout_url = ?, client_secret = ?, mode = ?, amount = ?, currency = ?, choice = ?, expires_at = ?
				WHERE claim_key = ?""", answer.reference(), answer.reference(), (pay != null) ? pay.checkoutUrl() : null,
				(pay != null) ? pay.clientSecret() : null, (pay != null) ? pay.mode() : null,
				(pay != null) ? pay.amount() : null, (pay != null) ? pay.currency() : null,
				(pay != null) ? pay.choice() : null,
				(pay != null && pay.expiresAt() != null) ? Timestamp.from(pay.expiresAt()) : null, claim.key());
	}

	/** Nothing was booked (an error, or spam): the key is free again. */
	void release(Claim claim) {
		this.jdbc.update("DELETE FROM public_request_claims WHERE claim_key = ? AND reference IS NULL", claim.key());
	}

	private static PublicFormResponse.Created answer(Map<String, Object> row) {
		String reference = (String) row.get("reference");
		if (row.get("checkout_url") == null && row.get("client_secret") == null) {
			return new PublicFormResponse.Created(reference);
		}
		Timestamp expires = (Timestamp) row.get("expires_at");
		return new PublicFormResponse.Created(reference,
				new OnlinePaymentService.Start((String) row.get("checkout_url"), (BigDecimal) row.get("amount"),
						(String) row.get("currency"), (String) row.get("choice"),
						(expires != null) ? expires.toInstant() : null, (String) row.get("client_secret"),
						(String) row.get("mode")));
	}

	private static String strip(String value) {
		return (value != null) ? value.strip() : "";
	}

	private static String lower(String value) {
		return strip(value).toLowerCase(Locale.ROOT);
	}

}
