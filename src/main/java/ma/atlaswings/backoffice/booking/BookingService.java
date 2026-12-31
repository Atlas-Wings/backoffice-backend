package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.booking.BookingPricing.ExtraLine;
import ma.atlaswings.backoffice.booking.BookingPricing.PeopleLine;
import ma.atlaswings.backoffice.booking.BookingResponse.Assignment;
import ma.atlaswings.backoffice.booking.BookingResponse.Booking;
import ma.atlaswings.backoffice.booking.BookingResponse.CancelInfo;
import ma.atlaswings.backoffice.booking.BookingResponse.Customer;
import ma.atlaswings.backoffice.booking.BookingResponse.FleetMember;
import ma.atlaswings.backoffice.booking.BookingResponse.FleetRef;
import ma.atlaswings.backoffice.booking.BookingResponse.GuideCopy;
import ma.atlaswings.backoffice.booking.BookingResponse.HistoryEntry;
import ma.atlaswings.backoffice.booking.BookingResponse.PeopleCount;
import ma.atlaswings.backoffice.booking.BookingResponse.Previous;
import ma.atlaswings.backoffice.booking.BookingResponse.Price;
import ma.atlaswings.backoffice.booking.BookingResponse.ProductDetails;
import ma.atlaswings.backoffice.booking.BookingResponse.ProductRef;
import ma.atlaswings.backoffice.booking.BookingResponse.Quote;
import ma.atlaswings.backoffice.booking.BookingResponse.Ref;
import ma.atlaswings.backoffice.booking.BookingResponse.Row;
import ma.atlaswings.backoffice.booking.BookingResponse.SeatsThatDay;
import ma.atlaswings.backoffice.booking.BookingResponse.Trip;
import ma.atlaswings.backoffice.booking.BookingResponse.TripRef;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.common.PhoneNumbers;
import ma.atlaswings.backoffice.configuration.FormSettingsService;
import ma.atlaswings.backoffice.product.OptionDefaults;
import ma.atlaswings.backoffice.product.PickupZones;
import ma.atlaswings.backoffice.product.ProductCalendarService;
import ma.atlaswings.backoffice.product.ProductCalendarService.ProductDay;
import ma.atlaswings.backoffice.product.ProductRequest;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPickup;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleType;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Module 4, Bookings (BKG-01..12, 22..31). OWNER and MANAGER manage every booking; a FLEET user
 * only reads the trips assigned to it ({@link #trips}). Every change is in the action log,
 * category OPERATIONS, target BOOKING. Prices are a snapshot: they change only when the date,
 * the option or the people change (owner rule).
 */
@Service
public class BookingService {

	static final String TARGET = "BOOKING";

	static final String CURRENCY = "EUR";

	/** AWAITING_PAYMENT (batch 11): a form booking waiting for its online payment (seats held). */
	static final List<String> STATUSES = List.of("NEW", "AWAITING_PAYMENT", "CONFIRMED", "ASSIGNED", "DONE",
			"CANCELLED");

	/** Batch 8: derived from amountPaid ({@link #paymentStatus}); PARTIALLY_PAID = "Partly paid". */
	static final List<String> PAYMENT_STATUSES = List.of("UNPAID", "DEPOSIT_PAID", "PARTIALLY_PAID", "FULLY_PAID");

	public static final List<String> CANCEL_REASONS = List.of("customer_request", "no_show", "weather",
			"vehicle_problem", "duplicate", "other");

	/** BKG-05: no 0/O or 1/I. */
	static final String REFERENCE_LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

	private static final int PAGE_SIZE_MAX = 100;

	private static final Pattern TIME = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");

	private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	private static final DateTimeFormatter CARD_DATE = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

	/**
	 * The order inside one day (owner, 2026-12-30): no time first ("No time" and old bookings without a time), then
	 * time slots by their first window start, then start times by the clock, the next-day starts last.
	 */
	static final String DAY_GROUP = "(CASE WHEN b.start_time IS NULL THEN (CASE WHEN b.schedule_mode = 'open' THEN 1 "
			+ "ELSE 0 END) WHEN b.starts_next_day THEN 3 ELSE 2 END)";

	static final String DAY_TIME = "coalesce(b.start_time, b.schedule_windows -> 0 ->> 'from')";

	/** trip date, then the order inside the day; "DESC" = the exact reverse. */
	public static String byTrip(String direction) {
		return "b.trip_date " + direction + ", " + DAY_GROUP + " " + direction + ", " + DAY_TIME + " " + direction
				+ " NULLS " + ("DESC".equals(direction) ? "LAST" : "FIRST") + ", b.id " + direction;
	}

	private static final Map<String, String> SORTS = Map.of("-createdAt", "b.created_at DESC, b.id", "createdAt",
			"b.created_at ASC, b.id", "tripDate", byTrip("ASC"), "-tripDate", byTrip("DESC"));

	private static final Map<String, String> GUIDE_LABELS = Map.of("driver", "Driver guide", "local", "Local guide",
			"certified", "Certified guide", "cookingInstructor", "Cooking instructor");

	/** The reason when the pickup point is outside every zone of the option. */
	public static final String PICKUP_OUT_OF_ZONE = "pickup: outside every pickup zone";

	/** Batch 13: a drop-off point outside every drop-off ring. */
	public static final String DROPOFF_OUT_OF_ZONE = "dropoff: outside the drop-off zones";

	private static final TypeReference<List<PeopleLine>> PEOPLE = new TypeReference<>() {
	};

	private static final TypeReference<List<ExtraLine>> EXTRAS = new TypeReference<>() {
	};

	private static final String SELECT = """
			SELECT b.*, p.name AS product_name, p.category_id AS product_category_id,
			       coalesce((p.pickup ->> 'available')::boolean, false) AS product_pickup,
			       (SELECT i.id FROM product_images i WHERE i.product_id = p.id ORDER BY i.position LIMIT 1) AS main_image_id,
			       vc.name AS vc_name, br.name AS brand_name, ch.name AS channel_name,
			       ua.display_name AS assigned_name, ua.fleet_type AS assigned_fleet_type, ua.phone AS assigned_phone,
			       uc.display_name AS created_by_name, uu.display_name AS updated_by_name,
			       ux.display_name AS cancelled_by_name
			FROM bookings b
			JOIN products p ON p.id = b.product_id
			LEFT JOIN vehicle_classes vc ON vc.id = b.vehicle_class_id
			LEFT JOIN brands br ON br.id = b.brand_id
			LEFT JOIN channels ch ON ch.id = b.channel_id
			LEFT JOIN users ua ON ua.id = b.assigned_to
			LEFT JOIN users uc ON uc.id = b.created_by
			LEFT JOIN users uu ON uu.id = b.updated_by
			LEFT JOIN users ux ON ux.id = b.cancelled_by
			""";

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final ProductCalendarService calendar;

	private final FormSettingsService formSettings;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ZoneId zone;

	private final SecureRandom random = new SecureRandom();

	private final ma.atlaswings.backoffice.payment.PaymentGateway gateway;

	private final ma.atlaswings.backoffice.payment.OnlinePaymentService onlinePayments;

	private final BookingEmails bookingEmails;

	private final ma.atlaswings.backoffice.promo.PromoService promos;

	/** Batch 23: receipts and invoices. */
	@org.springframework.beans.factory.annotation.Autowired
	private ma.atlaswings.backoffice.billing.Billing billing;

	public BookingService(JdbcTemplate jdbc, JsonMapper json, ProductCalendarService calendar,
			FormSettingsService formSettings, AuditLog auditLog, Clock clock,
			@Value("${app.time-zone}") String timeZone, ma.atlaswings.backoffice.payment.PaymentGateway gateway,
			ma.atlaswings.backoffice.payment.OnlinePaymentService onlinePayments, BookingEmails bookingEmails,
			ma.atlaswings.backoffice.promo.PromoService promos) {
		this.promos = promos;
		this.bookingEmails = bookingEmails;
		this.gateway = gateway;
		this.onlinePayments = onlinePayments;
		this.jdbc = jdbc;
		this.json = json;
		this.calendar = calendar;
		this.formSettings = formSettings;
		this.auditLog = auditLog;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	// ---------------------------------------------------------------- list and details

	/**
	 * BKG-04, 06, 07: newest first by default. Archive (owner, 2026-12-22): DONE bookings are only in the archive
	 * (archived=true); the normal list and its counts never have them (status=DONE there = an empty page).
	 * @throws ApiException 400 invalid_filter
	 */
	@Transactional(readOnly = true)
	public BookingResponse.Page list(Filters f) {
		LocalDate today = today();
		List<String> reasons = new ArrayList<>();
		int page = (f.page() != null) ? f.page() : 0;
		int size = (f.size() != null) ? f.size() : 25;
		if (page < 0) {
			reasons.add("page: 0 or more");
		}
		if (size < 1 || size > PAGE_SIZE_MAX) {
			reasons.add("size: 1 to " + PAGE_SIZE_MAX);
		}
		String sort = (f.sort() == null || f.sort().isBlank()) ? "-createdAt" : f.sort().strip();
		if (!SORTS.containsKey(sort)) {
			reasons.add("sort: -createdAt, createdAt, tripDate or -tripDate");
		}
		String status = upper(f.status());
		if (status != null && !STATUSES.contains(status)) {
			reasons.add("status: one of " + String.join(", ", STATUSES));
		}
		String payment = upper(f.paymentStatus());
		if (payment != null && !PAYMENT_STATUSES.contains(payment)) {
			reasons.add("paymentStatus: one of " + String.join(", ", PAYMENT_STATUSES));
		}
		LocalDate from = date(f.from(), "from", reasons);
		LocalDate to = date(f.to(), "to", reasons);
		UUID assignedTo = null;
		boolean unassigned = "none".equalsIgnoreCase(blankToNull(f.assignedTo()));
		if (!unassigned && blankToNull(f.assignedTo()) != null) {
			try {
				assignedTo = UUID.fromString(f.assignedTo().strip());
			}
			catch (IllegalArgumentException ex) {
				reasons.add("assignedTo: a user id or none");
			}
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_filter", "The filters are not valid", reasons);
		}

		StringBuilder where = new StringBuilder(" WHERE true");
		List<Object> args = new ArrayList<>();
		String search = blankToNull(f.search());
		if (search != null) {
			String like = "%" + search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
				.replace("_", "\\_") + "%";
			String digits = search.replaceAll("[^0-9]", "");
			where.append(" AND (lower(b.reference) LIKE ? OR lower(b.customer_name) LIKE ? OR lower(coalesce(")
				.append("b.customer_email, '')) LIKE ?");
			args.add(like);
			args.add(like);
			args.add(like);
			if (digits.length() >= 3) {
				where.append(" OR b.customer_phone LIKE ?");
				args.add("%" + digits + "%");
			}
			where.append(")");
		}
		if (payment != null) {
			where.append(" AND b.payment_status = ?");
			args.add(payment);
		}
		if (from != null) {
			where.append(" AND b.trip_date >= ?");
			args.add(Date.valueOf(from));
		}
		if (to != null) {
			where.append(" AND b.trip_date <= ?");
			args.add(Date.valueOf(to));
		}
		if (f.productId() != null) {
			where.append(" AND b.product_id = ?");
			args.add(f.productId());
		}
		if ("transfer".equals(f.type())) {
			where.append(" AND b.transfer IS NOT NULL");
		}
		if (f.categoryId() != null) {
			where.append(" AND p.category_id IN").append("""
					 (WITH RECURSIVE tree AS (SELECT id, 0 AS depth FROM categories WHERE id = ?
					 UNION ALL SELECT c.id, tree.depth + 1 FROM categories c JOIN tree ON c.parent_id = tree.id
					 WHERE tree.depth < 20) SELECT id FROM tree)""");
			args.add(f.categoryId());
		}
		if (f.brandId() != null) {
			where.append(" AND b.brand_id = ?");
			args.add(f.brandId());
		}
		// V70: the bookings whose client will send the pickup place later.
		if (Boolean.TRUE.equals(f.pickupLater())) {
			where.append(" AND b.pickup_later");
		}
		// Batch 17: "See its bookings" of a promo code.
		if (f.promoCode() != null && !f.promoCode().isBlank()) {
			where.append(" AND upper(b.promo ->> 'code') = ?");
			args.add(f.promoCode().strip().toUpperCase(Locale.ROOT));
		}
		if (f.channelId() != null) {
			where.append(" AND b.channel_id = ?");
			args.add(f.channelId());
		}
		if (unassigned) {
			where.append(" AND b.assigned_to IS NULL");
		}
		else if (assignedTo != null) {
			where.append(" AND b.assigned_to = ?");
			args.add(assignedTo);
		}

		// The tab counts: every filter except the status ones.
		Map<String, Long> counts = new LinkedHashMap<>();
		counts.put("all", 0L);
		STATUSES.forEach((s) -> counts.put(s, 0L));
		List<Object> countArgs = new ArrayList<>(args);
		countArgs.add(Date.valueOf(today));
		this.jdbc.query("SELECT b.status, count(*) AS n, count(*) FILTER (WHERE b.status = 'NEW' AND b.trip_date < ?) AS c"
				+ " FROM bookings b JOIN products p ON p.id = b.product_id" + where + " GROUP BY b.status",
				(rs) -> {
					counts.put(rs.getString("status"), rs.getLong("n"));
					counts.merge("all", rs.getLong("n"), Long::sum);
					counts.merge("toCheck", rs.getLong("c"), Long::sum);
				}, reorder(countArgs));
		counts.putIfAbsent("toCheck", 0L);
		// The archive: every DONE booking. counts.archived = the DONE bookings with the same filters (both lists).
		boolean archived = Boolean.TRUE.equals(f.archived());
		long done = counts.get("DONE");
		counts.put("archived", done);
		if (archived) {
			STATUSES.forEach((s) -> counts.put(s, 0L));
			counts.put("DONE", done);
			counts.put("all", done);
			counts.put("toCheck", 0L);
			where.append(" AND b.status = 'DONE'");
		}
		else {
			counts.put("all", counts.get("all") - done);
			counts.put("DONE", 0L);
			where.append(" AND b.status <> 'DONE'");
		}

		if (status != null) {
			where.append(" AND b.status = ?");
			args.add(status);
		}
		if (Boolean.TRUE.equals(f.toCheck())) {
			where.append(" AND b.status = 'NEW' AND b.trip_date < ?");
			args.add(Date.valueOf(today));
		}
		Long total = this.jdbc.queryForObject(
				"SELECT count(*) FROM bookings b JOIN products p ON p.id = b.product_id" + where, Long.class,
				args.toArray());
		List<Object> pageArgs = new ArrayList<>(args);
		pageArgs.add(size);
		pageArgs.add((long) page * size);
		List<Stored> stored = this.jdbc.query(SELECT + where + " ORDER BY " + SORTS.get(sort) + " LIMIT ? OFFSET ?",
				this::stored, pageArgs.toArray());
		Map<UUID, LatestPayment> latest = latestPayments(stored.stream().map(Stored::id).toList());
		List<Row> rows = stored.stream()
			.map((s) -> row(s, today, latest.getOrDefault(s.id(), (s.amountPaid().signum() > 0 && !s.paidBySystem())
					? new LatestPayment("CASH", null, null, null) : null)))
			.toList();
		long totalItems = (total != null) ? total : 0;
		return new BookingResponse.Page(rows, page, size, totalItems, (int) ((totalItems + size - 1) / size), counts);
	}

	/** The count query puts the "today" argument first (it is in the SELECT list). */
	private static Object[] reorder(List<Object> args) {
		List<Object> ordered = new ArrayList<>();
		ordered.add(args.get(args.size() - 1));
		ordered.addAll(args.subList(0, args.size() - 1));
		return ordered.toArray();
	}

	/**
	 * BKG-08: the details, with the history. Opening it marks it as seen.
	 * @throws ApiException 404 booking_not_found
	 */
	@Transactional
	public Booking get(UUID id) {
		this.jdbc.update("UPDATE bookings SET seen_at = ? WHERE id = ? AND seen_at IS NULL", now(), id);
		return details(load(id));
	}

	/** The details for the receipt emails (batch 15): like {@link #get} without marking it seen. */
	@Transactional(readOnly = true, propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
	public Booking forEmail(UUID id) {
		return details(load(id));
	}

	// ---------------------------------------------------------------- create, edit, quote

	/**
	 * The live price and the seats check of a draft (the New / Edit page). Never saves.
	 * @param bookingId the booking being edited (its own seats are not counted), or null
	 */
	@Transactional(readOnly = true)
	public Quote quote(BookingInput in, UUID bookingId) {
		Stored existing = (bookingId != null) ? load(bookingId) : null;
		Draft d = build(in, existing, true);
		List<String> problems = new ArrayList<>(d.reasons);
		if (d.seatProblem != null) {
			problems.add(d.seatProblem);
		}
		Price price = (d.people != null)
				? new Price(d.people, d.extras, d.total, d.depositDue, BigDecimal.ZERO.setScale(2), d.total,
						d.paymentRule, (d.pickupZone != null) ? d.pickupZone.price() : null,
						(d.guide != null) ? d.guide.price() : null,
						(d.dropoffZone != null) ? d.dropoffZone.price() : null, null, d.total, d.safety,
						(d.customPrice != null) ? d.customPrice.computedTotal() : d.total,
						(d.customPrice != null) ? d.customPrice.total() : null,
						(d.customPrice != null) ? d.customPrice.deposit() : null, null, null)
				: null;
		return new Quote(problems.isEmpty(), problems, d.warnings, price, d.seats,
				(d.day != null) ? new SeatsThatDay(d.taken, d.day.seatsLimit()) : null,
				(d.day != null) ? seatsLeft(d.day.seatsLimit(), d.taken) : Integer.valueOf(0),
				d.day != null && d.day.open());
	}

	/**
	 * BKG-26..28: a booking added by hand, with the same rules as the form. CONFIRMED by default.
	 * @throws ApiException 400 invalid_booking, 404 product_not_found, 409 not_enough_seats
	 */
	@Transactional
	public Booking create(UUID actorId, BookingInput in) {
		Draft d = build(in, null, false);
		d.throwIfInvalid();
		UUID id = UUID.randomUUID();
		Timestamp now = now();
		this.jdbc.update("""
				INSERT INTO bookings (id, reference, product_id, option_id, option_name, trip_date, start_time, status,
				       payment_status, people, people_count, seats, extras, payment_rule, total, deposit_due, amount_paid,
				       pickup_address, flight, customer_name, customer_phone, customer_email, source, brand_id,
				       channel_id, internal_note, seen_at, created_at, created_by, updated_at, updated_by, pickup_zone,
				       guide, dropoff, option_privacy, vehicle_class_id, dropoff_zone, safety)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'UNPAID', ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?, ?, 0, ?, ?, ?, ?, ?,
				        'MANUAL', ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb)""", id, newReference(), d.productId, d.option.id(),
				d.option.name(), Date.valueOf(d.tripDate), d.startTime, d.status, write(d.people), d.peopleCount,
				d.seats, write(d.extras), write(d.paymentRule), d.total, d.depositDue, d.pickupAddress, d.flight,
				d.customerName, d.customerPhone, d.customerEmail, d.brandId, d.channelId, d.internalNote, now, now,
				actorId, now, actorId, zoneJson(d.pickupZone), json(d.guide), json(d.dropoff), d.optionPrivacy,
				vehicleId(d), zoneJson(d.dropoffZone), write(d.safety));
		this.jdbc.update("""
				UPDATE bookings SET pickup_later = ?, starts_next_day = ?, schedule_mode = ?, schedule_windows = ?::jsonb
				WHERE id = ?""", d.pickupLater, d.startsNextDay, d.scheduleMode,
				(d.scheduleWindows != null) ? write(d.scheduleWindows) : null, id);
		customPriceSaved(actorId, id, d, null);
		// Batch 23: the booking's receipt (its number in the same transaction).
		this.billing.issueReceipt(id, actorId);
		Stored created = load(id);
		this.auditLog.record(AuditAction.BOOKING_CREATED, actorId, TARGET, id, null, view(created));
		// Owner, 2026-12-31: every booking added by hand emails the client, no switch: Confirmed = the confirmation,
		// New = "request received". Sent after the commit (once: this save is the only trigger); a failed email
		// never fails the booking; no address = nothing sent.
		boolean address = created.customerEmail() != null && !created.customerEmail().isBlank();
		if (address) {
			this.bookingEmails.customer(id);
		}
		return details(created).withCustomerEmail(address ? "queued" : "no_address");
	}

	/**
	 * A request from the public booking form: a NEW booking, source FORM, not seen, no user. The
	 * same rules as a manual booking, and a brand stop blocks it (owner). Nothing is saved when
	 * it is rejected.
	 * @param in the booking (status ignored; brandId required)
	 * @param formDetails what the form sent that has no column (see V22)
	 * @return the reference, or the reasons it was rejected
	 * @throws ApiException 404 product_not_found
	 */
	@Transactional
	public FormOutcome createFromForm(BookingInput in, Map<String, Object> formDetails) {
		return createFromForm(in, formDetails, null);
	}

	/**
	 * Batch 17: with a promo code, checked again here with the code's row locked (its last use can't be taken twice)
	 * and taken off the total before the deposit is worked out.
	 * @throws ma.atlaswings.backoffice.promo.PromoService.Rejected the code can't be used (nothing saved)
	 */
	@Transactional
	public FormOutcome createFromForm(BookingInput in, Map<String, Object> formDetails, String promoCode) {
		// Batch 16: the same lock as the spot holds (SpotHolds.lockDay): a hold and a booking for the last spots wait
		// for each other.
		if (in.productId() != null && in.optionId() != null && in.tripDate() != null) {
			this.jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class,
					"spots:" + in.productId() + ":" + in.optionId() + ":" + in.tripDate());
		}
		BookingInput request = new BookingInput(in.productId(), in.optionId(), in.tripDate(), in.startTime(),
				in.people(), in.extras(), in.pickupAddress(), in.flight(), in.customer(), in.brandId(), in.channelId(),
				"NEW", null, in.pickup(), in.guide(), in.vehicleClassId(), in.dropoff(), in.safety(), null,
				in.pickupLater(), in.guideLanguages(), in.guideId());
		Draft d = build(request, null, false);
		if (d.day != null && d.day.brandStopped()) {
			d.reasons.add("tripDate: this day is stopped");
		}
		// The form must send the pickup point when the option has pickup zones (contract).
		if (d.option != null && PickupZones.offered(d.option.pickup()) && in.pickup() == null
				&& !Boolean.TRUE.equals(in.pickupLater())) {
			d.reasons.add("pickup: required");
		}
		if (!d.reasons.isEmpty() || d.seatProblem != null) {
			return new FormOutcome(null, List.copyOf(d.reasons), d.seatProblem != null,
					(d.day != null && d.day.seatsLimit() != null) ? Math.max(0, d.day.seatsLimit() - d.taken) : 0);
		}
		if (promoCode != null && !promoCode.isBlank()) {
			ma.atlaswings.backoffice.promo.PromoService.Applied applied = this.promos.evaluate(promoCode, "booking",
					d.productId, d.total, d.customerEmail, true);
			d.promo = new PromoCopy(applied.id(), applied.code(), applied.type(), applied.value(), applied.discount(),
					applied.totalBefore());
			d.total = applied.newTotal();
			d.depositDue = BookingPricing.depositDue(d.paymentRule, d.total);
		}
		UUID id = UUID.randomUUID();
		Timestamp now = now();
		String reference = newReference();
		this.jdbc.update("""
				INSERT INTO bookings (id, reference, product_id, option_id, option_name, trip_date, start_time, status,
				       payment_status, people, people_count, seats, extras, payment_rule, total, deposit_due, amount_paid,
				       pickup_address, flight, customer_name, customer_phone, customer_email, source, brand_id,
				       channel_id, form_details, created_at, updated_at, pickup_zone, guide, dropoff, option_privacy,
				       vehicle_class_id, dropoff_zone, promo, promo_code_id, safety)
				VALUES (?, ?, ?, ?, ?, ?, ?, 'NEW', 'UNPAID', ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?, ?, 0, ?, ?, ?, ?, ?,
				        'FORM', ?, ?, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?, ?::jsonb)""", id, reference, d.productId, d.option.id(), d.option.name(),
				Date.valueOf(d.tripDate), d.startTime, write(d.people), d.peopleCount, d.seats, write(d.extras),
				write(d.paymentRule), d.total, d.depositDue, d.pickupAddress, d.flight, d.customerName, d.customerPhone,
				d.customerEmail, d.brandId, d.channelId, write(formDetails), now, now, zoneJson(d.pickupZone),
				json(d.guide), json(d.dropoff), d.optionPrivacy, vehicleId(d), zoneJson(d.dropoffZone), json(d.promo),
				(d.promo != null) ? d.promo.promoCodeId() : null, write(d.safety));
		this.jdbc.update("""
				UPDATE bookings SET pickup_later = ?, starts_next_day = ?, schedule_mode = ?, schedule_windows = ?::jsonb
				WHERE id = ?""", d.pickupLater, d.startsNextDay, d.scheduleMode,
				(d.scheduleWindows != null) ? write(d.scheduleWindows) : null, id);
		this.billing.issueReceipt(id, null);
		this.auditLog.record(AuditAction.BOOKING_CREATED, null, TARGET, id, null, view(load(id)));
		return new FormOutcome(reference, List.of(), false, 0);
	}

	/**
	 * @param reference set when the booking was saved
	 * @param reasons the same reasons as a manual booking ("tripDate: ...", "people: ...")
	 * @param notEnoughSeats the day has fewer seats left than asked
	 * @param seatsLeft seats left that day (only with notEnoughSeats)
	 */
	public record FormOutcome(String reference, List<String> reasons, boolean notEnoughSeats, int seatsLeft) {
	}

	/** Seats left of a day; null limit = unlimited = null. */
	private static Integer seatsLeft(Integer limit, int taken) {
		return (limit == null) ? null : Math.max(0, limit - taken);
	}

	/**
	 * BKG-10..12: edit until locked. The status is not changed here.
	 * @throws ApiException 400 invalid_booking, 404, 409 booking_locked / invalid_status / not_enough_seats
	 */
	@Transactional
	public Booking update(UUID actorId, UUID id, BookingInput in) {
		Stored before = loadForUpdate(id);
		writable(before);
		if ("CANCELLED".equals(before.status())) {
			throw invalidStatus("A cancelled booking can't be edited.");
		}
		// Transfer form bookings (V51): the trip can't be edited in v1 (cancel and book again).
		if (count("SELECT count(*) FROM bookings WHERE id = ? AND transfer IS NOT NULL", id) > 0) {
			throw new ApiException(HttpStatus.CONFLICT, "transfer_booking_edit",
					"A transfer's trip can't be edited. Cancel it and ask the client to book again.");
		}
		Draft d = build(in, before, false);
		d.throwIfInvalid();
		this.jdbc.update("""
				UPDATE bookings SET product_id = ?, option_id = ?, option_name = ?, trip_date = ?, start_time = ?,
				       people = ?::jsonb, people_count = ?, seats = ?, extras = ?::jsonb, payment_rule = ?::jsonb,
				       total = ?, deposit_due = ?, amount_paid = least(amount_paid, ?), pickup_address = ?, flight = ?,
				       customer_name = ?, customer_phone = ?, customer_email = ?, brand_id = ?, channel_id = ?,
				       internal_note = ?, pickup_zone = ?::jsonb, guide = ?::jsonb, dropoff = ?::jsonb,
				       dropoff_zone = ?::jsonb, option_privacy = ?,
				       vehicle_class_id = coalesce(?, vehicle_class_id), promo = ?::jsonb, safety = ?::jsonb
				WHERE id = ?""", d.productId, d.option.id(), d.option.name(), Date.valueOf(d.tripDate), d.startTime,
				write(d.people), d.peopleCount, d.seats, write(d.extras), write(d.paymentRule), d.total, d.depositDue,
				d.total, d.pickupAddress, d.flight, d.customerName, d.customerPhone, d.customerEmail, d.brandId,
				d.channelId, d.internalNote, zoneJson(d.pickupZone), json(d.guide), json(d.dropoff),
				zoneJson(d.dropoffZone), d.optionPrivacy,
				vehicleId(d), json(d.promo), write(d.safety), id);
		// Batch 20: the agreed price (kept with its new computed total, set, or removed).
		this.jdbc.update("""
				UPDATE bookings SET custom_price = ?::jsonb, pickup_later = ?, starts_next_day = ?, schedule_mode = ?,
				       schedule_windows = ?::jsonb WHERE id = ?""", json(d.customPrice), d.pickupLater, d.startsNextDay,
				d.scheduleMode, (d.scheduleWindows != null) ? write(d.scheduleWindows) : null, id);
		customPriceSaved(actorId, id, d, before);
		rederivePayment(id);
		return logChange(actorId, AuditAction.BOOKING_UPDATED, before);
	}

	// ---------------------------------------------------------------- statuses and payment

	/** NEW → CONFIRMED. */
	@Transactional
	public Booking confirm(UUID actorId, UUID id) {
		Stored before = loadForUpdate(id);
		writable(before);
		if (!"NEW".equals(before.status())) {
			throw invalidStatus("Only a New booking can be confirmed.");
		}
		setStatus(id, "CONFIRMED");
		// Batch 15: the receipt email to the customer (after the commit; none without an email).
		this.bookingEmails.customer(id);
		return logChange(actorId, AuditAction.BOOKING_CONFIRMED, before);
	}

	/** CONFIRMED / ASSIGNED → DONE, from the trip day. */
	@Transactional
	public Booking done(UUID actorId, UUID id) {
		Stored before = loadForUpdate(id);
		writable(before);
		if (!"CONFIRMED".equals(before.status()) && !"ASSIGNED".equals(before.status())) {
			throw invalidStatus("Only a Confirmed or Assigned booking can be done.");
		}
		if (before.tripDate().isAfter(today())) {
			throw invalidStatus("A booking is done only from its trip date.");
		}
		setStatus(id, "DONE");
		return logChange(actorId, AuditAction.BOOKING_DONE, before);
	}

	/**
	 * NEW / CONFIRMED / ASSIGNED → CANCELLED. The seats go back; nothing is sent to the customer.
	 * @throws ApiException 400 invalid_cancel
	 */
	@Transactional
	public Booking cancel(UUID actorId, UUID id, BookingInput.Cancel body) {
		Stored before = loadForUpdate(id);
		writable(before);
		if (!List.of("NEW", "AWAITING_PAYMENT", "CONFIRMED", "ASSIGNED").contains(before.status())) {
			throw invalidStatus("Only a New, Awaiting payment, Confirmed or Assigned booking can be cancelled.");
		}
		List<String> reasons = new ArrayList<>();
		String reason = (body != null) ? blankToNull(body.reason()) : null;
		String note = (body != null) ? blankToNull(body.note()) : null;
		if (reason == null || !CANCEL_REASONS.contains(reason.strip())) {
			reasons.add("reason: one of " + String.join(", ", CANCEL_REASONS));
		}
		if (note != null && note.strip().length() > 500) {
			reasons.add("note: 500 characters at most");
		}
		if ("other".equals(reason) && note == null) {
			reasons.add("note: required when the reason is other");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_cancel", "The booking can't be cancelled", reasons);
		}
		this.jdbc.update("""
				UPDATE bookings SET status = 'CANCELLED', cancel_reason = ?, cancel_note = ?, cancelled_at = ?,
				       cancelled_by = ? WHERE id = ?""", reason.strip(), (note != null) ? note.strip() : null, now(),
				actorId, id);
		return logChange(actorId, AuditAction.BOOKING_CANCELLED, before);
	}

	/**
	 * Payment set by hand (no payment provider in v1). Batch 8: amountPaid is the truth and the status is
	 * derived from it. A menu choice (status only) sets the amount: Unpaid = 0, Deposit paid = the deposit
	 * due, Fully paid = the total ("Other amount" sends amountPaid). Both sent and not matching = 400
	 * payment_mismatch. Not on a cancelled booking.
	 * @throws ApiException 400 invalid_payment / payment_mismatch / booking_cancelled, 409 booking_locked
	 */
	@Transactional
	public Booking payment(UUID actorId, UUID id, BookingInput.PaymentChange body) {
		Stored before = loadForUpdate(id);
		writable(before);
		if ("CANCELLED".equals(before.status())) {
			throw ApiException.badRequest("booking_cancelled", "A cancelled booking's payment can't be changed",
					List.of("status: CANCELLED"));
		}
		String status = (body != null) ? upper(body.paymentStatus()) : null;
		BigDecimal amount = (body != null) ? body.amountPaid() : null;
		if (status == null && amount == null) {
			throw ApiException.badRequest("invalid_payment", "The payment is not valid",
					List.of("paymentStatus or amountPaid: required"));
		}
		if (status != null && !PAYMENT_STATUSES.contains(status)) {
			throw ApiException.badRequest("invalid_payment", "The payment is not valid",
					List.of("paymentStatus: one of " + String.join(", ", PAYMENT_STATUSES)));
		}
		if (amount == null) {
			amount = switch (status) {
				case "UNPAID" -> BigDecimal.ZERO;
				case "DEPOSIT_PAID" -> before.depositDue();
				case "FULLY_PAID" -> before.total();
				default -> throw ApiException.badRequest("invalid_payment", "The payment is not valid",
						List.of("amountPaid: required for PARTIALLY_PAID"));
			};
		}
		if (amount.signum() < 0 || amount.compareTo(before.total()) > 0 || amount.stripTrailingZeros().scale() > 2) {
			throw ApiException.badRequest("invalid_payment", "The payment is not valid",
					List.of("amountPaid: 0 to " + before.total().toPlainString() + " EUR, 2 decimals at most"));
		}
		amount = amount.setScale(2, RoundingMode.HALF_UP);
		// Batch 16b: how the new money was paid. Required when the amount goes up; a refund may leave it out.
		BigDecimal difference = amount.subtract(before.amountPaid());
		String methodText = (body != null && body.method() != null && !body.method().isBlank()) ? body.method() : null;
		ma.atlaswings.backoffice.payment.PaymentMethod method = ma.atlaswings.backoffice.payment.PaymentMethod
			.manualOf(methodText);
		if (methodText != null && method == null) {
			throw ApiException.badRequest("invalid_payment", "The payment is not valid", List.of("method: one of "
					+ String.join(", ", ma.atlaswings.backoffice.payment.PaymentMethod.manualCodes())));
		}
		if (difference.signum() > 0 && method == null) {
			throw ApiException.badRequest("invalid_payment", "The payment is not valid",
					List.of("method: required (one of "
							+ String.join(", ", ma.atlaswings.backoffice.payment.PaymentMethod.manualCodes()) + ")"));
		}
		String derived = paymentStatus(amount, before.total(), before.depositDue());
		if (status != null && !status.equals(derived)) {
			throw ApiException.badRequest("payment_mismatch", "The payment status does not match the amount paid",
					List.of("paymentStatus: " + amount.toPlainString() + " EUR paid of " + before.total().toPlainString()
							+ " is " + derived));
		}
		if (amount.compareTo(before.amountPaid()) == 0 && derived.equals(before.paymentStatus())) {
			return details(before);
		}
		this.jdbc.update(
				"UPDATE bookings SET payment_status = ?, amount_paid = ?, paid_by_system = false WHERE id = ?",
				derived, amount, id);
		if (difference.signum() != 0) {
			// A refund without a method: the last manual payment's, else cash.
			String how = (method != null) ? method.name() : this.jdbc.queryForList("""
					SELECT method FROM booking_payments WHERE booking_id = ? AND provider = 'manual' AND kind = 'payment'
					ORDER BY created_at DESC LIMIT 1""", String.class, id).stream().findFirst().orElse("CASH");
			this.jdbc.update("""
					INSERT INTO booking_payments (id, booking_id, provider, kind, amount, currency, method, created_at,
					                              created_by)
					VALUES (?, ?, 'manual', ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), id,
					(difference.signum() > 0) ? "payment" : "refund", difference.abs(), CURRENCY, how, now(), actorId);
		}
		return logChange(actorId, AuditAction.BOOKING_PAYMENT_CHANGED, before);
	}

	/**
	 * Batch 8: the payment status of an amount paid. 0 = UNPAID; the total or more = FULLY_PAID; exactly the
	 * deposit due (below the total) = DEPOSIT_PAID; anything else = PARTIALLY_PAID.
	 */
	static String paymentStatus(BigDecimal amountPaid, BigDecimal total, BigDecimal depositDue) {
		if (amountPaid == null || amountPaid.signum() <= 0) {
			return "UNPAID";
		}
		if (amountPaid.compareTo(total) >= 0) {
			return "FULLY_PAID";
		}
		if (depositDue != null && amountPaid.compareTo(depositDue) == 0) {
			return "DEPOSIT_PAID";
		}
		return "PARTIALLY_PAID";
	}

	/** Batch 8: after the total changed (an edit), the status follows the amount paid again. */
	private void rederivePayment(UUID id) {
		Stored s = load(id);
		String derived = paymentStatus(s.amountPaid(), s.total(), s.depositDue());
		if (!derived.equals(s.paymentStatus())) {
			this.jdbc.update("UPDATE bookings SET payment_status = ? WHERE id = ?", derived, id);
		}
	}

	// ---------------------------------------------------------------- assignment

	/** The Assign dialog: every active FLEET user and its trips that day. */
	@Transactional(readOnly = true)
	public List<FleetMember> fleet(String date) {
		List<String> reasons = new ArrayList<>();
		LocalDate day = date(date, "date", reasons);
		if (day == null) {
			reasons.add("date: required");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_filter", "The date is not valid", reasons);
		}
		return this.jdbc.query("""
				SELECT id, display_name, fleet_type, phone FROM users
				WHERE role = 'FLEET' AND enabled AND activated_at IS NOT NULL
				ORDER BY lower(display_name), id""", (rs, n) -> {
			UUID userId = rs.getObject("id", UUID.class);
			return new FleetMember(userId, rs.getString("display_name"), rs.getString("fleet_type"),
					rs.getString("phone"), tripsThatDay(userId, day, null));
		});
	}

	/**
	 * BKG-22..25: assign or reassign to a FLEET user (a driver or a car). Busy that day is
	 * allowed (the answer says so). WhatsApp = links the user opens (no API, owner).
	 * @throws ApiException 400 invalid_assignment, 409 booking_locked / invalid_status
	 */
	@Transactional
	public Assignment assign(UUID actorId, UUID id, BookingInput.Assign body) {
		Stored before = loadForUpdate(id);
		writable(before);
		if (!List.of("NEW", "CONFIRMED", "ASSIGNED").contains(before.status())) {
			throw invalidStatus("Only a New, Confirmed or Assigned booking can be assigned.");
		}
		List<String> reasons = new ArrayList<>();
		UUID userId = (body != null) ? body.userId() : null;
		if (userId == null || count("""
				SELECT count(*) FROM users WHERE id = ? AND role = 'FLEET' AND enabled AND activated_at IS NOT NULL""",
				userId) == 0) {
			reasons.add("userId: an active driver or car");
		}
		UUID vehicleClassId = (body != null) ? body.vehicleClassId() : null;
		if (vehicleClassId != null
				&& count("SELECT count(*) FROM vehicle_classes WHERE id = ? AND active", vehicleClassId) == 0) {
			reasons.add("vehicleClassId: an active vehicle class");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_assignment", "The booking can't be assigned", reasons);
		}
		boolean reassign = before.assignedTo() != null && !before.assignedTo().equals(userId);
		boolean newUser = !userId.equals(before.assignedTo());
		this.jdbc.update("""
				UPDATE bookings SET status = 'ASSIGNED', assigned_to = ?, assigned_at = ?, vehicle_class_id = ?
				WHERE id = ?""", userId, newUser ? now() : Timestamp.from(before.assignedAt()), vehicleClassId, id);
		Booking booking = logChange(actorId, AuditAction.BOOKING_ASSIGNED, before);
		Stored after = load(id);
		List<TripRef> busy = tripsThatDay(userId, after.tripDate(), id);
		Previous previous = null;
		if (reassign) {
			String text = "Hello " + before.assignedName() + ", the trip " + before.reference() + " on "
					+ CARD_DATE.format(before.tripDate()) + ((before.startTime() != null) ? " at " + before.timeText() : "")
					+ " is no longer yours. Thank you.";
			previous = new Previous(before.assignedTo(), before.assignedName(), before.assignedPhone(),
					whatsappUrl(before.assignedPhone(), text));
		}
		return new Assignment(booking, !busy.isEmpty(), busy, whatsappUrl(after.assignedPhone(), cardText(after)),
				previous);
	}

	/** ASSIGNED → CONFIRMED, nobody assigned. */
	@Transactional
	public Booking unassign(UUID actorId, UUID id) {
		Stored before = loadForUpdate(id);
		writable(before);
		if (!"ASSIGNED".equals(before.status())) {
			throw invalidStatus("Only an Assigned booking can be unassigned.");
		}
		this.jdbc.update("""
				UPDATE bookings SET status = 'CONFIRMED', assigned_to = NULL, assigned_at = NULL WHERE id = ?""", id);
		return logChange(actorId, AuditAction.BOOKING_UNASSIGNED, before);
	}

	// ---------------------------------------------------------------- fleet: my trips

	/**
	 * BKG-02, 25: only the caller's trips. next = from today (ASSIGNED, soonest first); past =
	 * before today (ASSIGNED or DONE, newest first, 100 at most).
	 */
	@Transactional(readOnly = true)
	public List<Trip> trips(UUID userId, String when) {
		boolean past = "past".equalsIgnoreCase(blankToNull(when));
		if (!past && blankToNull(when) != null && !"next".equalsIgnoreCase(when.strip())) {
			throw ApiException.badRequest("invalid_filter", "The filter is not valid", List.of("when: next or past"));
		}
		String sql = past
				? " WHERE b.assigned_to = ? AND b.status IN ('ASSIGNED', 'DONE') AND b.trip_date < ?"
						+ " ORDER BY " + byTrip("DESC") + " LIMIT 100"
				: " WHERE b.assigned_to = ? AND b.status = 'ASSIGNED' AND b.trip_date >= ?"
						+ " ORDER BY " + byTrip("ASC");
		return this.jdbc.query(SELECT + sql, this::stored, userId, Date.valueOf(today()))
			.stream()
			.map(this::trip)
			.toList();
	}

	/** @throws ApiException 403 not_your_trip (also when it does not exist) */
	@Transactional(readOnly = true)
	public Trip trip(UUID userId, UUID id) {
		List<Stored> found = this.jdbc.query(SELECT + """
				 WHERE b.id = ? AND b.assigned_to = ? AND b.status IN ('ASSIGNED', 'DONE')""", this::stored, id,
				userId);
		if (found.isEmpty()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "not_your_trip", "This trip is not assigned to you");
		}
		return trip(found.get(0));
	}

	// ---------------------------------------------------------------- lock (BKG-29..31)

	/**
	 * Locks the bookings whose trip date is before today (and not NEW): CONFIRMED / ASSIGNED →
	 * DONE, and not Fully paid → Fully paid by the system. Cancelled ones are only locked. NEW ones
	 * stay open ("to check", owner). Run every night and at start-up.
	 * @return how many were locked
	 */
	@Transactional
	public int lockPast() {
		LocalDate today = today();
		List<UUID> ids = this.jdbc.queryForList("""
				SELECT id FROM bookings WHERE locked_at IS NULL AND status <> 'NEW' AND trip_date < ?
				ORDER BY trip_date, id FOR UPDATE SKIP LOCKED""", UUID.class, Date.valueOf(today));
		Timestamp now = now();
		for (UUID id : ids) {
			Stored before = load(id);
			boolean cancelled = "CANCELLED".equals(before.status());
			String status = ("CONFIRMED".equals(before.status()) || "ASSIGNED".equals(before.status())) ? "DONE"
					: before.status();
			boolean pay = !cancelled && !"FULLY_PAID".equals(before.paymentStatus());
			this.jdbc.update("""
					UPDATE bookings SET locked_at = ?, status = ?, payment_status = ?, amount_paid = ?,
					       paid_by_system = ? WHERE id = ?""", now, status,
					pay ? "FULLY_PAID" : before.paymentStatus(), pay ? before.total() : before.amountPaid(),
					pay || before.paidBySystem(), id);
			Stored after = load(id);
			Map<String, Object> old = new LinkedHashMap<>();
			Map<String, Object> next = new LinkedHashMap<>();
			old.put("locked", false);
			next.put("locked", true);
			diff(view(before), view(after), old, next);
			this.auditLog.record(AuditAction.BOOKING_LOCKED, null, TARGET, id, old, next);
		}
		return ids.size();
	}

	// ---------------------------------------------------------------- the rules

	private Draft build(BookingInput in, Stored existing, boolean quote) {
		Draft d = new Draft();
		LocalDate today = today();
		if (in == null) {
			d.reasons.add("body: required");
			return d;
		}
		if (in.productId() == null) {
			d.reasons.add("productId: required");
		}
		LocalDate date = null;
		if (blankToNull(in.tripDate()) == null) {
			d.reasons.add("tripDate: required");
		}
		else {
			date = date(in.tripDate(), "tripDate", d.reasons);
		}
		String startTime = blankToNull(in.startTime());
		// Open hours (batch 6): no start time; required otherwise (checked once the option is known).
		boolean timeMissing = startTime == null;
		if (!timeMissing && !TIME.matcher(startTime.strip()).matches()) {
			d.reasons.add("startTime: HH:mm");
			startTime = null;
		}
		else if (!timeMissing) {
			startTime = startTime.strip();
		}
		if (!quote) {
			// A quote prices a draft: the customer may still be empty (contract).
			customer(in.customer(), d);
		}
		d.pickupAddress = text(in.pickupAddress(), "pickupAddress", 200, d.reasons);
		d.flight = text(in.flight(), "flight", 40, d.reasons);
		d.internalNote = text(in.internalNote(), "internalNote", 2000, d.reasons);
		if (in.brandId() != null && count("SELECT count(*) FROM brands WHERE id = ?", in.brandId()) == 0) {
			d.reasons.add("brandId: unknown brand");
		}
		if (in.channelId() != null && count("SELECT count(*) FROM channels WHERE id = ?", in.channelId()) == 0) {
			d.reasons.add("channelId: unknown channel");
		}
		d.brandId = in.brandId();
		d.channelId = in.channelId();
		if (existing == null) {
			String status = upper(in.status());
			if (status != null && !"CONFIRMED".equals(status) && !"NEW".equals(status)) {
				d.reasons.add("status: CONFIRMED or NEW");
			}
			d.status = (status != null) ? status : "CONFIRMED";
		}
		if (in.productId() == null || date == null) {
			if (timeMissing) {
				d.reasons.add("startTime: HH:mm");
			}
			return d;
		}

		if (!quote) {
			this.calendar.lockProduct(in.productId());
		}
		ProductDay day = this.calendar.productDay(in.productId(), in.optionId(), date, in.brandId());
		ProductRequest product = day.product();
		d.day = day;
		if (day.brandStopped()) {
			d.warnings.add("brand_stopped");
		}
		d.productId = in.productId();
		d.tripDate = date;
		d.startTime = startTime;
		boolean productChanged = existing == null || !existing.productId().equals(in.productId());
		boolean dateChanged = productChanged || !existing.tripDate().equals(date);
		if (productChanged && !Boolean.TRUE.equals(product.active())) {
			d.reasons.add("productId: this product is turned off");
		}
		if (dateChanged) {
			if (date.isBefore(today)) {
				d.reasons.add("tripDate: in the past");
			}
			else if (day.stopped()) {
				d.reasons.add("tripDate: this day is stopped");
			}
			else if (!day.open()) {
				d.reasons.add("tripDate: this day is closed");
			}
		}
		Option option = product.options()
			.stream()
			.filter((o) -> o.id() != null && o.id().equals(in.optionId()))
			.findFirst()
			.orElse(null);
		if (option == null) {
			d.reasons.add("optionId: not an option of this product");
			if (timeMissing) {
				d.reasons.add("startTime: HH:mm");
			}
		}
		else if (OptionDefaults.noStartTime(option)) {
			// Open hours or "No time": the booking has no start time.
			startTime = null;
		}
		else if (timeMissing) {
			d.reasons.add("startTime: HH:mm");
		}
		else if (startTime != null && !option.startTimes().contains(startTime)) {
			d.reasons.add("startTime: not a start time of this option");
		}
		d.startTime = startTime;
		// Option times (2026-12-30): a start after midnight in a window that began the evening before. Saved on the
		// booking as made, so a later schedule edit never moves an old booking.
		d.startsNextDay = startTime != null && OptionDefaults.nextDay(option, startTime);
		// The mode (and open hours) as booked: "No time" and open bookings both have no start time.
		if (option != null) {
			ProductRequest.OptionSchedule schedule = OptionDefaults.schedule(option);
			d.scheduleMode = schedule.mode();
			d.scheduleWindows = "open".equals(schedule.mode()) ? schedule.windows() : null;
		}
		d.option = option;

		// People (V42): the option's codes: "traveler", or its types. Min/max people = the option's capacity.
		List<String> codes = (option != null) ? OptionDefaults.peopleCodes(product, option) : List.of();
		Map<String, Integer> counts = new LinkedHashMap<>();
		Map<String, Integer> given = OptionDefaults.travelersCompat(product, option,
				(in.people() != null) ? in.people() : Map.of(), (n) -> n);
		for (Map.Entry<String, Integer> entry : given.entrySet()) {
			if (option != null && !codes.contains(entry.getKey())) {
				d.reasons.add("people." + entry.getKey() + ": not a people type of this option");
			}
			else if (entry.getValue() == null || entry.getValue() < 0 || entry.getValue() > 500) {
				d.reasons.add("people." + entry.getKey() + ": 0 to 500");
			}
			else if (entry.getValue() > 0) {
				counts.put(entry.getKey(), entry.getValue());
			}
		}
		int peopleCount = counts.values().stream().mapToInt(Integer::intValue).sum();
		if (peopleCount < 1) {
			d.reasons.add("people: at least 1 person");
		}
		// Batch 15: travelers ranges price up to the last range's to.
		Integer lastTicket = (option != null) ? OptionDefaults.people(product, option).lastPricedTicket() : null;
		if (lastTicket != null && peopleCount > lastTicket) {
			d.reasons.add("people: " + peopleCount + " travelers is more than the last price range (" + lastTicket
					+ ")");
		}
		vehicle(in, existing, product, option, peopleCount, d);

		// Extras (PRD-28..31).
		List<BookingInput.ExtraChoice> chosen = (in.extras() != null) ? in.extras() : List.of();
		Set<UUID> seen = new HashSet<>();
		List<Extra> productExtras = (product.extras() != null) ? product.extras() : List.of();
		for (int i = 0; i < chosen.size(); i++) {
			BookingInput.ExtraChoice choice = chosen.get(i);
			Extra extra = (choice != null && choice.id() != null) ? productExtras.stream()
				.filter((e) -> choice.id().equals(e.id()))
				.findFirst()
				.orElse(null) : null;
			if (extra == null) {
				d.reasons.add("extras[" + i + "].id: not an extra of this product");
				continue;
			}
			if (option != null && !OptionDefaults.perkIds(product, option).contains(extra.id())) {
				d.reasons.add("extras[" + i + "].id: not a perk of this option");
				continue;
			}
			if (!seen.add(extra.id())) {
				d.reasons.add("extras[" + i + "].id: chosen twice");
			}
			Integer quantity = choice.quantity();
			if ("perGroup".equals(extra.pricing())) {
				if (quantity != null && (quantity < 1 || quantity > 20)) {
					d.reasons.add("extras[" + i + "].quantity: 1 to 20");
				}
			}
			else if (quantity != null && quantity != 1) {
				d.reasons.add("extras[" + i + "].quantity: 1 for a per person or included extra");
			}
		}
		boolean pickup = product.pickup() != null && Boolean.TRUE.equals(product.pickup().available());
		boolean zoned = option != null && PickupZones.offered(option.pickup());
		if (!pickup && !zoned) {
			d.pickupAddress = null;
		}
		if (zoned) {
			pickupZone(in.pickup(), option, existing, d);
		}
		// V70: "decide later" stays until a pickup address or zone is set.
		boolean later = (in.pickupLater() != null) ? in.pickupLater()
				: existing != null && existing.pickupLater();
		d.pickupLater = later && (pickup || zoned) && d.pickupAddress == null && d.pickupZone == null;
		if (option != null) {
			guideAndDropoff(in.guide(), in.guideLanguages(), in.guideId(), option, existing, d);
			dropoffZone(in.dropoff(), option, existing, d);
		}
		if (!d.reasons.isEmpty() || option == null) {
			return d;
		}

		// The price: a snapshot, calculated again only when the trip changes (owner rule).
		boolean tripChanged = existing == null || dateChanged || !existing.optionId().equals(option.id())
				|| !counts.equals(existing.counts())
				|| (d.vehicle != null && !d.vehicle.vehicleClassId().equals(existing.vehicleClassId()));
		boolean extrasChanged = existing == null || !sameExtras(existing.extras(), chosen);
		// Batch 19: the safety items (kind once, active on the option, 1..its limit).
		List<BookingInput.SafetyChoice> safetyChosen = (in.safety() != null) ? in.safety() : List.of();
		Set<String> safetySeen = new HashSet<>();
		for (int i = 0; i < safetyChosen.size(); i++) {
			BookingInput.SafetyChoice c = safetyChosen.get(i);
			ProductRequest.SafetyItem item = (c == null || c.kind() == null) ? null : option.activeSafety()
				.stream()
				.filter((s) -> s.kind().equals(c.kind()))
				.findFirst()
				.orElse(null);
			if (item == null) {
				d.reasons.add("safety[" + i + "].kind: not offered on this option");
				continue;
			}
			if (!safetySeen.add(c.kind())) {
				d.reasons.add("safety[" + i + "].kind: chosen twice");
				continue;
			}
			int max = (item.maxQuantity() != null) ? item.maxQuantity()
					: ma.atlaswings.backoffice.product.SafetyKinds.MAX_QUANTITY;
			if (c.quantity() == null || c.quantity() < 1 || c.quantity() > max) {
				d.reasons.add("safety[" + i + "].quantity: 1 to " + max);
			}
		}
		boolean safetyChanged = existing == null || tripChanged || !sameSafety(existing.safety(), safetyChosen);
		d.safety = safetyChanged ? BookingPricing.safety(option, safetyChosen) : existing.safety();
		d.people = !tripChanged ? existing.people()
				: (d.vehicle != null && OptionDefaults.bySeat(product, option))
						? BookingPricing.bySeat(d.vehicle, d.vehicleName, peopleCount, day::price)
				: (d.vehicle != null) ? BookingPricing.vehicle(d.vehicle, d.vehicleName, peopleCount, day::price)
						: BookingPricing.people(option, counts, day::price);
		d.extras = (tripChanged || extrasChanged) ? BookingPricing.extras(productExtras, chosen, d.people)
				: existing.extras();
		// Batch 11: a product set to "default" takes the form settings' rule (stored as the rule that applied).
		d.paymentRule = (existing == null || tripChanged || extrasChanged)
				? ma.atlaswings.backoffice.product.PaymentRules.effective(product.payment(),
						this.formSettings.current().payment().defaultRule())
				: existing.paymentRule();
		d.total = BookingPricing.total(d.people, d.extras);
		for (BookingPricing.SafetyLine line : d.safety) {
			d.total = d.total.add(line.amount());
		}
		if (d.pickupZone != null) {
			d.total = d.total.add(d.pickupZone.price());
		}
		if (d.dropoffZone != null) {
			d.total = d.total.add(d.dropoffZone.price());
		}
		if (d.guide != null && d.guide.price() != null) {
			d.total = d.total.add(d.guide.price());
		}
		// Batch 17: an edited booking keeps its promo (percent again on the new total; fixed: the same €).
		if (existing != null && existing.promo() != null) {
			d.promo = existing.promo().on(d.total);
			d.total = d.total.subtract(d.promo.discount());
		}
		d.depositDue = BookingPricing.depositDue(d.paymentRule, d.total);
		customPrice(in.customPrice(), existing, d);
		d.peopleCount = peopleCount;
		d.seats = BookingPricing.seats(d.people, this.formSettings.current().tickets().infantsCountTowardMax());
		// People per booking and seats: the option's (V33, V34).
		ProductRequest.Capacity capacity = OptionDefaults.capacity(product, option);
		if (d.seats < capacity.minPeople()) {
			d.reasons.add("people: at least " + capacity.minPeople() + " people");
		}
		if (d.seats > capacity.maxPeople()) {
			d.reasons.add("people: at most " + capacity.maxPeople() + " people");
		}

		// Seats (PRD-36): the other bookings of the option that day + this one ≤ its seats limit of the day.
		Long taken = this.jdbc.queryForObject("""
				SELECT coalesce(sum(seats), 0) FROM bookings WHERE product_id = ? AND option_id = ? AND trip_date = ?
				AND status <> 'CANCELLED' AND id <> ?""", Long.class, d.productId, option.id(), Date.valueOf(date),
				(existing != null) ? existing.id() : new UUID(0, 0));
		// Batch 16: the ACTIVE spot holds take their seats too (not the customer's own hold, see HoldScope).
		Long held = this.jdbc.queryForObject(ma.atlaswings.backoffice.product.HoldScope.SEATS_ONE_DAY, Long.class,
				d.productId, option.id(), Date.valueOf(date), java.sql.Timestamp.from(this.clock.instant()),
				ma.atlaswings.backoffice.product.HoldScope.mine());
		d.taken = ((taken != null) ? taken.intValue() : 0) + ((held != null) ? held.intValue() : 0);
		boolean seatsMatter = existing == null || dateChanged || !existing.optionId().equals(option.id())
				|| d.seats > existing.seats();
		// Unlimited (null limit, Update 3): no daily seat check.
		if (seatsMatter && day.seatsLimit() != null && d.taken + d.seats > day.seatsLimit()) {
			int left = Math.max(0, day.seatsLimit() - d.taken);
			d.seatProblem = left + " seats left on " + date;
		}
		return d;
	}

	/**
	 * The pickup zone of an option with zones (pickup zones contract). A point sent: checked again
	 * here (places: the place must exist; radius: haversine from the center, first ring that
	 * reaches it). None sent on an edit of the same option: the stored zone and its address stay (a snapshot).
	 */
	private void pickupZone(BookingInput.PickupPoint point, Option option, Stored existing, Draft d) {
		OptionPickup zones = PickupZones.of(option.pickup());
		if (point == null) {
			if (existing != null && option.id().equals(existing.optionId())) {
				d.pickupZone = existing.pickupZone();
				// The address of a zone pickup comes with its point: kept with the zone when none is sent.
				if (d.pickupAddress == null && existing.pickupZone() != null) {
					d.pickupAddress = existing.pickupAddress();
				}
			}
			return;
		}
		if (d.pickupAddress == null) {
			d.pickupAddress = text(point.address(), "pickup.address", 200, d.reasons);
		}
		boolean pointSent = point.lat() != null || point.lng() != null;
		if (pointSent && !PickupZones.validPoint(point.lat(), point.lng())) {
			d.reasons.add("pickup: lat -90 to 90 and lng -180 to 180");
			return;
		}
		if (PickupZones.PLACES.equals(zones.mode())) {
			if (point.placeId() == null) {
				d.reasons.add("pickup.placeId: required");
				return;
			}
			if (zones.places().stream().noneMatch((place) -> point.placeId().equals(place.id()))) {
				d.reasons.add("pickup.placeId: not a pickup place of this option");
				return;
			}
		}
		else if (!pointSent) {
			d.reasons.add("pickup: lat and lng required");
			return;
		}
		PickupZones.Zone zone = PickupZones.match(zones, point.placeId(), point.lat(), point.lng());
		if (zone == null) {
			d.reasons.add(PICKUP_OUT_OF_ZONE);
			return;
		}
		d.pickupZone = zone;
	}

	/**
	 * Batch 13: the drop-off zone of an option with drop-off mode radius (the pickup radius rules): a point is
	 * required; the smallest ring that reaches it gives the price. On an edit of the same option, left out = the
	 * stored zone stays (a snapshot).
	 */
	private void dropoffZone(BookingInput.PickupPoint point, Option option, Stored existing, Draft d) {
		ProductRequest.OptionDropoff dropoff = OptionDefaults.dropoff(option.dropoff());
		if (!PickupZones.RADIUS.equals(dropoff.mode())) {
			return;
		}
		boolean sameOption = existing != null && option.id().equals(existing.optionId());
		if (point == null && sameOption && existing.dropoffZone() != null) {
			d.dropoffZone = existing.dropoffZone();
			return;
		}
		if (point == null || point.lat() == null || point.lng() == null) {
			d.reasons.add("dropoff: lat and lng required");
			return;
		}
		if (!PickupZones.validPoint(point.lat(), point.lng())) {
			d.reasons.add("dropoff: lat -90 to 90 and lng -180 to 180");
			return;
		}
		String address = text(point.address(), "dropoff.address", 200, d.reasons);
		PickupZones.Zone zone = PickupZones.dropoff(dropoff, point.lat(), point.lng(), address);
		if (zone == null) {
			d.reasons.add(DROPOFF_OUT_OF_ZONE);
			return;
		}
		d.dropoffZone = zone;
		// The booking's drop-off copy: the mode and the address given (not the center and rings).
		d.dropoff = new ProductRequest.OptionDropoff(PickupZones.RADIUS, null, address);
	}

	/**
	 * The guide and drop-off copies (V35). Guide (owner, 2026-12-30, design/multiple-guides): the client picks one of
	 * the option's active guides (guideId; guide true or languages = the default guide), its price per booking
	 * (included: free). None picked: the first included guide when there is one, else none. On an edit of the same
	 * option, left out = the stored copies stay (snapshots, not checked again).
	 */
	private void guideAndDropoff(Boolean want, List<String> languages, java.util.UUID guideId, Option option,
			Stored existing, Draft d) {
		boolean sameOption = existing != null && option.id().equals(existing.optionId());
		List<ProductRequest.Guide> guides = OptionDefaults.guides(option);
		boolean picking = guideId != null || languages != null || Boolean.TRUE.equals(want);
		if (picking) {
			ProductRequest.Guide chosen = (guideId != null)
					? guides.stream().filter((g) -> g.isActive() && g.id().equals(guideId)).findFirst().orElse(null)
					: OptionDefaults.defaultActiveGuide(guides);
			if (chosen == null) {
				d.reasons.add((guideId != null) ? "guideId: not one of this option's active guides"
						: "guide: this option has no guide");
			}
			else if (languages != null && guideLanguagesProblem(chosen, languages) != null) {
				d.reasons.add("guideLanguages: " + guideLanguagesProblem(chosen, languages));
			}
			else {
				d.guide = copy(chosen, (languages != null) ? List.of(languages.get(0).strip()) : null);
			}
		}
		else if (want == null && sameOption) {
			d.guide = existing.guide();
		}
		else {
			ProductRequest.Guide included = OptionDefaults.includedGuide(guides);
			if (included != null) {
				d.guide = copy(included, null);
			}
		}
		// Privacy: copied when booked (or when the option changes), like the drop-off.
		d.optionPrivacy = sameOption ? existing.optionPrivacy() : option.privacy();
		if (sameOption) {
			d.dropoff = existing.dropoff();
		}
		else {
			ProductRequest.OptionDropoff dropoff = OptionDefaults.dropoff(option.dropoff());
			d.dropoff = "none".equals(dropoff.mode()) ? null
					: PickupZones.RADIUS.equals(dropoff.mode())
							? new ProductRequest.OptionDropoff(PickupZones.RADIUS, null, null) : dropoff;
		}
	}

	/** "Local guide (en, fr), 30.00 EUR" or "... included". */
	/** Guide language codes → names (ProductRules guide languages). */
	private static final Map<String, String> LANGUAGE_NAMES = Map.of("en", "English", "fr", "French", "es", "Spanish",
			"it", "Italian", "ar", "Arabic");

	/**
	 * Null when ONE language offered by the guide (owner, 2026-12-30: one language); else the reason.
	 */
	public static String guideLanguagesProblem(ProductRequest.Guide guide, List<String> languages) {
		List<String> offered = (guide.languages() != null) ? guide.languages() : List.of();
		if (languages.stream().anyMatch((l) -> l == null || !offered.contains(l.strip()))) {
			return "each one of " + String.join(", ", offered);
		}
		if (languages.stream().map(String::strip).distinct().count() != 1) {
			return "choose 1 language";
		}
		return null;
	}

	/**
	 * The booking's copy of a guide. Languages: the one chosen; none chosen = the guide's only language, or (several)
	 * all of them, as before.
	 */
	private static GuideCopy copy(ProductRequest.Guide guide, List<String> chosen) {
		List<String> languages = (chosen != null) ? chosen
				: (guide.languages() != null) ? guide.languages() : List.of();
		boolean included = guide.isIncluded();
		return new GuideCopy(guide.type(), languages, languages.contains("other") ? guide.otherLanguage() : null,
				included, included ? null : ((guide.price() != null) ? guide.price() : BigDecimal.ZERO)
					.setScale(2, RoundingMode.HALF_UP), guide.id(), guide.name(), guide.extra());
	}

	/** "English, French" ("other" = the option's other language). */
	static String languageNames(GuideCopy guide) {
		List<String> names = new ArrayList<>();
		for (String code : (guide.languages() != null) ? guide.languages() : List.<String>of()) {
			names.add("other".equals(code) ? ((guide.otherLanguage() != null) ? guide.otherLanguage() : "Other")
					: LANGUAGE_NAMES.getOrDefault(code, code));
		}
		return String.join(", ", names);
	}

	/** The guide's name, else the type's label ("Local guide"). */
	static String guideLabel(GuideCopy guide) {
		if (guide.name() != null && !guide.name().isBlank()) {
			return guide.name();
		}
		return (guide.type() != null) ? GUIDE_LABELS.getOrDefault(guide.type(), guide.type()) : "Guide";
	}

	/** "Local guide: English" (emails), then " · " and the extra when it has one. */
	public static String guideLine(GuideCopy guide) {
		String languages = languageNames(guide);
		return guideLabel(guide) + (languages.isEmpty() ? "" : ": " + languages) + extraText(guide);
	}

	static String guideText(GuideCopy guide) {
		String languages = languageNames(guide);
		return guideLabel(guide) + (languages.isEmpty() ? "" : " (" + languages + ")")
				+ (guide.included() ? ", included" : ", " + guide.price().toPlainString() + " " + CURRENCY)
				+ extraText(guide);
	}

	private static String extraText(GuideCopy guide) {
		return (guide.extra() != null && !guide.extra().isBlank()) ? " · " + guide.extra() : "";
	}

	/** "Same as pickup", the place name, or the address. */
	static String dropoffText(ProductRequest.OptionDropoff dropoff) {
		if ("samePickup".equals(dropoff.mode())) {
			return "Same as pickup";
		}
		if (PickupZones.RADIUS.equals(dropoff.mode()) && dropoff.address() == null) {
			return "In the drop-off zone";
		}
		return (dropoff.place() != null) ? dropoff.place().name() : dropoff.address();
	}

	private String json(Object value) {
		return (value != null) ? write(value) : null;
	}

	/**
	 * byVehicle (batch 6): the vehicle. Given (or the booking's vehicle when the option stays the same):
	 * one of the option's rows; too small = warning vehicle_too_small (staff may override). Left out: the
	 * cheapest that fits; none fits = "vehicleClassId: no vehicle fits N people".
	 */
	private void vehicle(BookingInput in, Stored existing, ProductRequest product, Option option, int peopleCount,
			Draft d) {
		if (option == null || !OptionDefaults.byVehicle(product, option) || peopleCount < 1) {
			return;
		}
		List<ProductRequest.VehicleRow> rows = OptionDefaults.people(product, option).vehicles();
		String seatRule = OptionDefaults.bySeat(product, option) ? OptionDefaults.people(product, option).seatRule()
				: null;
		UUID wanted = in.vehicleClassId();
		if (wanted == null && existing != null && existing.optionId().equals(option.id())
				&& existing.vehicleClassId() != null
				&& rows.stream().anyMatch((row) -> existing.vehicleClassId().equals(row.vehicleClassId()))) {
			wanted = existing.vehicleClassId();
		}
		ProductRequest.VehicleRow chosen;
		if (wanted != null) {
			UUID id = wanted;
			chosen = rows.stream().filter((row) -> id.equals(row.vehicleClassId())).findFirst().orElse(null);
			if (chosen == null) {
				d.reasons.add("vehicleClassId: not a vehicle of this option");
				return;
			}
			// Owner, 2026-12-31: under the min passengers, a NEW choice is refused; the booking's own car is kept
			// (warning vehicle_under_minimum, staff lowered the people).
			if (chosen.underMinimum(peopleCount)) {
				boolean kept = existing != null && id.equals(existing.vehicleClassId());
				if (!kept) {
					d.reasons.add("vehicleClassId: this vehicle needs at least " + chosen.minCapacity() + " people");
					return;
				}
				d.warnings.add("vehicle_under_minimum");
			}
			if (seatRule != null) {
				// bySeat (batch 13): the ranges can't price more seats than the card has.
				Integer last = chosen.lastSeat();
				if (last == null || last < peopleCount) {
					d.reasons.add("vehicleClassId: this vehicle has " + ((last != null) ? last : 0) + " seats");
					return;
				}
			}
			else if (chosen.priceFor(peopleCount) == null) {
				// Batch 18: no range for this group size: the vehicle has no price for it.
				d.reasons.add("vehicleClassId: this vehicle has no price for " + peopleCount + " people");
				return;
			}
		}
		else if (seatRule != null) {
			// bySeat: the card with the lowest total for these seats.
			chosen = rows.stream()
				.filter((row) -> BookingPricing.seatTotal(row, peopleCount) != null && !row.underMinimum(peopleCount))
				.min(java.util.Comparator.comparing((ProductRequest.VehicleRow row) -> BookingPricing.seatTotal(row, peopleCount)))
				.orElse(null);
			if (chosen == null) {
				d.reasons.add("vehicleClassId: no vehicle fits " + peopleCount + " people");
				return;
			}
		}
		else {
			// Batch 18: the cheapest vehicle with a range for this group size.
			chosen = rows.stream()
				.filter((row) -> row.priceFor(peopleCount) != null && !row.underMinimum(peopleCount))
				.min(java.util.Comparator.comparing((ProductRequest.VehicleRow row) -> row.priceFor(peopleCount)))
				.orElse(null);
			if (chosen == null) {
				d.reasons.add("vehicleClassId: no vehicle fits " + peopleCount + " people");
				return;
			}
		}
		d.vehicle = chosen;
		d.vehicleName = this.jdbc.queryForList("SELECT name FROM vehicle_classes WHERE id = ?", String.class,
				chosen.vehicleClassId())
			.stream()
			.findFirst()
			.orElse("Vehicle");
	}

	/** The vehicle class to store: the byVehicle choice, else null (kept on edit; set by an assignment). */
	private static UUID vehicleId(Draft d) {
		return (d.vehicle != null) ? d.vehicle.vehicleClassId() : null;
	}

	private String zoneJson(PickupZones.Zone zone) {
		return (zone != null) ? write(zone) : null;
	}

	/** "Marrakech Medina", or "within 8.0 km"; with the price when not free. */
	static String zoneText(PickupZones.Zone zone) {
		String where = PickupZones.PLACES.equals(zone.mode()) ? zone.zone()
				: "within " + zone.ringKm().toPlainString() + " km";
		return (zone.price() != null && zone.price().signum() > 0)
				? where + " (" + zone.price().toPlainString() + " " + CURRENCY + ")" : where + " (free)";
	}

	private void customer(BookingInput.Customer customer, Draft d) {
		String name = (customer != null) ? blankToNull(customer.fullName()) : null;
		if (name == null || name.strip().length() < 2 || name.strip().length() > 100) {
			d.reasons.add("customer.fullName: 2 to 100 characters");
		}
		else {
			d.customerName = name.strip();
		}
		String phone = (customer != null) ? blankToNull(customer.phone()) : null;
		d.customerPhone = (phone != null) ? PhoneNumbers.toE164(phone).orElse(null) : null;
		if (d.customerPhone == null) {
			d.reasons.add("customer.phone: a valid number with its country code, like +212 650 123456");
		}
		String email = (customer != null) ? blankToNull(customer.email()) : null;
		if (email != null) {
			email = Emails.normalize(email);
			if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
				d.reasons.add("customer.email: a valid email address");
			}
			else {
				d.customerEmail = email;
			}
		}
	}

	/**
	 * Batch 20: the price agreed with the client. Sent: checked and used (total > 0, deposit 0..total, not below what
	 * was paid); {"total": null} = removed; left out = the stored one kept (its computed total follows the lines).
	 */
	private static void customPrice(BookingInput.CustomPrice sent, Stored existing, Draft d) {
		BigDecimal computed = d.total;
		CustomPriceCopy custom;
		if (sent == null) {
			custom = (existing != null) ? existing.customPrice() : null;
		}
		else if (sent.total() == null) {
			custom = null;
			d.customPriceChanged = existing != null && existing.customPrice() != null;
		}
		else {
			BigDecimal total = sent.total();
			if (total.signum() <= 0 || total.stripTrailingZeros().scale() > 2
					|| total.compareTo(new BigDecimal("1000000")) > 0) {
				d.reasons.add("customPrice.total: more than 0, 2 decimals at most");
				return;
			}
			total = total.setScale(2, RoundingMode.HALF_UP);
			BigDecimal deposit = sent.deposit();
			if (deposit != null && (deposit.signum() < 0 || deposit.compareTo(total) > 0
					|| deposit.stripTrailingZeros().scale() > 2)) {
				d.reasons.add("customPrice.deposit: 0 to " + total.toPlainString());
				return;
			}
			if (existing != null && total.compareTo(existing.amountPaid()) < 0) {
				d.reasons.add("customPrice.total: at least the " + existing.amountPaid().toPlainString()
						+ " EUR already paid");
				return;
			}
			custom = new CustomPriceCopy(total, (deposit != null) ? deposit.setScale(2, RoundingMode.HALF_UP) : null,
					computed, null, null, null);
			d.customPriceChanged = true;
		}
		if (custom != null) {
			d.customPrice = custom.withComputed(computed);
			d.total = custom.total();
			d.depositDue = (custom.deposit() != null) ? custom.deposit()
					: BookingPricing.depositDue(d.paymentRule, custom.total());
		}
	}

	/** Batch 20: who set the agreed price, and the history entry. */
	private void customPriceSaved(UUID actorId, UUID id, Draft d, Stored before) {
		if (!d.customPriceChanged) {
			return;
		}
		BigDecimal was = (before != null) ? before.total() : (d.customPrice != null) ? d.customPrice.computedTotal()
				: null;
		if (d.customPrice != null) {
			String name = this.jdbc.queryForList("SELECT display_name FROM users WHERE id = ?", String.class, actorId)
				.stream()
				.findFirst()
				.orElse(null);
			d.customPrice = d.customPrice.setBy(actorId, name, this.clock.instant());
			this.jdbc.update("UPDATE bookings SET custom_price = ?::jsonb WHERE id = ?", write(d.customPrice), id);
			Map<String, Object> next = new LinkedHashMap<>();
			next.put("total", d.customPrice.total().toPlainString());
			next.put("deposit", (d.customPrice.deposit() != null) ? d.customPrice.deposit().toPlainString() : null);
			next.put("computedTotal", d.customPrice.computedTotal().toPlainString());
			Map<String, Object> old = new LinkedHashMap<>();
			old.put("total", (was != null) ? was.toPlainString() : null);
			this.auditLog.record(AuditAction.BOOKING_PRICE_SET, actorId, TARGET, id, old, next);
		}
		else {
			this.auditLog.record(AuditAction.BOOKING_PRICE_CLEARED, actorId, TARGET, id,
					Map.of("total", (was != null) ? was.toPlainString() : ""),
					Map.of("total", d.total.toPlainString()));
		}
	}

	/** Batch 19: the same safety choice as stored (kind and quantity, in order). */
	private static boolean sameSafety(List<BookingPricing.SafetyLine> stored, List<BookingInput.SafetyChoice> chosen) {
		if (stored.size() != chosen.size()) {
			return false;
		}
		for (int i = 0; i < stored.size(); i++) {
			BookingInput.SafetyChoice c = chosen.get(i);
			if (c == null || !stored.get(i).kind().equals(c.kind()) || c.quantity() == null
					|| stored.get(i).quantity() != c.quantity()) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameExtras(List<ExtraLine> stored, List<BookingInput.ExtraChoice> chosen) {
		if (stored.size() != chosen.size()) {
			return false;
		}
		for (int i = 0; i < stored.size(); i++) {
			BookingInput.ExtraChoice choice = chosen.get(i);
			int quantity = (choice.quantity() != null) ? choice.quantity() : 1;
			if (!stored.get(i).id().equals(choice.id()) || stored.get(i).quantity() != quantity) {
				return false;
			}
		}
		return true;
	}

	// ---------------------------------------------------------------- helpers

	private Booking logChange(UUID actorId, AuditAction action, Stored before) {
		this.jdbc.update("UPDATE bookings SET updated_at = ?, updated_by = ? WHERE id = ?", now(), actorId,
				before.id());
		Stored after = load(before.id());
		Map<String, Object> old = new LinkedHashMap<>();
		Map<String, Object> next = new LinkedHashMap<>();
		diff(view(before), view(after), old, next);
		if (!old.isEmpty() || !next.isEmpty() || action != AuditAction.BOOKING_UPDATED) {
			this.auditLog.record(action, actorId, TARGET, before.id(), old, next);
		}
		return details(after);
	}

	private static void diff(Map<String, Object> before, Map<String, Object> after, Map<String, Object> old,
			Map<String, Object> next) {
		for (String key : after.keySet()) {
			if (!Objects.equals(before.get(key), after.get(key))) {
				old.put(key, before.get(key));
				next.put(key, after.get(key));
			}
		}
	}

	/** The fields of a booking for the action log (old → new). */
	private static Map<String, Object> view(Stored s) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("reference", s.reference());
		view.put("product", s.productName());
		view.put("option", s.optionName());
		view.put("tripDate", s.tripDate().toString());
		view.put("startTime", s.startTime());
		view.put("startsNextDay", s.startsNextDay());
		view.put("scheduleMode", s.scheduleMode());
		view.put("people", s.counts());
		view.put("extras", s.extras().stream().map((e) -> e.name() + " x" + e.quantity()).toList());
		view.put("total", s.total().toPlainString());
		view.put("status", s.status());
		view.put("paymentStatus", s.paymentStatus());
		view.put("amountPaid", s.amountPaid().toPlainString());
		view.put("assignedTo", s.assignedName());
		view.put("vehicleClass", s.vehicleClassName());
		view.put("customerName", s.customerName());
		view.put("customerPhone", s.customerPhone());
		view.put("customerEmail", s.customerEmail());
		view.put("pickupAddress", s.pickupAddress());
		view.put("pickupZone", (s.pickupZone() != null) ? zoneText(s.pickupZone()) : null);
		view.put("guide", (s.guide() != null) ? guideText(s.guide()) : null);
		view.put("dropoff", (s.dropoff() != null) ? dropoffText(s.dropoff()) : null);
		view.put("dropoffZone", (s.dropoffZone() != null) ? zoneText(s.dropoffZone()) : null);
		view.put("optionPrivacy", s.optionPrivacy());
		view.put("flight", s.flight());
		view.put("brand", s.brandName());
		view.put("channel", s.channelName());
		view.put("internalNote", s.internalNote());
		view.put("cancelReason", s.cancelReason());
		view.put("cancelNote", s.cancelNote());
		return view;
	}

	private void setStatus(UUID id, String status) {
		this.jdbc.update("UPDATE bookings SET status = ? WHERE id = ?", status, id);
	}

	/** @throws ApiException 409 booking_locked */
	private void writable(Stored s) {
		if (locked(s, today())) {
			throw new ApiException(HttpStatus.CONFLICT, "booking_locked",
					"This booking is locked (the day after the trip). It can't be changed.");
		}
	}

	/** Locked: by the job, or due (trip date passed, not NEW) and the job did not run yet. */
	static boolean locked(Stored s, LocalDate today) {
		return s.lockedAt() != null || (!"NEW".equals(s.status()) && s.tripDate().isBefore(today));
	}

	static boolean toCheck(Stored s, LocalDate today) {
		return "NEW".equals(s.status()) && s.tripDate().isBefore(today);
	}

	private static ApiException invalidStatus(String message) {
		return new ApiException(HttpStatus.CONFLICT, "invalid_status", message);
	}

	/** @throws ApiException 404 booking_not_found */
	Stored load(UUID id) {
		List<Stored> found = this.jdbc.query(SELECT + " WHERE b.id = ?", this::stored, id);
		if (found.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "booking_not_found", "Booking not found");
		}
		return found.get(0);
	}

	private Stored loadForUpdate(UUID id) {
		this.jdbc.queryForList("SELECT id FROM bookings WHERE id = ? FOR UPDATE", UUID.class, id);
		return load(id);
	}

	private List<TripRef> tripsThatDay(UUID userId, LocalDate day, UUID except) {
		return this.jdbc.query("""
				SELECT b.id, b.reference, b.start_time, p.name FROM bookings b JOIN products p ON p.id = b.product_id
				WHERE b.assigned_to = ? AND b.trip_date = ? AND b.status IN ('ASSIGNED', 'DONE') AND b.id <> ?
				ORDER BY """ + DAY_GROUP + ", " + DAY_TIME + " NULLS FIRST, b.id",
				(rs, n) -> new TripRef(rs.getObject("id", UUID.class), rs.getString("reference"),
						rs.getString("start_time"), rs.getString("name")),
				userId, Date.valueOf(day), (except != null) ? except : new UUID(0, 0));
	}

	private String newReference() {
		for (int attempt = 0; attempt < 20; attempt++) {
			StringBuilder reference = new StringBuilder("AW-");
			for (int i = 0; i < 5; i++) {
				reference.append(REFERENCE_LETTERS.charAt(this.random.nextInt(REFERENCE_LETTERS.length())));
			}
			if (count("SELECT count(*) FROM bookings WHERE reference = ?", reference.toString()) == 0) {
				return reference.toString();
			}
		}
		throw new IllegalStateException("No free booking reference");
	}

	private Row row(Stored s, LocalDate today, LatestPayment pay) {
		return new Row(s.id(), s.reference(), s.createdAt(), productRef(s), s.optionName(), s.tripDate(),
				s.startTime(), s.customerName(), s.customerPhone(), s.peopleCount(), peopleCounts(s), fleetRef(s),
				s.status(), s.paymentStatus(), s.total(), CURRENCY, s.seenAt() != null, locked(s, today),
				toCheck(s, today), (pay != null) ? pay.method() : null, (s.promo() != null) ? s.promo().code() : null,
				(pay != null) ? pay.cardBrand() : null, (pay != null) ? pay.last4() : null,
				(pay != null) ? pay.recordedBy() : null, s.pickupLater(), s.startsNextDay(), s.scheduleMode(),
				s.scheduleWindows(), s.guide(), s.transfer());
	}

	/** Batch 17: the latest payment of a booking for the list (method, card, who entered it). */
	private record LatestPayment(String method, String cardBrand, String last4, Ref recordedBy) {
	}

	/**
	 * Batch 16b: the method of each booking's latest payment (not refunds); an older online payment without one is a
	 * card. Bookings without payment rows are left out (the caller: CASH when money was set by hand).
	 */
	private Map<UUID, LatestPayment> latestPayments(List<UUID> ids) {
		Map<UUID, LatestPayment> latest = new HashMap<>();
		if (ids.isEmpty()) {
			return latest;
		}
		this.jdbc.query("""
				SELECT DISTINCT ON (p.booking_id) p.booking_id,
				       coalesce(p.method, CASE WHEN p.provider = 'manual' THEN 'CASH' ELSE 'CARD' END) AS m,
				       p.card_brand, p.last4, p.created_by, u.display_name AS created_by_name
				FROM booking_payments p LEFT JOIN users u ON u.id = p.created_by
				WHERE p.kind = 'payment' AND p.booking_id = ANY (?)
				ORDER BY p.booking_id, p.created_at DESC, p.id DESC""", (rs) -> {
			latest.put(rs.getObject("booking_id", UUID.class), new LatestPayment(rs.getString("m"),
					rs.getString("card_brand"), rs.getString("last4"),
					ref(rs.getObject("created_by", UUID.class), rs.getString("created_by_name"))));
		}, (Object) ids.toArray(new UUID[0]));
		return latest;
	}

	private Booking details(Stored s) {
		LocalDate today = today();
		Long taken = this.jdbc.queryForObject("""
				SELECT coalesce(sum(seats), 0) FROM bookings WHERE product_id = ? AND option_id = ? AND trip_date = ?
				AND status <> 'CANCELLED'""", Long.class, s.productId(), s.optionId(), Date.valueOf(s.tripDate()));
		ProductDay day = this.calendar.productDay(s.productId(), s.optionId(), s.tripDate(), s.brandId());
		List<String> path = this.jdbc.queryForList("""
				WITH RECURSIVE path AS (SELECT id, parent_id, name, 0 AS depth FROM categories WHERE id = ?
				  UNION ALL SELECT c.id, c.parent_id, c.name, path.depth + 1 FROM categories c
				  JOIN path ON c.id = path.parent_id WHERE path.depth < 20)
				SELECT name FROM path ORDER BY depth DESC""", String.class, s.productCategoryId());
		ProductRef ref = productRef(s);
		tools.jackson.databind.node.ObjectNode transfer = transfer(s.id());
		List<BookingResponse.PaymentRecord> payments = payments(s.id());
		return new Booking(s.id(), s.reference(), s.createdAt(),
				new ProductDetails(s.productId(), s.productName(), ref.mainImageUrl(), path, s.productPickup()),
				s.optionId(), s.optionName(), s.tripDate(), s.startTime(), s.peopleCount(), peopleCounts(s),
				s.seats(), new SeatsThatDay((taken != null) ? taken.intValue() : 0, day.seatsLimit()),
				s.pickupAddress(), s.flight(), ref(s.vehicleClassId(), s.vehicleClassName()),
				s.customerName(), s.customerPhone(),
				new Customer(s.customerName(), s.customerPhone(), s.customerEmail()), price(s), s.total(), CURRENCY,
				s.status(),
				s.paymentStatus(), s.paidBySystem(), s.source(), ref(s.createdBy(), s.createdByName()),
				ref(s.brandId(), s.brandName()), ref(s.channelId(), s.channelName()), fleetRef(s), s.assignedAt(),
				s.internalNote(),
				(s.cancelReason() != null) ? new CancelInfo(s.cancelReason(), s.cancelNote(), s.cancelledAt(),
						ref(s.cancelledBy(), s.cancelledByName())) : null,
				s.seenAt() != null, locked(s, today), s.lockedAt(), toCheck(s, today), s.updatedAt(),
				ref(s.updatedBy(), s.updatedByName()), cardText(s) + transferCard(transfer) + paidOnlineCard(payments),
				(day.brandStopped() && !"CANCELLED".equals(s.status())) ? List.of("brand_stopped") : List.of(),
				s.formDetails(), history(s.id()), s.pickupZone(), s.guide(), s.dropoff(), s.optionPrivacy(), transfer,
				payments, this.onlinePayments.openLink(s.id()), s.dropoffZone(), s.pickupLater(),
				this.billing.documents(s.id()), s.startsNextDay(), s.scheduleMode(), s.scheduleWindows());
	}

	/** Batch 11: the online payments and refunds of a booking, newest first. */
	private List<BookingResponse.PaymentRecord> payments(UUID id) {
		return this.jdbc.query("""
				SELECT p.id, p.provider, p.kind, p.amount, p.currency, p.stripe_payment_intent, p.created_at, p.method,
				       p.card_brand, p.last4, p.created_by, u.display_name AS created_by_name
				FROM booking_payments p LEFT JOIN users u ON u.id = p.created_by
				WHERE p.booking_id = ? ORDER BY p.created_at DESC, p.id""",
				(rs, n) -> new BookingResponse.PaymentRecord(rs.getObject("id", UUID.class), rs.getString("provider"),
						rs.getString("kind"), rs.getBigDecimal("amount"), rs.getString("currency"),
						rs.getTimestamp("created_at").toInstant(),
						this.gateway.dashboardUrl(rs.getString("stripe_payment_intent")), rs.getString("method"),
						rs.getString("card_brand"), rs.getString("last4"),
						ref(rs.getObject("created_by", UUID.class), rs.getString("created_by_name"))),
				id);
	}

	/** "Paid online: 45.00 EUR" (payments less refunds), when the booking was paid online. */
	private static String paidOnlineCard(List<BookingResponse.PaymentRecord> payments) {
		if (payments.isEmpty()) {
			return "";
		}
		BigDecimal net = BigDecimal.ZERO;
		boolean online = false;
		for (BookingResponse.PaymentRecord p : payments) {
			if ("manual".equals(p.provider())) {
				continue; // batch 16b: money entered by hand is not "paid online"
			}
			online = true;
			net = "refund".equals(p.kind()) ? net.subtract(p.amount()) : net.add(p.amount());
		}
		if (!online) {
			return "";
		}
		return "\nPaid online: " + net.setScale(2, RoundingMode.HALF_UP).toPlainString() + " " + CURRENCY;
	}

	/**
	 * The transfer details of a transfer form booking (V51), with the other leg's reference; null otherwise.
	 */
	private tools.jackson.databind.node.ObjectNode transfer(UUID id) {
		List<String> found = this.jdbc.queryForList("SELECT transfer::text FROM bookings WHERE id = ? AND transfer IS NOT NULL",
				String.class, id);
		if (found.isEmpty()) {
			return null;
		}
		tools.jackson.databind.node.ObjectNode transfer = (tools.jackson.databind.node.ObjectNode) node(found.get(0));
		// Owner, 2026-12-30: passengers only; old bookings with children show the total.
		if (!transfer.has("passengers")) {
			transfer.put("passengers", transfer.path("adults").asInt(0) + transfer.path("children").asInt(0));
		}
		String linked = transfer.path("linkedBookingId").asString(null);
		if (linked != null && !linked.isBlank()) {
			List<String> reference = this.jdbc.queryForList("SELECT reference FROM bookings WHERE id = ?::uuid",
					String.class, linked);
			transfer.put("linkedReference", reference.isEmpty() ? null : reference.get(0));
		}
		return transfer;
	}

	/** The transfer lines of the card: the route, the km, the bags, the other leg and the note. */
	private static String transferCard(tools.jackson.databind.node.ObjectNode transfer) {
		if (transfer == null) {
			return "";
		}
		StringBuilder card = new StringBuilder();
		card.append('\n').append("Route: ").append(transfer.path("from").path("label").asString(""))
			.append(" → ").append(transfer.path("to").path("label").asString(""))
			.append(" (").append(transfer.path("km").asDouble()).append(" km)");
		// Bags are optional (owner, 2026-12-26): no line when not told (or 0).
		int bags = transfer.path("bags").asInt(0);
		int golfBags = transfer.path("golfBags").asInt(0);
		if (bags > 0 && golfBags > 0) {
			card.append('\n').append("Bags: ").append(bags).append(", golf bags: ").append(golfBags);
		}
		else if (bags > 0) {
			card.append('\n').append("Bags: ").append(bags);
		}
		else if (golfBags > 0) {
			card.append('\n').append("Golf bags: ").append(golfBags);
		}
		if (transfer.hasNonNull("linkedReference")) {
			card.append('\n').append("return".equals(transfer.path("leg").asString()) ? "Outbound: " : "Return: ")
				.append(transfer.path("linkedReference").asString());
		}
		if (transfer.hasNonNull("note")) {
			card.append('\n').append("Note for the driver: ").append(transfer.path("note").asString());
		}
		return card.toString();
	}

	private Trip trip(Stored s) {
		return new Trip(s.id(), s.reference(), s.tripDate(), s.startTime(), s.status(), s.productName(),
				s.optionName(), peopleCounts(s), s.peopleCount(), s.pickupAddress(), s.flight(), s.vehicleClassName(),
				s.internalNote(), new Customer(s.customerName(), s.customerPhone(), null),
				leftToPay(s), CURRENCY, s.startsNextDay(), s.scheduleMode(), s.scheduleWindows());
	}

	/** What is left to pay; null on a cancelled booking (batch 8 / audit LOG-03: not shown). */
	private static BigDecimal leftToPay(Stored s) {
		return "CANCELLED".equals(s.status()) ? null : s.total().subtract(s.amountPaid());
	}

	private static Price price(Stored s) {
		return new Price(s.people(), s.extras(), s.total(), s.depositDue(), s.amountPaid(),
				leftToPay(s), s.paymentRule(),
				(s.pickupZone() != null) ? s.pickupZone().price() : null,
				(s.guide() != null) ? s.guide().price() : null,
				(s.dropoffZone() != null) ? s.dropoffZone().price() : null, s.promo(),
				(s.promo() != null) ? s.promo().totalBeforePromo() : s.total(), s.safety(),
				(s.customPrice() != null && s.customPrice().computedTotal() != null) ? s.customPrice().computedTotal()
						: s.total(),
				(s.customPrice() != null) ? s.customPrice().total() : null,
				(s.customPrice() != null) ? s.customPrice().deposit() : null,
				(s.customPrice() != null && s.customPrice().setBy() != null)
						? new Ref(s.customPrice().setBy(), s.customPrice().setByName()) : null,
				(s.customPrice() != null) ? s.customPrice().setAt() : null);
	}

	private List<HistoryEntry> history(UUID id) {
		return this.jdbc.query("""
				SELECT a.created_at, a.action, a.actor_type, a.actor_id, u.display_name, a.old_value::text AS o,
				       a.new_value::text AS n
				FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id
				WHERE a.target_type = ? AND a.target_id = ? ORDER BY a.id DESC""", (rs, n) -> {
			UUID actor = rs.getObject("actor_id", UUID.class);
			return new HistoryEntry(rs.getTimestamp("created_at").toInstant(), rs.getString("action"),
					(actor != null) ? new Ref(actor, rs.getString("display_name")) : null,
					"SYSTEM".equals(rs.getString("actor_type")), node(rs.getString("o")), node(rs.getString("n")));
		}, TARGET, id.toString());
	}

	/** "Copy the booking details" and the WhatsApp card. */
	static String cardText(Stored s) {
		StringBuilder card = new StringBuilder();
		card.append(s.reference()).append(" · ").append(CARD_DATE.format(s.tripDate()));
		// Open hours (batch 6): no start time.
		if (s.timeText() != null) {
			card.append(" · ").append(s.timeText());
		}
		card.append('\n');
		card.append(s.productName()).append(" – ").append(s.optionName()).append('\n');
		card.append(s.transfer() ? "Passengers: " + s.peopleCount() : "People: "
				+ String.join(", ", s.people().stream().map((p) -> p.count() + " " + p.label()).toList()))
			.append('\n');
		if (!s.extras().isEmpty()) {
			card.append("Extras: ")
				.append(String.join(", ",
						s.extras().stream().map((e) -> (e.quantity() > 1) ? e.name() + " x" + e.quantity() : e.name())
							.toList()))
				.append('\n');
		}
		if (s.pickupAddress() != null) {
			card.append("Pickup: ").append(s.pickupAddress()).append('\n');
		}
		if (s.pickupZone() != null) {
			card.append("Pickup zone: ").append(zoneText(s.pickupZone())).append('\n');
		}
		if (s.pickupLater()) {
			card.append("Pickup: decide later").append('\n');
		}
		if (s.dropoff() != null) {
			card.append("Drop-off: ").append(dropoffText(s.dropoff())).append('\n');
		}
		if (s.dropoffZone() != null) {
			card.append("Drop-off zone: ").append(zoneText(s.dropoffZone())).append('\n');
		}
		if (s.guide() != null) {
			card.append("Guide: ").append(guideText(s.guide())).append('\n');
		}
		if (s.flight() != null) {
			card.append("Flight: ").append(s.flight()).append('\n');
		}
		for (BookingPricing.SafetyLine line : s.safety()) {
			card.append(line.name()).append(" × ").append(line.quantity()).append(": ")
				.append(line.amount().toPlainString()).append(' ').append(CURRENCY).append('\n');
		}
		if (s.promo() != null) {
			card.append(s.promo().label()).append(": −").append(s.promo().discount().toPlainString()).append(' ')
				.append(CURRENCY).append('\n');
		}
		if (s.customPrice() != null) {
			card.append("Price agreed: ").append(s.customPrice().total().toPlainString()).append(' ').append(CURRENCY);
			if (s.customPrice().computedTotal() != null) {
				card.append(" (computed ").append(s.customPrice().computedTotal().toPlainString()).append(' ')
					.append(CURRENCY).append(')');
			}
			card.append('\n');
		}
		card.append("Customer: ").append(s.customerName()).append(' ').append(s.customerPhone()).append('\n');
		if (!"CANCELLED".equals(s.status())) {
			card.append("Left to pay: ").append(s.total().subtract(s.amountPaid()).toPlainString()).append(' ')
				.append(CURRENCY);
		}
		else {
			card.append("Cancelled");
		}
		if (s.formDetails() != null && s.formDetails().hasNonNull("note")) {
			card.append('\n').append("Customer note: ").append(s.formDetails().path("note").asString());
		}
		if (s.internalNote() != null) {
			card.append('\n').append("Note: ").append(s.internalNote());
		}
		return card.toString();
	}

	/** A wa.me link with the text ready (null without a phone). */
	static String whatsappUrl(String phoneE164, String text) {
		if (phoneE164 == null || phoneE164.isBlank()) {
			return null;
		}
		return "https://wa.me/" + phoneE164.replaceAll("[^0-9]", "") + "?text="
				+ URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
	}

	private static ProductRef productRef(Stored s) {
		return new ProductRef(s.productId(), s.productName(),
				(s.mainImageId() != null) ? "/api/products/" + s.productId() + "/images/" + s.mainImageId() : null);
	}

	private static FleetRef fleetRef(Stored s) {
		return (s.assignedTo() != null) ? new FleetRef(s.assignedTo(), s.assignedName(), s.assignedFleetType()) : null;
	}

	private static List<PeopleCount> peopleCounts(Stored s) {
		if (s.transfer()) {
			// Transfers: one count of everybody, "Passenger" (owner, 2026-12-30).
			return List.of(new PeopleCount(ma.atlaswings.backoffice.product.ProductCatalog.TRAVELER, "Passenger", s.peopleCount()));
		}
		return s.people().stream().map((p) -> new PeopleCount(p.code(), p.label(), p.count())).toList();
	}

	private static Ref ref(UUID id, String name) {
		return (id != null) ? new Ref(id, name) : null;
	}

	private JsonNode node(String value) {
		return (value != null) ? this.json.readTree(value) : null;
	}

	private String write(Object value) {
		return this.json.writeValueAsString(value);
	}

	private long count(String sql, Object arg) {
		Long count = this.jdbc.queryForObject(sql, Long.class, arg);
		return (count != null) ? count : 0;
	}

	private LocalDate today() {
		return LocalDate.ofInstant(this.clock.instant(), this.zone);
	}

	private Timestamp now() {
		return Timestamp.from(this.clock.instant());
	}

	private static LocalDate date(String value, String name, List<String> reasons) {
		if (blankToNull(value) == null) {
			return null;
		}
		try {
			LocalDate date = LocalDate.parse(value.strip());
			if (date.getYear() < 2000 || date.getYear() > 2100) {
				reasons.add(name + ": years 2000 to 2100");
				return null;
			}
			return date;
		}
		catch (DateTimeParseException ex) {
			reasons.add(name + ": YYYY-MM-DD");
			return null;
		}
	}

	private static String text(String value, String name, int max, List<String> reasons) {
		String text = blankToNull(value);
		if (text == null) {
			return null;
		}
		text = text.strip();
		if (text.length() > max) {
			reasons.add(name + ": " + max + " characters at most");
			return null;
		}
		return text;
	}

	private static String blankToNull(String value) {
		return (value == null || value.isBlank()) ? null : value;
	}

	private static String upper(String value) {
		return (blankToNull(value) != null) ? value.strip().toUpperCase(Locale.ROOT) : null;
	}

	private Stored stored(ResultSet rs, int n) throws SQLException {
		return new Stored(rs.getObject("id", UUID.class), rs.getString("reference"),
				rs.getObject("product_id", UUID.class), rs.getString("product_name"),
				rs.getObject("product_category_id", UUID.class), rs.getBoolean("product_pickup"),
				rs.getObject("main_image_id", UUID.class), rs.getObject("option_id", UUID.class),
				rs.getString("option_name"), rs.getDate("trip_date").toLocalDate(), rs.getString("start_time"),
				rs.getString("status"), rs.getString("payment_status"),
				passengers(this.json.readValue(rs.getString("people"), PEOPLE), rs.getString("transfer") != null),
				rs.getInt("people_count"), rs.getInt("seats"),
				this.json.readValue(rs.getString("extras"), EXTRAS),
				this.json.readValue(rs.getString("payment_rule"), Payment.class), rs.getBigDecimal("total"),
				rs.getBigDecimal("deposit_due"), rs.getBigDecimal("amount_paid"), rs.getBoolean("paid_by_system"),
				rs.getString("pickup_address"), rs.getString("flight"), rs.getObject("vehicle_class_id", UUID.class),
				rs.getString("vc_name"), rs.getString("customer_name"), rs.getString("customer_phone"),
				rs.getString("customer_email"), rs.getString("source"), rs.getObject("brand_id", UUID.class),
				rs.getString("brand_name"), rs.getObject("channel_id", UUID.class), rs.getString("channel_name"),
				rs.getString("internal_note"), rs.getString("cancel_reason"), rs.getString("cancel_note"),
				instant(rs, "cancelled_at"), rs.getObject("cancelled_by", UUID.class),
				rs.getString("cancelled_by_name"), rs.getObject("assigned_to", UUID.class),
				rs.getString("assigned_name"), rs.getString("assigned_fleet_type"), rs.getString("assigned_phone"),
				instant(rs, "assigned_at"), instant(rs, "seen_at"), instant(rs, "locked_at"),
				instant(rs, "created_at"), rs.getObject("created_by", UUID.class), rs.getString("created_by_name"),
				instant(rs, "updated_at"), rs.getObject("updated_by", UUID.class), rs.getString("updated_by_name"),
				(rs.getString("form_details") != null) ? node(rs.getString("form_details")) : null,
				(rs.getString("pickup_zone") != null)
						? this.json.readValue(rs.getString("pickup_zone"), PickupZones.Zone.class) : null,
				(rs.getString("guide") != null) ? this.json.readValue(rs.getString("guide"), GuideCopy.class) : null,
				(rs.getString("dropoff") != null)
						? this.json.readValue(rs.getString("dropoff"), ProductRequest.OptionDropoff.class) : null,
				rs.getString("option_privacy"),
				(rs.getString("dropoff_zone") != null)
						? this.json.readValue(rs.getString("dropoff_zone"), PickupZones.Zone.class) : null,
				(rs.getString("promo") != null) ? this.json.readValue(rs.getString("promo"), PromoCopy.class) : null,
				(rs.getString("safety") != null) ? this.json.readValue(rs.getString("safety"), SAFETY) : List.of(),
				(rs.getString("custom_price") != null)
						? this.json.readValue(rs.getString("custom_price"), CustomPriceCopy.class) : null,
				rs.getBoolean("pickup_later"), rs.getBoolean("starts_next_day"), rs.getString("schedule_mode"),
				(rs.getString("schedule_windows") != null)
						? this.json.readValue(rs.getString("schedule_windows"), WINDOWS) : null,
				rs.getString("transfer") != null);
	}

	/**
	 * Transfers have passengers only (owner, 2026-12-30): every text says "2 passengers", never travelers, adults,
	 * children or ages, also for old transfer bookings (their one line counts everybody).
	 */
	static List<PeopleLine> passengers(List<PeopleLine> people, boolean transfer) {
		if (!transfer) {
			return people;
		}
		return people.stream()
			.map((p) -> new PeopleLine(p.code(),
					p.label().startsWith("Travelers") ? "Passengers" + p.label().substring("Travelers".length())
							: p.label(),
					p.count(), p.basePrice(), p.unitPrice(), p.amount()))
			.toList();
	}

	private static final tools.jackson.core.type.TypeReference<List<ProductRequest.TimeWindow>> WINDOWS =
			new tools.jackson.core.type.TypeReference<>() {
			};

	private static final tools.jackson.core.type.TypeReference<List<BookingPricing.SafetyLine>> SAFETY =
			new tools.jackson.core.type.TypeReference<>() {
			};

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		Timestamp value = rs.getTimestamp(column);
		return (value != null) ? value.toInstant() : null;
	}

	/** The list filters (all optional). */
	/** @param type "transfer" = transfer form bookings only (V51); null = all */
	public record Filters(String search, String status, Boolean toCheck, String paymentStatus, String from, String to,
			UUID productId, UUID categoryId, UUID brandId, UUID channelId, String assignedTo, Integer page,
			Integer size, String sort, String type, Boolean archived, String promoCode, Boolean pickupLater) {

		public Filters(String search, String status, Boolean toCheck, String paymentStatus, String from, String to,
				UUID productId, UUID categoryId, UUID brandId, UUID channelId, String assignedTo, Integer page,
				Integer size, String sort, String type, Boolean archived, String promoCode) {
			this(search, status, toCheck, paymentStatus, from, to, productId, categoryId, brandId, channelId, assignedTo,
					page, size, sort, type, archived, promoCode, null);
		}

		public Filters(String search, String status, Boolean toCheck, String paymentStatus, String from, String to,
				UUID productId, UUID categoryId, UUID brandId, UUID channelId, String assignedTo, Integer page,
				Integer size, String sort, String type, Boolean archived) {
			this(search, status, toCheck, paymentStatus, from, to, productId, categoryId, brandId, channelId, assignedTo,
					page, size, sort, type, archived, null);
		}

		/** Before the archive (the normal list). */
		public Filters(String search, String status, Boolean toCheck, String paymentStatus, String from, String to,
				UUID productId, UUID categoryId, UUID brandId, UUID channelId, String assignedTo, Integer page,
				Integer size, String sort, String type) {
			this(search, status, toCheck, paymentStatus, from, to, productId, categoryId, brandId, channelId, assignedTo,
					page, size, sort, type, null);
		}

		public Filters(String search, String status, Boolean toCheck, String paymentStatus, String from, String to,
				UUID productId, UUID categoryId, UUID brandId, UUID channelId, String assignedTo, Integer page,
				Integer size, String sort) {
			this(search, status, toCheck, paymentStatus, from, to, productId, categoryId, brandId, channelId,
					assignedTo, page, size, sort, null);
		}

	}

	/** A booking as stored, with the names it points to. */
	record Stored(UUID id, String reference, UUID productId, String productName, UUID productCategoryId,
			boolean productPickup, UUID mainImageId, UUID optionId, String optionName, LocalDate tripDate,
			String startTime, String status, String paymentStatus, List<PeopleLine> people, int peopleCount, int seats,
			List<ExtraLine> extras, Payment paymentRule, BigDecimal total, BigDecimal depositDue,
			BigDecimal amountPaid, boolean paidBySystem, String pickupAddress, String flight, UUID vehicleClassId,
			String vehicleClassName, String customerName, String customerPhone, String customerEmail, String source,
			UUID brandId, String brandName, UUID channelId, String channelName, String internalNote,
			String cancelReason, String cancelNote, Instant cancelledAt, UUID cancelledBy, String cancelledByName,
			UUID assignedTo, String assignedName, String assignedFleetType, String assignedPhone, Instant assignedAt,
			Instant seenAt, Instant lockedAt, Instant createdAt, UUID createdBy, String createdByName,
			Instant updatedAt, UUID updatedBy, String updatedByName, JsonNode formDetails,
			PickupZones.Zone pickupZone, GuideCopy guide, ProductRequest.OptionDropoff dropoff, String optionPrivacy,
			PickupZones.Zone dropoffZone, PromoCopy promo, List<BookingPricing.SafetyLine> safety,
			CustomPriceCopy customPrice, boolean pickupLater, boolean startsNextDay, String scheduleMode,
			List<ProductRequest.TimeWindow> scheduleWindows, boolean transfer) {

		/** The time as shown: "01:00 (next day)", "Time slot: 18:00–03:00 (next day)", or null (no time). */
		String timeText() {
			return BookingResponse.timeText(this.startTime, this.startsNextDay, this.scheduleMode, this.scheduleWindows);
		}

		/** People per type code, in order. */
		Map<String, Integer> counts() {
			Map<String, Integer> counts = new LinkedHashMap<>();
			this.people.forEach((p) -> counts.put(p.code(), p.count()));
			return counts;
		}

	}

	/** A booking being checked (create, edit, quote). */
	private static final class Draft {

		final List<String> reasons = new ArrayList<>();

		/** Allowed, but the user should know (owner: a brand stop and a manual booking). */
		final List<String> warnings = new ArrayList<>();

		/** Batch 17: the promo code (the total is after it). */
		PromoCopy promo;

		/** Batch 19: the safety items (part of the total). */
		List<BookingPricing.SafetyLine> safety = List.of();

		/** Batch 20: the agreed price (the total is it), and whether this save sets or removes it. */
		CustomPriceCopy customPrice;

		boolean customPriceChanged;

		/** V70: the client decides the pickup place later. */
		boolean pickupLater;

		/** The start time is on the day after the trip date (a repeating window past midnight). */
		boolean startsNextDay;

		/** The option's mode when booked; for open, its windows. */
		String scheduleMode;

		List<ProductRequest.TimeWindow> scheduleWindows;

		String seatProblem;

		ProductDay day;

		UUID productId;

		Option option;

		LocalDate tripDate;

		String startTime;

		String status;

		List<PeopleLine> people;

		List<ExtraLine> extras;

		Payment paymentRule;

		BigDecimal total;

		BigDecimal depositDue;

		int peopleCount;

		int seats;

		int taken;

		String pickupAddress;

		/** The pickup zone (options with zones only). */
		PickupZones.Zone pickupZone;

		/** The guide copy (included, or added by the customer). */
		GuideCopy guide;

		/** The drop-off copy (options with a drop-off only). */
		ProductRequest.OptionDropoff dropoff;

		/** Batch 13: the drop-off zone (drop-off mode radius). */
		PickupZones.Zone dropoffZone;

		/** The option's privacy when booked (private, shared, both; null = not set). */
		String optionPrivacy;

		/** byVehicle (batch 6): the chosen row and its class name. */
		ProductRequest.VehicleRow vehicle;

		String vehicleName;

		String flight;

		String internalNote;

		String customerName;

		String customerPhone;

		String customerEmail;

		UUID brandId;

		UUID channelId;

		void throwIfInvalid() {
			if (!this.reasons.isEmpty()) {
				throw ApiException.badRequest("invalid_booking", "The booking is not valid", this.reasons);
			}
			if (this.seatProblem != null) {
				throw ApiException.withReasons(HttpStatus.CONFLICT, "not_enough_seats", "Not enough seats on this day",
						List.of(this.seatProblem));
			}
		}

	}

}
