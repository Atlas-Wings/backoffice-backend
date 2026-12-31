package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.booking.BookingPricing.ExtraLine;
import ma.atlaswings.backoffice.booking.BookingPricing.PeopleLine;
import ma.atlaswings.backoffice.configuration.FormSettingsService;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.mail.MailSender;
import ma.atlaswings.backoffice.product.ProductCatalog;
import ma.atlaswings.backoffice.product.ProductImageService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The booking emails that look like the form's receipt (design/batch-15/receipt-emails-contract.md): "Booking
 * confirmed" to the customer and "New booking" to every active OWNER and MANAGER. Asked with {@link #customer} /
 * {@link #staff}; sent after the commit on a background thread (the request never waits for the mail service; a
 * mail error is logged, never undoes the booking).
 */
@Component
public class BookingEmails {

	private static final Logger logger = LoggerFactory.getLogger(BookingEmails.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final DateTimeFormatter UNTIL = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.UK);

	/** What to send, published by the booking code and handled after its commit. */
	public record Requested(UUID bookingId, boolean customer, boolean staff) {
	}

	private final ApplicationEventPublisher events;

	private final ObjectProvider<BookingService> bookings;

	private final JdbcTemplate jdbc;

	private final MailSender mail;

	private final FormSettingsService formSettings;

	private final ProductImageService images;

	private final String formBaseUrl;

	private final String backOfficeUrl;

	private final ZoneId zone;

	/** The emails go out here, after the commit: two threads, daemon (never keeps the app running). */
	private final java.util.concurrent.ThreadPoolExecutor executor = new java.util.concurrent.ThreadPoolExecutor(2, 2,
			60, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), (task) -> {
				Thread thread = new Thread(task, "booking-emails");
				thread.setDaemon(true);
				return thread;
			});

	/** Batch 22: the owner's email templates. */
	private final ObjectProvider<ma.atlaswings.backoffice.mail.templates.EmailTemplateService> templates;

	public BookingEmails(ApplicationEventPublisher events, ObjectProvider<BookingService> bookings, JdbcTemplate jdbc,
			MailSender mail, FormSettingsService formSettings, ProductImageService images,
			@Value("${app.public-form.base-url:https://book.atlaswings.ma}") String formBaseUrl,
			@Value("${app.base-url}") String backOfficeUrl, @Value("${app.time-zone}") String timeZone,
			ObjectProvider<ma.atlaswings.backoffice.mail.templates.EmailTemplateService> templates) {
		this.templates = templates;
		this.events = events;
		this.bookings = bookings;
		this.jdbc = jdbc;
		this.mail = mail;
		this.formSettings = formSettings;
		this.images = images;
		this.formBaseUrl = strip(formBaseUrl);
		this.backOfficeUrl = strip(backOfficeUrl);
		this.zone = ZoneId.of(timeZone);
	}

	/** "Booking confirmed" to the customer (if the booking has an email), after the commit. */
	public void customer(UUID bookingId) {
		this.events.publishEvent(new Requested(bookingId, true, false));
	}

	/** "New booking" to the staff, after the commit. */
	public void staff(UUID bookingId) {
		this.events.publishEvent(new Requested(bookingId, false, true));
	}

	/** Both. */
	public void customerAndStaff(UUID bookingId) {
		this.events.publishEvent(new Requested(bookingId, true, true));
	}

	/** After the commit (or at once without a transaction): queued, sent on the background thread. */
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	void queue(Requested request) {
		this.executor.execute(() -> send(request));
	}

	/** Waits until every queued email was sent (tests; the shutdown). @return true when nothing is left */
	public boolean awaitSent(java.time.Duration max) {
		long end = System.nanoTime() + max.toNanos();
		while (System.nanoTime() < end) {
			if (this.executor.getQueue().isEmpty() && this.executor.getActiveCount() == 0) {
				return true;
			}
			try {
				Thread.sleep(20);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return false;
			}
		}
		return false;
	}

	@jakarta.annotation.PreDestroy
	void stop() {
		awaitSent(java.time.Duration.ofSeconds(10));
		this.executor.shutdown();
	}

	void send(Requested request) {
		try {
			BookingResponse.Booking b = this.bookings.getObject().forEmail(request.bookingId());
			if (request.customer() && b.customer() != null && b.customer().email() != null
					&& !b.customer().email().isBlank()) {
				ReceiptEmail.Receipt r = receipt(b, false);
				if ("NEW".equals(b.status())) {
					// Owner, 2026-12-31: a booking added by hand as New gets "request received" (never "confirmed").
					sendOne("booking_received", b, b.customer().email(),
							"We received your booking request " + b.reference(), received(r, b));
				}
				else {
					sendOne("booking_confirmed", b, b.customer().email(),
							"Your booking " + b.reference() + " is confirmed", r);
				}
			}
			if (request.staff()) {
				ReceiptEmail.Receipt r = receipt(b, true);
				String subject = "New booking " + b.reference() + ": " + b.product().name() + ", "
						+ b.tripDate().format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK));
				for (String to : staffEmails()) {
					sendOne("booking_new_staff", b, to, subject, r);
				}
			}
		}
		catch (RuntimeException ex) {
			logger.warn("Booking emails: not sent for booking {} ({})", request.bookingId(), ex.getClass().getSimpleName());
		}
	}

	/** The receipt as a "request received" email: same content, the heading and intro say it waits. */
	static ReceiptEmail.Receipt received(ReceiptEmail.Receipt r, BookingResponse.Booking b) {
		return new ReceiptEmail.Receipt(ma.atlaswings.backoffice.mail.templates.EmailTemplateCatalog.RECEIVED_HEADING,
				"Thank you, " + firstName(b.customer().fullName()) + ". We received your request and will confirm it soon.",
				r.brandName(), r.brandWebsite(), r.logoUrl(), r.productName(), r.imageUrl(), r.reference(), r.tripDate(),
				r.optionName(), r.timeText(), r.peopleText(), r.pickupText(), r.dropoffText(), r.freeUntil(), r.lines(),
				r.total(), r.oldTotal(), r.paid(), r.left(), r.helpWhatsapp(), r.staff(), r.guideText(), r.flightText(),
				r.statusText(), r.returnLeg());
	}

	private void sendOne(String key, BookingResponse.Booking b, String to, String subject, ReceiptEmail.Receipt r) {
		try {
			// Batch 22: the owner's version when there is one; else (or if it fails) today's email.
			ma.atlaswings.backoffice.mail.templates.EmailTemplateService t = this.templates.getIfAvailable();
			java.util.Optional<ma.atlaswings.backoffice.mail.templates.EmailTemplateService.Rendered> own = (t != null)
					? t.override(key, values(b, r), ReceiptEmail.blocks(r)) : java.util.Optional.empty();
			if (own.isPresent()) {
				this.mail.send(new MailMessage(to, own.get().subject(), own.get().html(), own.get().text()));
				return;
			}
			this.mail.send(new MailMessage(to, subject, ReceiptEmail.html(r), ReceiptEmail.text(r)));
		}
		catch (RuntimeException ex) {
			logger.warn("Booking emails: an email was not sent ({})", ex.getClass().getSimpleName());
		}
	}

	/** Every active OWNER and MANAGER. */
	public List<String> staffEmails() {
		return this.jdbc.queryForList("""
				SELECT email FROM users WHERE role IN ('OWNER', 'MANAGER') AND enabled AND activated_at IS NOT NULL
				  AND password_hash IS NOT NULL ORDER BY role DESC, email""", String.class);
	}

	// ---------------------------------------------------------------- the receipt

	/**
	 * The receipt of a booking (also used to render the email previews). A transfer round trip (owner, 2026-12-30):
	 * ONE email with both legs, the outbound first, each with its own state; the money is the whole trip's (the promo
	 * once; a cancelled leg costs and owes nothing).
	 */
	public ReceiptEmail.Receipt receipt(BookingResponse.Booking given, boolean forStaff) {
		BookingResponse.Booking other = linkedLeg(given);
		BookingResponse.Booking b = (other != null && "return".equals(leg(given))) ? other : given;
		BookingResponse.Booking back = (other == null) ? null : (b == given) ? other : given;
		ReceiptEmail.Receipt one = receipt(b, forStaff, back);
		return one;
	}

	/** The other leg of a transfer round trip, or null. */
	private BookingResponse.Booking linkedLeg(BookingResponse.Booking b) {
		JsonNode t = b.transfer();
		String id = (t != null && !t.isNull()) ? t.path("linkedBookingId").asString(null) : null;
		if (id == null || id.isBlank()) {
			return null;
		}
		try {
			return this.bookings.getObject().forEmail(UUID.fromString(id));
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	private static String leg(BookingResponse.Booking b) {
		return (b.transfer() != null && !b.transfer().isNull()) ? b.transfer().path("leg").asString(null) : null;
	}

	/** A leg's state for the client, in a round trip. */
	static String statusText(BookingResponse.Booking b) {
		return switch (b.status()) {
			case "CONFIRMED", "ASSIGNED", "DONE" -> "Confirmed";
			case "AWAITING_PAYMENT" -> "Waiting for payment";
			case "CANCELLED" -> "Cancelled";
			default -> "Waiting for confirmation";
		};
	}

	private static boolean confirmed(BookingResponse.Booking b) {
		return "CONFIRMED".equals(b.status()) || "ASSIGNED".equals(b.status());
	}

	private static String routeText(BookingResponse.Booking b) {
		JsonNode t = b.transfer();
		if (t == null || t.isNull()) {
			return null;
		}
		String from = t.path("from").path("label").asString(null);
		String to = t.path("to").path("label").asString(null);
		return (from != null && to != null) ? from + " → " + to : null;
	}

	private ReceiptEmail.Receipt receipt(BookingResponse.Booking b, boolean forStaff, BookingResponse.Booking back) {
		Map<String, Object> brand = (b.brand() != null) ? brand(b.brand().id()) : null;
		String brandName = (brand != null) ? (String) brand.get("name") : "Atlas Wings";
		String site = formSite(b.product().id());
		String logo = (brand != null && Boolean.TRUE.equals(brand.get("has_logo")))
				? site + "/api/public/brands/" + brand.get("public_id") + "/logo" : null;
		UUID imageId = this.images.mainImageId(b.product().id());
		String image = (imageId != null && brand != null) ? site + "/api/public/products/" + b.product().id()
				+ "/image?brand=" + brand.get("public_id") + "&v=" + imageId.toString().substring(0, 8) : null;
		Map<String, Object> product = product(b.product().id());
		BookingResponse.Price price = b.price();
		List<ReceiptEmail.Line> lines = lines(b);
		BigDecimal oldTotal = oldTotal(price);
		String help = this.formSettings.current().help().whatsappNumber();
		String helpDigits = (help != null) ? help.replaceAll("[^0-9]", "") : null;
		ReceiptEmail.Staff staff = !forStaff ? null
				: new ReceiptEmail.Staff(b.customer().fullName(), b.customer().phone(), b.customer().email(),
						"FORM".equals(b.source()) ? "Booked on the website form" : null,
						(this.backOfficeUrl != null) ? this.backOfficeUrl + "/bookings?booking=" + b.id() : null);
		// Never "confirmed" while a leg of the trip still waits (owner, 2026-12-30).
		boolean allConfirmed = (confirmed(b) || "CANCELLED".equals(b.status()))
				&& (back == null || confirmed(back) || "CANCELLED".equals(back.status()))
				&& !("CANCELLED".equals(b.status()) && (back == null || "CANCELLED".equals(back.status())));
		String heading = forStaff ? "New booking " + b.reference()
				: allConfirmed ? "Your booking is confirmed" : "Your booking";
		String intro = forStaff ? (paid(price) ? "Paid online on the booking form." : "A booking request from the form.")
				: "Thank you, " + firstName(b.customer().fullName()) + ". Here is your booking.";
		BigDecimal total = price.total();
		BigDecimal paidNow = price.amountPaid();
		BigDecimal leftNow = price.leftToPay();
		ReceiptEmail.Leg returnLeg = null;
		String status = null;
		if (back != null) {
			// The whole trip: both legs' lines (named per leg), the promo once, the sums; a cancelled leg counts only
			// what was paid on it.
			boolean outOff = "CANCELLED".equals(b.status());
			boolean backOff = "CANCELLED".equals(back.status());
			List<ReceiptEmail.Line> all = new ArrayList<>();
			BigDecimal promo = BigDecimal.ZERO;
			String promoLabel = null;
			for (Object[] part : new Object[][] { { b, outOff, "Outbound" }, { back, backOff, "Return" } }) {
				BookingResponse.Booking leg = (BookingResponse.Booking) part[0];
				if ((Boolean) part[1]) {
					continue;
				}
				for (ReceiptEmail.Line line : lines(leg)) {
					if (leg.price().promo() != null && line.label().equals(leg.price().promo().label())) {
						promo = promo.add(leg.price().promo().discount());
						promoLabel = line.label();
						continue;
					}
					all.add(new ReceiptEmail.Line(part[2] + " · " + line.label(), line.detail(), line.amount()));
				}
			}
			if (promoLabel != null) {
				all.add(new ReceiptEmail.Line(promoLabel, null, promo.negate()));
			}
			lines = all;
			oldTotal = null;
			total = (outOff ? BigDecimal.ZERO : nz(b.total())).add(backOff ? BigDecimal.ZERO : nz(back.total()));
			// Paid = on the legs still on, so total, paid and left add up (money paid on a cancelled leg is the staff's
			// refund matter, not part of this trip any more).
			// Every leg cancelled: what the client paid stays shown.
			boolean allOff = outOff && backOff;
			paidNow = (outOff && !allOff ? BigDecimal.ZERO : nz(price.amountPaid()))
				.add(backOff && !allOff ? BigDecimal.ZERO : nz(back.price().amountPaid()));
			leftNow = (outOff ? BigDecimal.ZERO : nz(price.leftToPay()))
				.add(backOff ? BigDecimal.ZERO : nz(back.price().leftToPay()));
			status = statusText(b);
			String backFlight = (back.flight() != null && !back.flight().isBlank()) ? "Return flight: "
					+ back.flight().strip() : null;
			returnLeg = new ReceiptEmail.Leg(back.tripDate(), timeText(back, product(back.product().id())),
					routeText(back), backFlight, statusText(back), back.reference());
		}
		return new ReceiptEmail.Receipt(heading, intro, brandName, (brand != null) ? (String) brand.get("website_url") : null,
				logo, b.product().name(), image, b.reference(), b.tripDate(), b.optionName(), timeText(b, product),
				peopleText(b), pickupText(b, forStaff), dropoffText(b), freeUntil(b, product), lines, total, oldTotal,
				paidNow, leftNow, (helpDigits != null && !helpDigits.isEmpty()) ? helpDigits : null,
				staff, (b.guide() != null) ? BookingService.guideLine(b.guide()) : null, flightText(b), status,
				returnLeg);
	}

	private static BigDecimal nz(BigDecimal value) {
		return (value != null) ? value : BigDecimal.ZERO;
	}

	/**
	 * Owner, 2026-12-30: a transfer leg's own flight ("Flight: AT 805"), any transfer type and hub bookings by hand;
	 * none = no row. Tours: no row.
	 */
	static String flightText(BookingResponse.Booking b) {
		return (b.transfer() != null && b.flight() != null && !b.flight().isBlank()) ? "Flight: " + b.flight().strip()
				: null;
	}

	private static boolean paid(BookingResponse.Price price) {
		return price.amountPaid() != null && price.amountPaid().signum() > 0;
	}

	/** Batch 22: a receipt's template values. */
	Map<String, String> values(BookingResponse.Booking b, ReceiptEmail.Receipt r) {
		Map<String, String> v = new java.util.LinkedHashMap<>();
		v.put("email.heading", r.heading());
		v.put("email.intro", r.intro());
		v.put("brand.name", r.brandName());
		v.put("brand.website", r.brandWebsite());
		v.put("customer.name", (b.customer() != null) ? b.customer().fullName() : b.customerName());
		v.put("customer.firstName", firstName((b.customer() != null) ? b.customer().fullName() : b.customerName()));
		v.put("customer.email", (b.customer() != null) ? b.customer().email() : null);
		v.put("customer.phone", (b.customer() != null) ? b.customer().phone() : b.customerPhone());
		v.put("booking.reference", r.reference());
		v.put("booking.product", r.productName());
		v.put("booking.option", r.optionName());
		v.put("booking.date", (r.tripDate() != null)
				? r.tripDate().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK)) : null);
		v.put("booking.shortDate",
				(r.tripDate() != null) ? r.tripDate().format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)) : null);
		v.put("booking.time", r.timeText());
		v.put("booking.flight", (r.flightText() != null) ? b.flight().strip() : null);
		v.put("booking.people", r.peopleText());
		v.put("booking.pickup", r.pickupText());
		v.put("booking.dropoff", r.dropoffText());
		v.put("booking.guide", r.guideText());
		v.put("booking.freeCancellationUntil", r.freeUntil());
		v.put("price.total", (r.total() != null) ? ReceiptEmail.money(r.total()) : null);
		v.put("price.paid", (r.paid() != null && r.paid().signum() > 0) ? ReceiptEmail.money(r.paid()) : null);
		v.put("price.leftToPay", (r.left() != null && r.left().signum() > 0) ? ReceiptEmail.money(r.left()) : null);
		v.put("help.whatsappUrl", (r.helpWhatsapp() != null) ? "https://wa.me/" + r.helpWhatsapp() : null);
		v.put("backOffice.url", (r.staff() != null) ? r.staff().backOfficeUrl() : null);
		return v;
	}

	/** Batch 22: a booking's values and blocks for a template preview. */
	public ma.atlaswings.backoffice.mail.templates.EmailTemplateService.Data templateData(UUID bookingId, boolean staff) {
		return templateData(bookingId, staff, false);
	}

	/** @param received the "request received" email (its heading and intro) */
	public ma.atlaswings.backoffice.mail.templates.EmailTemplateService.Data templateData(UUID bookingId, boolean staff,
			boolean received) {
		BookingResponse.Booking b = this.bookings.getObject().forEmail(bookingId);
		ReceiptEmail.Receipt r = received ? received(receipt(b, false), b) : receipt(b, staff);
		return new ma.atlaswings.backoffice.mail.templates.EmailTemplateService.Data(values(b, r), ReceiptEmail.blocks(r));
	}

	private static String firstName(String name) {
		if (name == null || name.isBlank()) {
			return "for your booking";
		}
		return name.strip().split("\\s+")[0];
	}

	/** Tickets ("Travelers × 4" with "€90 each"), pickup, drop-off, guide, add-ons. */
	static List<ReceiptEmail.Line> lines(BookingResponse.Booking b) {
		BookingResponse.Price price = b.price();
		List<ReceiptEmail.Line> lines = new ArrayList<>();
		for (PeopleLine p : price.people()) {
			boolean wholeVehicle = ProductCatalog.TRAVELER.equals(p.code()) && p.label().contains("(")
					&& !p.label().startsWith("Seats") && p.unitPrice().compareTo(p.amount()) == 0;
			if (wholeVehicle) {
				// Transfers say passengers (owner, 2026-12-30).
				String who = p.label().startsWith("Passengers") ? "passenger" : "traveler";
				lines.add(new ReceiptEmail.Line(p.label(), p.count() + " " + plural(p.count(), who), p.amount()));
			}
			else if (ProductCatalog.TRAVELER.equals(p.code()) && !p.label().contains("(")) {
				lines.add(new ReceiptEmail.Line("Travelers × " + p.count(), ReceiptEmail.money(p.unitPrice()) + " each",
						p.amount()));
			}
			else {
				lines.add(new ReceiptEmail.Line(p.label(), p.count() + " × " + ReceiptEmail.money(p.unitPrice()),
						p.amount()));
			}
		}
		if (price.pickupPrice() != null) {
			String where = (b.pickupZone() != null && b.pickupZone().zone() != null && b.pickupZone().placeId() != null)
					? b.pickupZone().zone()
					: (b.pickupZone() != null && b.pickupZone().ringKm() != null)
							? "up to " + b.pickupZone().ringKm().stripTrailingZeros().toPlainString() + " km" : null;
			lines.add(new ReceiptEmail.Line("Pickup", where, price.pickupPrice()));
		}
		if (price.dropoffPrice() != null) {
			String where = (b.dropoffZone() != null && b.dropoffZone().ringKm() != null)
					? "up to " + b.dropoffZone().ringKm().stripTrailingZeros().toPlainString() + " km" : null;
			lines.add(new ReceiptEmail.Line("Drop-off", where, price.dropoffPrice()));
		}
		if (price.guidePrice() != null) {
			String type = (b.guide() != null) ? BookingService.guideLabel(b.guide()) : null;
			lines.add(new ReceiptEmail.Line("Guide", type, price.guidePrice()));
		}
		for (ExtraLine extra : price.extras()) {
			if ("included".equals(extra.pricing())) {
				continue;
			}
			lines.add(new ReceiptEmail.Line(extra.name(), (extra.quantity() > 1) ? "× " + extra.quantity() : null,
					extra.amount()));
		}
		// Batch 19: the safety items.
		for (BookingPricing.SafetyLine line : price.safety()) {
			lines.add(new ReceiptEmail.Line(line.name() + " × " + line.quantity(), null, line.amount()));
		}
		// Batch 17: the promo, taken off before the total.
		if (price.promo() != null) {
			lines.add(new ReceiptEmail.Line(price.promo().label(), null, price.promo().discount().negate()));
		}
		if (price.customTotal() != null && price.computedTotal() != null
				&& price.customTotal().compareTo(price.computedTotal()) != 0) {
			lines.add(new ReceiptEmail.Line("Price agreed with you", null,
					price.customTotal().subtract(price.computedTotal())));
		}
		return lines;
	}

	/** The total at the product prices, when the day price made it lower; else null. */
	static BigDecimal oldTotal(BookingResponse.Price price) {
		BigDecimal off = BigDecimal.ZERO;
		for (PeopleLine p : price.people()) {
			BigDecimal count = (p.unitPrice().compareTo(p.amount()) == 0 && p.count() > 1) ? BigDecimal.ONE
					: BigDecimal.valueOf(p.count());
			off = off.add(p.basePrice().subtract(p.unitPrice()).multiply(count));
		}
		// Batch 20: an agreed price has its own line, nothing struck.
		if (price.customTotal() != null) {
			return null;
		}
		// Batch 17: the promo too (the total is after it).
		if (price.promo() != null) {
			off = off.add(price.promo().discount());
		}
		return (off.signum() > 0) ? price.total().add(off).setScale(2, RoundingMode.HALF_UP) : null;
	}

	/** "2 travelers", "1 adult, 2 children", "4 travelers · Van". */
	static String peopleText(BookingResponse.Booking b) {
		List<String> parts = new ArrayList<>();
		for (BookingResponse.PeopleCount p : b.people()) {
			if (p.count() > 0) {
				parts.add(p.count() + " " + plural(p.count(), p.label().toLowerCase(Locale.ROOT)));
			}
		}
		String text = String.join(", ", parts);
		if (b.vehicleClass() != null && b.vehicleClass().name() != null) {
			text = text + " · " + b.vehicleClass().name();
		}
		return text.isEmpty() ? null : text;
	}

	static String plural(int count, String word) {
		if (count == 1) {
			return word;
		}
		return switch (word) {
			case "child" -> "children";
			case "person" -> "people";
			default -> word.endsWith("s") ? word : word + "s";
		};
	}

	static String pickupText(BookingResponse.Booking b, boolean forStaff) {
		if (b.pickupLater()) {
			return forStaff ? "Pickup: the client will decide later — contact them on WhatsApp"
					: "Pickup: you'll send us your pickup place at least 24 h before";
		}
		return pickupText(b);
	}

	private static String pickupText(BookingResponse.Booking b) {
		if (b.pickupAddress() != null && !b.pickupAddress().isBlank()) {
			return "Pickup: " + b.pickupAddress().strip();
		}
		if (b.pickupZone() != null && b.pickupZone().zone() != null) {
			return "Pickup: " + b.pickupZone().zone();
		}
		return null;
	}

	private static String dropoffText(BookingResponse.Booking b) {
		if (b.dropoffZone() != null) {
			return "Drop-off: " + ((b.dropoffZone().zone() != null) ? b.dropoffZone().zone() : "pin on the map");
		}
		if (b.dropoff() != null && b.dropoff().address() != null) {
			return "Drop-off: " + b.dropoff().address();
		}
		return null;
	}

	/** The start time, else the option's open hours ("Time slot: 09:00–18:00"). */
	private static String timeText(BookingResponse.Booking b, Map<String, Object> product) {
		// Option times (2026-12-30): as booked; "No time" = no time line (only the date).
		if (b.scheduleMode() != null || (b.startTime() != null && !b.startTime().isBlank())) {
			return b.timeText();
		}
		JsonNode options = (product != null && product.get("options") != null)
				? JSON.readTree(product.get("options").toString()) : null;
		if (options != null) {
			for (JsonNode option : options) {
				if (String.valueOf(b.optionId()).equals(option.path("id").asString(""))
						&& "open".equals(option.path("schedule").path("mode").asString(""))) {
					List<String> windows = new ArrayList<>();
					for (JsonNode w : option.path("schedule").path("windows")) {
						windows.add(BookingResponse.window(new ma.atlaswings.backoffice.product.ProductRequest.TimeWindow(
								w.path("from").asString(""), w.path("to").asString(""))));
					}
					return windows.isEmpty() ? null : "Time slot: " + String.join(", ", windows);
				}
			}
		}
		return null;
	}

	/** Free cancellation until the trip start minus 24/48/72 h, in the business time zone. */
	private String freeUntil(BookingResponse.Booking b, Map<String, Object> product) {
		Object hours = (product != null) ? product.get("free_cancellation_hours") : null;
		if (!(hours instanceof Number h) || b.tripDate() == null) {
			return null;
		}
		// One rule (BookingResponse.tripStart): the start time (next day after midnight), a time slot's first window,
		// else 00:00 — the same moment the booking form tells the client.
		ZonedDateTime until = b.tripStart().atZone(this.zone).minusHours(h.longValue());
		return until.format(UNTIL);
	}

	private Map<String, Object> brand(UUID id) {
		List<Map<String, Object>> rows = this.jdbc.queryForList("""
				SELECT b.public_id, b.name, b.website_url,
				       EXISTS (SELECT 1 FROM brand_logos l WHERE l.brand_id = b.id) AS has_logo
				FROM brands b WHERE b.id = ?""", id);
		return rows.isEmpty() ? null : rows.get(0);
	}

	private Map<String, Object> product(UUID id) {
		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"SELECT options::text AS options, free_cancellation_hours FROM products WHERE id = ?", id);
		return rows.isEmpty() ? null : rows.get(0);
	}

	/** The product's booking form site (its category's form URL), else app.public-form.base-url. No trailing /. */
	private String formSite(UUID productId) {
		List<String> urls = this.jdbc.queryForList("""
				WITH RECURSIVE path AS (SELECT c.id, c.parent_id, c.booking_form_key, 0 AS depth
				                        FROM categories c JOIN products p ON p.category_id = c.id WHERE p.id = ?
				  UNION ALL SELECT c.id, c.parent_id, c.booking_form_key, path.depth + 1
				  FROM categories c JOIN path ON c.id = path.parent_id WHERE path.depth < 20)
				SELECT f.url FROM path JOIN booking_forms f ON f.key = path.booking_form_key
				WHERE f.url IS NOT NULL AND f.url LIKE 'https://%' ORDER BY path.depth LIMIT 1""", String.class,
				productId);
		String url = urls.isEmpty() ? this.formBaseUrl : strip(urls.get(0));
		return (url != null) ? url : "https://book.atlaswings.ma";
	}

	private static String strip(String url) {
		if (url == null || url.isBlank()) {
			return null;
		}
		String u = url.strip();
		while (u.endsWith("/")) {
			u = u.substring(0, u.length() - 1);
		}
		return u;
	}

}
