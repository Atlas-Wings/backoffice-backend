package ma.atlaswings.backoffice.publicform;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.booking.BookingResponse;
import ma.atlaswings.backoffice.booking.BookingService;
import ma.atlaswings.backoffice.configuration.FormSettingsService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "My booking" on a brand website (owner, 2026-12-30, design/my-booking/API.md): the client opens their booking with
 * its code (the reference) and the email used on it. View only. Every miss is the same {@code null} (one 404 answer);
 * the email is never logged. A round trip opens both legs.
 */
@Service
public class MyBookingService {

	/** AW- + 5 of BookingService.REFERENCE_LETTERS (no I, O, 0, 1). */
	static final Pattern REFERENCE = Pattern.compile("AW-[2-9A-HJ-NP-Z]{5}");

	/** Every answer takes at least this long, found or not, so the time tells nothing. */
	static final Duration MIN_TIME = Duration.ofMillis(300);

	private final JdbcTemplate jdbc;

	private final BookingService bookings;

	private final FormSettingsService formSettings;

	private final ZoneId zone;

	public MyBookingService(JdbcTemplate jdbc, BookingService bookings, FormSettingsService formSettings,
			@Value("${app.time-zone}") String zone) {
		this.jdbc = jdbc;
		this.bookings = bookings;
		this.formSettings = formSettings;
		this.zone = ZoneId.of(zone);
	}

	/** The request body. */
	public record Lookup(String reference, String email, String brand) {
	}

	/** The whole trip's money, once (a round trip: both legs; a cancelled leg owes nothing). */
	public record Trip(BigDecimal total, BigDecimal paid, BigDecimal leftToPay, String paymentRule, Promo promo) {
	}

	public record Promo(String code, BigDecimal discount) {
	}

	public record Contact(String whatsapp) {
	}

	public record Route(String from, String to) {
	}

	public record Extra(String name, int quantity, BigDecimal amount) {
	}

	public record People(String label, int count) {
	}

	public record Guide(String name, String type, List<String> languages, boolean included, String extra) {
	}

	/** One booking, as the client may see it (no ids, notes, staff, Stripe or history). */
	public record Item(String reference, String kind, String leg, String status, String product, String option,
			String date, String time, boolean startsNextDay, List<People> people, Guide guide, String pickup,
			String dropoff, Route route, String flight, String car, List<Extra> extras, BigDecimal total,
			OffsetDateTime freeCancellationUntil) {
	}

	public record Answer(String currency, Trip trip, Contact contact, List<Item> bookings) {
	}

	/** Server status → client status. */
	static String clientStatus(String status) {
		return switch (status) {
			case "NEW" -> "waiting";
			case "AWAITING_PAYMENT" -> "waiting_payment";
			case "CONFIRMED", "ASSIGNED" -> "confirmed";
			case "DONE" -> "done";
			default -> "cancelled";
		};
	}

	/** The code as typed: trimmed, any case, with or without "AW-". */
	static String reference(String given) {
		if (given == null) {
			return "";
		}
		String r = given.strip().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
		return r.startsWith("AW-") ? r : "AW-" + r;
	}

	static String email(String given) {
		return (given == null) ? "" : given.strip().toLowerCase(Locale.ROOT);
	}

	/**
	 * The booking, or null for any miss (wrong code, email or brand, bad shape, unknown brand). The caller waits up
	 * to {@link #MIN_TIME} AFTER this returns (outside the transaction, so no database connection is held while it
	 * waits): see {@link #waitTheRest}.
	 */
	@Transactional(readOnly = true)
	public Answer find(Lookup in) {
		String reference = reference((in != null) ? in.reference() : null);
		String email = email((in != null) ? in.email() : null);
		String brand = (in != null && in.brand() != null) ? in.brand().strip() : "";
		// Always the same two queries, whatever is wrong.
		List<UUID> brands = this.jdbc.queryForList("SELECT id FROM brands WHERE public_id = ? AND active", UUID.class,
				brand);
		List<Map<String, Object>> rows = this.jdbc.queryForList("""
				SELECT id, brand_id, lower(btrim(coalesce(customer_email, ''))) AS email,
				       transfer ->> 'linkedBookingId' AS linked, transfer ->> 'leg' AS leg
				FROM bookings WHERE reference = ?""", REFERENCE.matcher(reference).matches() ? reference : "");
		if (brands.isEmpty() || rows.isEmpty() || email.isEmpty()) {
			return null;
		}
		Map<String, Object> row = rows.get(0);
		UUID bookingBrand = (UUID) row.get("brand_id");
		if (!email.equals(row.get("email")) || (bookingBrand != null && !bookingBrand.equals(brands.get(0)))) {
			return null;
		}
		List<BookingResponse.Booking> legs = new ArrayList<>();
		legs.add(this.bookings.forEmail((UUID) row.get("id")));
		Object linked = row.get("linked");
		if (linked instanceof String id && !id.isBlank()) {
			BookingResponse.Booking other = this.bookings.forEmail(UUID.fromString(id));
			if ("return".equals(row.get("leg"))) {
				legs.add(0, other);
			}
			else {
				legs.add(other);
			}
		}
		return answer(legs);
	}

	/** Waits until {@link #MIN_TIME} has passed since {@code startNanos}, so the time tells nothing. */
	public static void waitTheRest(long startNanos) {
		long left = MIN_TIME.toNanos() - (System.nanoTime() - startNanos);
		if (left > 0) {
			try {
				Thread.sleep(left / 1_000_000, (int) (left % 1_000_000));
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
	}

	private Answer answer(List<BookingResponse.Booking> legs) {
		BigDecimal total = BigDecimal.ZERO;
		BigDecimal paid = BigDecimal.ZERO;
		BigDecimal left = BigDecimal.ZERO;
		BigDecimal discount = BigDecimal.ZERO;
		String promoCode = null;
		List<Item> items = new ArrayList<>();
		// Paid = on the legs still on, so total, paid and left add up (as the email); every leg cancelled: what the
		// client paid stays shown.
		boolean allCancelled = legs.stream().allMatch((x) -> "CANCELLED".equals(x.status()));
		for (BookingResponse.Booking b : legs) {
			boolean cancelled = "CANCELLED".equals(b.status());
			BookingResponse.Price p = b.price();
			if (!cancelled || allCancelled) {
				paid = paid.add(nz(p.amountPaid()));
			}
			if (!cancelled) {
				// A cancelled leg costs and owes nothing (only what was paid on it counts).
				total = total.add(nz(b.total()));
				left = left.add(nz(p.leftToPay()));
				if (p.promo() != null) {
					promoCode = (promoCode != null) ? promoCode : p.promo().code();
					discount = discount.add(nz(p.promo().discount()));
				}
			}
			items.add(item(b));
		}
		String rule = (left.signum() > 0) ? "The rest on the day, to your driver or guide" : null;
		String help = this.formSettings.current().help().whatsappNumber();
		return new Answer(legs.get(0).currency(),
				new Trip(total, paid, left, rule, (promoCode != null) ? new Promo(promoCode, discount) : null),
				new Contact((help != null && !help.isBlank()) ? help : null), items);
	}

	private Item item(BookingResponse.Booking b) {
		tools.jackson.databind.JsonNode t = b.transfer();
		boolean transfer = t != null && !t.isNull();
		List<People> people = (b.people() != null)
				? b.people().stream().map((x) -> new People(x.label(), x.count())).toList() : List.of();
		Guide guide = (b.guide() != null) ? new Guide(b.guide().name(), b.guide().type(), b.guide().languages(),
				b.guide().included(), b.guide().extra()) : null;
		List<Extra> extras = (b.price().extras() != null) ? b.price()
			.extras()
			.stream()
			.map((e) -> new Extra(e.name(), e.quantity(), e.amount()))
			.toList() : List.of();
		String pickup = (b.pickupAddress() != null && !b.pickupAddress().isBlank()) ? b.pickupAddress().strip()
				: (b.pickupZone() != null) ? b.pickupZone().zone() : null;
		String dropoff = (b.dropoffZone() != null) ? b.dropoffZone().zone()
				: (b.dropoff() != null) ? b.dropoff().address() : null;
		Route route = transfer ? new Route(t.path("from").path("label").asString(null),
				t.path("to").path("label").asString(null)) : null;
		return new Item(b.reference(), transfer ? "transfer" : "tour", transfer ? t.path("leg").asString(null) : null,
				clientStatus(b.status()), (b.product() != null) ? b.product().name() : null, b.optionName(),
				(b.tripDate() != null) ? b.tripDate().toString() : null, b.timeText(), b.startsNextDay(), people,
				transfer ? null : guide, pickup, dropoff, route, transfer ? b.flight() : null,
				(transfer && b.vehicleClass() != null) ? b.vehicleClass().name() : null, extras, b.total(),
				transfer ? null : freeUntil(b));
	}

	/** A tour's free cancellation deadline (the product's hours before the trip start); null = none. */
	private OffsetDateTime freeUntil(BookingResponse.Booking b) {
		if (b.product() == null || b.tripDate() == null || "CANCELLED".equals(b.status())) {
			return null;
		}
		List<Integer> hours = this.jdbc.queryForList(
				"SELECT free_cancellation_hours FROM products WHERE id = ? AND free_cancellation_hours IS NOT NULL",
				Integer.class, b.product().id());
		return hours.isEmpty() ? null
				: b.tripStart().atZone(this.zone).minusHours(hours.get(0)).toOffsetDateTime();
	}

	private static BigDecimal nz(BigDecimal value) {
		return (value != null) ? value : BigDecimal.ZERO;
	}

}
