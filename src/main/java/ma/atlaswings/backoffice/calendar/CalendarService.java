package ma.atlaswings.backoffice.calendar;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Busiest;
import ma.atlaswings.backoffice.calendar.CalendarResponse.CalendarRange;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Day;
import ma.atlaswings.backoffice.calendar.CalendarResponse.DayBooking;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Example;
import ma.atlaswings.backoffice.calendar.CalendarResponse.FleetRef;
import ma.atlaswings.backoffice.calendar.CalendarResponse.PriceChange;
import ma.atlaswings.backoffice.calendar.CalendarResponse.ProductSeats;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Raise;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Ref;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Rule;
import ma.atlaswings.backoffice.calendar.CalendarResponse.RuleInput;
import ma.atlaswings.backoffice.calendar.CalendarResponse.RulePreview;
import ma.atlaswings.backoffice.calendar.CalendarResponse.RuleRef;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.CalendarRules;
import ma.atlaswings.backoffice.product.ProductCalendarService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Module 5, the Calendar (CAL-01..19): every booking of every product by day, and the quick
 * functions "stop reservations" and "raise the price" ({@link CalendarRules}). OWNER and
 * MANAGER only. Rules go to the action log, category OPERATIONS.
 */
@Service
public class CalendarService {

	static final int MAX_RANGE_DAYS = 62;

	static final int MAX_RULE_DAYS = 366;

	static final String TARGET = "CALENDAR_RULE";

	static final List<String> STATUSES = List.of("NEW", "AWAITING_PAYMENT", "CONFIRMED", "ASSIGNED", "DONE",
			"CANCELLED");

	static final List<String> DEFAULT_STATUSES = List.of("NEW", "AWAITING_PAYMENT", "CONFIRMED", "ASSIGNED");

	static final List<String> KINDS = List.of("STOP", "RAISE");

	static final List<String> SCOPES = List.of("ALL", "CATEGORY", "BRAND", "PRODUCT", "OPTION");

	private static final BigDecimal MAX_PERCENT = new BigDecimal("1000");

	private static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000");

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	private final JdbcTemplate jdbc;

	private final CalendarRules rules;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ZoneId zone;

	private static final tools.jackson.databind.json.JsonMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
		.build();

	public CalendarService(JdbcTemplate jdbc, CalendarRules rules, AuditLog auditLog, Clock clock,
			@Value("${app.time-zone}") String timeZone) {
		this.jdbc = jdbc;
		this.rules = rules;
		this.auditLog = auditLog;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	// ---------------------------------------------------------------- the calendar

	/**
	 * CAL-04..07: the days from {@code from} to {@code to} with their bookings, seats and rules.
	 * @throws ApiException 400 invalid_range / invalid_filter
	 */
	@Transactional(readOnly = true)
	public CalendarRange range(Filters f) {
		LocalDate today = today();
		LocalDate from = parse(f.from(), "from");
		LocalDate to = parse(f.to(), "to");
		if (from == null || to == null) {
			throw range("from and to: YYYY-MM-DD");
		}
		if (to.isBefore(from)) {
			throw range("to: on or after from");
		}
		if (from.getYear() < 2000 || to.getYear() > 2100) {
			throw range("dates: years 2000 to 2100");
		}
		if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
			throw range("at most " + MAX_RANGE_DAYS + " days");
		}
		List<String> reasons = new ArrayList<>();
		List<String> statuses = DEFAULT_STATUSES;
		if (f.status() != null && !f.status().isBlank()) {
			statuses = new ArrayList<>();
			for (String part : f.status().split(",")) {
				String status = part.strip().toUpperCase(Locale.ROOT);
				if (!STATUSES.contains(status)) {
					reasons.add("status: a comma list of " + String.join(", ", STATUSES));
					break;
				}
				statuses.add(status);
			}
		}
		UUID assignedTo = null;
		boolean unassigned = "none".equalsIgnoreCase(blank(f.assignedTo()));
		if (!unassigned && blank(f.assignedTo()) != null) {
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

		Map<UUID, UUID> parents = new HashMap<>();
		this.jdbc.query("SELECT id, parent_id FROM categories",
				(rs) -> {
					parents.put(rs.getObject("id", UUID.class), rs.getObject("parent_id", UUID.class));
				});
		Set<UUID> subtree = (f.categoryId() != null) ? below(f.categoryId(), parents) : null;

		// The products in the filters, one entry per option (seats, busiest, full: per option, V34).
		Map<UUID, Product> products = new LinkedHashMap<>();
		List<ProductOption> options = new ArrayList<>();
		this.jdbc.query("""
				SELECT p.id, p.name, p.active, p.category_id, p.seats_per_day, o ->> 'id' AS option_id,
				       o ->> 'name' AS option_name, (o -> 'capacity' ->> 'seatsPerDay')::int AS option_seats,
				       (o -> 'capacity') IS NOT NULL AS has_capacity,
				       (o -> 'schedule' -> 'weekdays')::text AS option_weekdays
				FROM products p CROSS JOIN LATERAL jsonb_array_elements(p.options) WITH ORDINALITY AS t(o, n)
				ORDER BY lower(p.name), p.id, t.n""", (rs) -> {
			UUID id = rs.getObject("id", UUID.class);
			UUID category = rs.getObject("category_id", UUID.class);
			if ((f.productId() == null || f.productId().equals(id)) && (subtree == null || subtree.contains(category))
					&& rs.getString("option_id") != null) {
				Product product = products.computeIfAbsent(id,
						(key) -> new Product(id, string(rs, "name"), bool(rs, "active"), category));
				Integer seats = rs.getObject("option_seats", Integer.class);
				String weekdays = rs.getString("option_weekdays");
				options.add(new ProductOption(product, UUID.fromString(rs.getString("option_id")),
						rs.getString("option_name"),
						(seats != null || rs.getBoolean("has_capacity")) ? seats : rs.getObject("seats_per_day", Integer.class),
						weekdays));
			}
		});
		Map<String, int[]> overrides = new HashMap<>();
		this.jdbc.query("""
				SELECT product_id, option_id, day, active, seats_limit FROM product_day_overrides
				WHERE day BETWEEN ? AND ?""", (rs) -> {
			Integer limit = rs.getObject("seats_limit", Integer.class);
			overrides.put(key(rs.getObject("option_id", UUID.class), rs.getDate("day").toLocalDate()),
					new int[] { rs.getBoolean("active") ? 1 : 0, (limit != null) ? limit : -1 });
		}, Date.valueOf(from), Date.valueOf(to));
		Map<String, Integer> taken = new HashMap<>();
		this.jdbc.query("""
				SELECT option_id, trip_date, sum(seats) AS s FROM bookings
				WHERE trip_date BETWEEN ? AND ? AND status <> 'CANCELLED' GROUP BY option_id, trip_date""", (rs) -> {
			taken.put(key(rs.getObject("option_id", UUID.class), rs.getDate("trip_date").toLocalDate()),
					rs.getInt("s"));
		}, Date.valueOf(from), Date.valueOf(to));
		// Batch 16: the customers' ACTIVE spot holds take seats too.
		this.jdbc.query("""
				SELECT option_id, trip_date, sum(seats) AS s FROM booking_holds
				WHERE trip_date BETWEEN ? AND ? AND status = 'ACTIVE' AND expires_at > now() GROUP BY option_id, trip_date""",
				(rs) -> {
					taken.merge(key(rs.getObject("option_id", UUID.class), rs.getDate("trip_date").toLocalDate()),
							rs.getInt("s"), Integer::sum);
				}, Date.valueOf(from), Date.valueOf(to));

		// The rules, and the scope the filters stand for.
		List<CalendarRules.Rule> all = this.rules.load(from, to);
		Map<UUID, String> names = scopeNames(all);
		Set<UUID> filterCategories = new HashSet<>();
		if (f.productId() != null && products.containsKey(f.productId())) {
			filterCategories.addAll(above(products.get(f.productId()).categoryId(), parents));
		}
		else if (f.categoryId() != null) {
			filterCategories.addAll(above(f.categoryId(), parents));
		}

		// The bookings.
		StringBuilder where = new StringBuilder(" WHERE b.trip_date BETWEEN ? AND ? AND b.status IN (");
		List<Object> args = new ArrayList<>(List.of(Date.valueOf(from), Date.valueOf(to)));
		for (int i = 0; i < statuses.size(); i++) {
			where.append((i > 0) ? ", ?" : "?");
			args.add(statuses.get(i));
		}
		where.append(")");
		if (f.productId() != null) {
			where.append(" AND b.product_id = ?");
			args.add(f.productId());
		}
		if (f.brandId() != null) {
			where.append(" AND b.brand_id = ?");
			args.add(f.brandId());
		}
		if (unassigned) {
			where.append(" AND b.assigned_to IS NULL");
		}
		else if (assignedTo != null) {
			where.append(" AND b.assigned_to = ?");
			args.add(assignedTo);
		}
		Map<LocalDate, List<DayBooking>> bookings = new HashMap<>();
		this.jdbc.query("""
				SELECT b.id, b.reference, b.trip_date, b.start_time, b.status, b.payment_status, b.product_id,
				       p.name AS product_name, p.category_id, b.option_name, b.people_count, b.customer_name,
				       b.assigned_to, u.display_name, u.fleet_type, b.starts_next_day, b.schedule_mode,
				       b.schedule_windows::text AS schedule_windows
				FROM bookings b JOIN products p ON p.id = b.product_id LEFT JOIN users u ON u.id = b.assigned_to
				""" + where + " ORDER BY " + ma.atlaswings.backoffice.booking.BookingService.byTrip("ASC"), (rs) -> {
			if (subtree != null && !subtree.contains(rs.getObject("category_id", UUID.class))) {
				return;
			}
			UUID fleet = rs.getObject("assigned_to", UUID.class);
			bookings.computeIfAbsent(rs.getDate("trip_date").toLocalDate(), (d) -> new ArrayList<>())
				.add(new DayBooking(rs.getObject("id", UUID.class), rs.getString("reference"),
						rs.getString("start_time"), rs.getString("status"), rs.getString("payment_status"),
						rs.getObject("product_id", UUID.class), rs.getString("product_name"),
						rs.getString("option_name"), rs.getInt("people_count"), rs.getString("customer_name"),
						(fleet != null) ? new FleetRef(fleet, rs.getString("display_name"), rs.getString("fleet_type"))
								: null,
						rs.getBoolean("starts_next_day"), rs.getString("schedule_mode"),
						(rs.getString("schedule_windows") != null) ? JSON.readValue(rs.getString("schedule_windows"),
								new tools.jackson.core.type.TypeReference<List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow>>() {
								}) : null));
		}, args.toArray());

		List<Day> days = new ArrayList<>();
		for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
			LocalDate day = date;
			List<CalendarRules.Rule> onDay = all.stream().filter((rule) -> rule.covers(day)).toList();
			List<DayBooking> dayBookings = bookings.getOrDefault(day, List.of());
			Busiest busiest = null;
			int full = 0;
			List<ProductSeats> seats = new ArrayList<>();
			for (ProductOption option : options) {
				Product product = option.product();
				int[] override = overrides.get(key(option.id(), day));
				// Null = unlimited (Update 3): never full, not in busiest; a day override may still set a limit.
				Integer limit = (override != null && override[1] > 0) ? Integer.valueOf(override[1]) : option.seatsPerDay();
				int seatsTaken = taken.getOrDefault(key(option.id(), day), 0);
				Set<UUID> productCategories = above(product.categoryId(), parents);
				boolean stopped = onDay.stream()
					.anyMatch((rule) -> "STOP".equals(rule.kind())
							&& hitsProduct(rule, product.id(), option.id(), productCategories));
				boolean open = product.active() && (override == null || override[0] == 1) && !stopped
						&& option.runsOn(day);
				boolean isFull = limit != null && seatsTaken > 0 && seatsTaken >= limit;
				if (isFull) {
					full++;
				}
				if (seatsTaken > 0 && limit != null) {
					double ratio = BigDecimal.valueOf(seatsTaken)
						.divide(BigDecimal.valueOf(limit), 2, RoundingMode.HALF_UP)
						.doubleValue();
					if (busiest == null || ratio > busiest.ratio()) {
						busiest = new Busiest(product.id(), product.name(), option.id(), option.name(), seatsTaken, limit,
								ratio);
					}
				}
				if (seatsTaken > 0 || product.id().equals(f.productId())) {
					seats.add(new ProductSeats(product.id(), product.name(), option.id(), option.name(), seatsTaken, limit,
							isFull, open));
				}
			}
			List<CalendarRules.Rule> scoped = onDay.stream()
				.filter((rule) -> hitsScope(rule, f, filterCategories))
				.toList();
			CalendarRules.Rule raise = scoped.stream()
				.filter((rule) -> "RAISE".equals(rule.kind()))
				.findFirst()
				.orElse(null);
			days.add(new Day(day, day.isBefore(today), dayBookings.size(),
					dayBookings.stream().mapToInt(DayBooking::peopleCount).sum(), busiest, full,
					scoped.stream().anyMatch((rule) -> "STOP".equals(rule.kind())),
					(raise != null) ? new Raise(raise.id(), raise.priceChange().type(),
							signed(raise.priceChange()).setScale(2, RoundingMode.HALF_UP)) : null,
					onDay.stream()
						.map((rule) -> new RuleRef(rule.id(), rule.kind(), rule.scope(), rule.optionId(),
								scopeName(rule.scope(), rule.scopeId(), rule.optionId(), names)))
						.toList(),
					dayBookings, seats));
		}
		return new CalendarRange(from, to, today, "EUR", days);
	}

	/**
	 * A rule hits one option of a product: ALL, its product, this option, or a category at or above its category.
	 * Brand rules: no.
	 */
	private static boolean hitsProduct(CalendarRules.Rule rule, UUID productId, UUID optionId, Set<UUID> categories) {
		return switch (rule.scope()) {
			case "ALL" -> true;
			case "PRODUCT" -> rule.scopeId().equals(productId);
			case "OPTION" -> rule.scopeId().equals(productId) && optionId.equals(rule.optionId());
			case "CATEGORY" -> categories.contains(rule.scopeId());
			default -> false;
		};
	}

	/** The scope the filters stand for (see the contract). */
	private static boolean hitsScope(CalendarRules.Rule rule, Filters f, Set<UUID> filterCategories) {
		return switch (rule.scope()) {
			case "ALL" -> true;
			case "PRODUCT" -> rule.scopeId().equals(f.productId());
			// One option only: not the whole day's stop / price (it shows in the day's rules and the option's seats).
			case "OPTION" -> false;
			case "CATEGORY" -> filterCategories.contains(rule.scopeId());
			case "BRAND" -> rule.scopeId().equals(f.brandId());
			default -> false;
		};
	}

	// ---------------------------------------------------------------- rules

	/** @param include active (default: the last day is today or later) or all */
	@Transactional(readOnly = true)
	public List<Rule> rules(String include) {
		boolean everything = "all".equalsIgnoreCase(blank(include));
		if (!everything && blank(include) != null && !"active".equalsIgnoreCase(include.strip())) {
			throw ApiException.badRequest("invalid_filter", "The filter is not valid", List.of("include: active or all"));
		}
		LocalDate today = today();
		List<Rule> found = this.jdbc.query("""
				SELECT r.*, u.display_name FROM calendar_rules r LEFT JOIN users u ON u.id = r.created_by
				WHERE ? OR r.date_to >= ? ORDER BY r.created_at DESC, r.id DESC""", (rs, n) -> {
			UUID by = rs.getObject("created_by", UUID.class);
			String type = rs.getString("price_change_type");
			LocalDate to = rs.getDate("date_to").toLocalDate();
			return new Rule(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("scope"),
					rs.getObject("scope_id", UUID.class), rs.getObject("option_id", UUID.class), null,
					rs.getDate("date_from").toLocalDate(), to,
					(type != null) ? new PriceChange(type, rs.getBigDecimal("price_change_value")) : null,
					rs.getString("reason"), rs.getTimestamp("created_at").toInstant(),
					(by != null) ? new Ref(by, rs.getString("display_name")) : null, to.isBefore(today));
		}, everything, Date.valueOf(today));
		List<UUID> ids = new ArrayList<>();
		found.forEach((rule) -> {
			if (rule.scopeId() != null) {
				ids.add(rule.scopeId());
			}
			if (rule.optionId() != null) {
				ids.add(rule.optionId());
			}
		});
		Map<UUID, String> names = names(ids);
		return found.stream().map((rule) -> withName(rule, names)).toList();
	}

	/** The dialog text: bookings kept, products affected, a price example. Never saves. */
	@Transactional(readOnly = true)
	public RulePreview preview(RuleInput body) {
		Checked rule = check(body);
		List<Object> args = new ArrayList<>(List.of(Date.valueOf(rule.from()), Date.valueOf(rule.to())));
		String productScope = productScope(rule, args);
		Long kept = this.jdbc.queryForObject("""
				SELECT count(*) FROM bookings b JOIN products p ON p.id = b.product_id
				WHERE b.status <> 'CANCELLED' AND b.trip_date BETWEEN ? AND ?""" + productScope
				+ ("BRAND".equals(rule.scope()) ? " AND b.brand_id = ?" : "")
				+ ("OPTION".equals(rule.scope()) ? " AND b.option_id = ?" : ""),
				Long.class, withBrand(rule, args).toArray());
		List<Object> productArgs = new ArrayList<>();
		String products = productScope(rule, productArgs);
		Long affected = this.jdbc.queryForObject("SELECT count(*) FROM products p WHERE p.active AND p.type = 'DAY_TRIP'" + products,
				Long.class, productArgs.toArray());
		Example example = null;
		if ("RAISE".equals(rule.kind()) && "OPTION".equals(rule.scope())) {
			// One option: its adult (or traveler) price, else its lowest price.
			example = this.jdbc.query("""
					SELECT p.id, p.name, o ->> 'name' AS option_name,
					       coalesce((SELECT (x ->> 'price')::numeric FROM jsonb_array_elements(o -> 'prices') x
					                 WHERE x ->> 'peopleType' IN ('adult', 'traveler') AND x ->> 'price' IS NOT NULL
					                 LIMIT 1),
					                (SELECT min((x ->> 'price')::numeric) FROM jsonb_array_elements(o -> 'prices') x))
					           AS price
					FROM products p CROSS JOIN LATERAL jsonb_array_elements(p.options) o
					WHERE p.id = ? AND o ->> 'id' = ?""", (rs, n) -> {
				BigDecimal price = rs.getBigDecimal("price");
				if (price == null) {
					return null;
				}
				price = price.setScale(2, RoundingMode.HALF_UP);
				return new Example(rs.getObject("id", UUID.class), rs.getString("name"), price,
						ProductCalendarService.dayPrice(price, rule.change(), null), rs.getString("option_name"));
			}, rule.scopeId(), rule.optionId().toString()).stream().filter((e) -> e != null).findFirst().orElse(null);
		}
		else if ("RAISE".equals(rule.kind())) {
			example = this.jdbc.query("""
					SELECT p.id, p.name, p.price_from FROM products p WHERE p.price_from IS NOT NULL AND p.type = 'DAY_TRIP'""" + products
					+ " ORDER BY p.active DESC, lower(p.name), p.id LIMIT 1", (rs, n) -> {
				BigDecimal price = rs.getBigDecimal("price_from").setScale(2, RoundingMode.HALF_UP);
				return new Example(rs.getObject("id", UUID.class), rs.getString("name"), price,
						ProductCalendarService.dayPrice(price, rule.change(), null), null);
			}, productArgs.toArray()).stream().findFirst().orElse(null);
		}
		return new RulePreview((kept != null) ? kept : 0, (affected != null) ? affected : 0, example);
	}

	/**
	 * CAL-09..19: a stop or a raise. Bookings already received never change.
	 * @throws ApiException 400 invalid_rule
	 */
	@Transactional
	public Rule create(UUID actorId, RuleInput body) {
		Checked rule = check(body);
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO calendar_rules (id, kind, scope, scope_id, option_id, date_from, date_to, price_change_type,
				       price_change_value, reason, created_at, created_by)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, rule.kind(), rule.scope(), rule.scopeId(),
				rule.optionId(),
				Date.valueOf(rule.from()), Date.valueOf(rule.to()),
				(rule.change() != null) ? rule.change().type() : null,
				(rule.change() != null) ? signed(rule.change()) : null, rule.reason(),
				Timestamp.from(this.clock.instant()), actorId);
		Rule created = find(id);
		AuditAction action = "STOP".equals(rule.kind()) ? AuditAction.CALENDAR_STOP_ADDED
				: "lower".equals(rule.change().direction()) ? AuditAction.CALENDAR_LOWER_ADDED
						: AuditAction.CALENDAR_RAISE_ADDED;
		this.auditLog.record(action, actorId, TARGET, id, null, created);
		return created;
	}

	/**
	 * Reopen (a stop) or remove (a raise): deletes the rule. Bookings keep their price.
	 * @throws ApiException 404 calendar_rule_not_found
	 */
	@Transactional
	public void delete(UUID actorId, UUID id) {
		Rule rule = find(id);
		this.jdbc.update("DELETE FROM calendar_rules WHERE id = ?", id);
		this.auditLog.record(AuditAction.CALENDAR_RULE_REMOVED, actorId, TARGET, id, rule, null);
	}

	private Rule find(UUID id) {
		return rules("all").stream()
			.filter((rule) -> rule.id().equals(id))
			.findFirst()
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "calendar_rule_not_found",
					"Rule not found"));
	}

	/** @throws ApiException 400 invalid_rule */
	private Checked check(RuleInput body) {
		List<String> reasons = new ArrayList<>();
		if (body == null) {
			throw ApiException.badRequest("invalid_rule", "The rule is not valid", List.of("body: required"));
		}
		String kind = upper(body.kind());
		if (kind == null || !KINDS.contains(kind)) {
			reasons.add("kind: STOP or RAISE");
		}
		String scope = upper(body.scope());
		if (scope == null || !SCOPES.contains(scope)) {
			reasons.add("scope: ALL, CATEGORY, BRAND, PRODUCT or OPTION");
		}
		else if ("ALL".equals(scope)) {
			if (body.scopeId() != null) {
				reasons.add("scopeId: leave it out for ALL");
			}
		}
		else if (body.scopeId() == null) {
			reasons.add("scopeId: required for " + scope);
		}
		else {
			String table = switch (scope) {
				case "CATEGORY" -> "categories";
				case "BRAND" -> "brands";
				default -> "products";
			};
			Long count = this.jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE id = ?", Long.class,
					body.scopeId());
			if (count == null || count == 0) {
				reasons.add("scopeId: unknown " + ("OPTION".equals(scope) ? "product" : scope.toLowerCase(Locale.ROOT)));
			}
			else if ("OPTION".equals(scope) && body.optionId() != null) {
				Long option = this.jdbc.queryForObject("""
						SELECT count(*) FROM products p CROSS JOIN LATERAL jsonb_array_elements(p.options) o
						WHERE p.id = ? AND o ->> 'id' = ?""", Long.class, body.scopeId(), body.optionId().toString());
				if (option == null || option == 0) {
					reasons.add("optionId: not an option of this product");
				}
			}
		}
		if ("OPTION".equals(scope) && body.optionId() == null) {
			reasons.add("optionId: required for OPTION");
		}
		else if (scope != null && !"OPTION".equals(scope) && body.optionId() != null) {
			reasons.add("optionId: only for OPTION");
		}
		LocalDate today = today();
		LocalDate from = parse(body.from(), "from", reasons);
		LocalDate to = parse(body.to(), "to", reasons);
		if (from == null && blank(body.from()) == null) {
			reasons.add("from: required");
		}
		if (to == null && blank(body.to()) == null) {
			reasons.add("to: required");
		}
		if (from != null && to != null) {
			if (from.isBefore(today)) {
				reasons.add("from: today or later");
			}
			if (to.isBefore(from)) {
				reasons.add("to: on or after from");
			}
			else if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RULE_DAYS) {
				reasons.add("at most " + MAX_RULE_DAYS + " days");
			}
			if (to.getYear() > 2100) {
				reasons.add("to: 2100 at most");
			}
		}
		ProductCalendarService.PriceChange change = null;
		if ("RAISE".equals(kind)) {
			PriceChange price = body.priceChange();
			if (price == null) {
				reasons.add("priceChange: required for RAISE");
			}
			else {
				boolean percent = "percent".equals(price.type());
				if (!percent && !"amount".equals(price.type())) {
					reasons.add("priceChange.type: percent or amount");
				}
				// Signed: more than 0 = raise, less than 0 = lower (a promo). Like the product calendar, a
				// lowered price is cut at 0 EUR; a percent can't lower by more than 100%.
				BigDecimal value = price.value();
				if (value == null || value.signum() == 0) {
					reasons.add("priceChange.value: more than 0 (raise) or less than 0 (lower), not 0");
				}
				else if (value.stripTrailingZeros().scale() > 2) {
					reasons.add("priceChange.value: at most 2 decimals");
				}
				else if (value.signum() > 0 && value.compareTo(percent ? MAX_PERCENT : MAX_AMOUNT) > 0) {
					reasons.add("priceChange.value: at most " + (percent ? "1000%" : "1000000 EUR"));
				}
				else if (value.signum() < 0 && percent && value.negate().compareTo(HUNDRED) > 0) {
					reasons.add("priceChange.value: a price can't go below 0 (lower by 100% at most)");
				}
				else if (value.signum() < 0 && !percent && value.negate().compareTo(MAX_AMOUNT) > 0) {
					reasons.add("priceChange.value: at most 1000000 EUR");
				}
				change = (value != null && value.signum() != 0) ? new ProductCalendarService.PriceChange(
						(value.signum() < 0) ? "lower" : "raise", price.type(),
						value.abs().setScale(2, RoundingMode.HALF_UP)) : null;
			}
		}
		else if ("STOP".equals(kind) && body.priceChange() != null) {
			reasons.add("priceChange: only for RAISE");
		}
		String reason = blank(body.reason());
		if (reason != null && reason.strip().length() > 200) {
			reasons.add("reason: 200 characters at most");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_rule", "The rule is not valid", reasons);
		}
		return new Checked(kind, scope, body.scopeId(), "OPTION".equals(scope) ? body.optionId() : null, from, to, change,
				(reason != null) ? reason.strip() : null);
	}

	/** The stored value: less than 0 = lower. */
	private static BigDecimal signed(ProductCalendarService.PriceChange change) {
		return "lower".equals(change.direction()) ? change.value().negate() : change.value();
	}

	/** " AND ..." for the products a rule hits (BRAND and ALL: every product). */
	private String productScope(Checked rule, List<Object> args) {
		return switch (rule.scope()) {
			case "PRODUCT", "OPTION" -> {
				args.add(rule.scopeId());
				yield " AND p.id = ?";
			}
			case "CATEGORY" -> {
				args.add(rule.scopeId());
				yield " " + """
						AND p.category_id IN (WITH RECURSIVE tree AS (SELECT id, 0 AS depth FROM categories
						 WHERE id = ? UNION ALL SELECT c.id, tree.depth + 1 FROM categories c JOIN tree
						 ON c.parent_id = tree.id WHERE tree.depth < 20) SELECT id FROM tree)""".replace("\n", " ");
			}
			default -> "";
		};
	}

	private static List<Object> withBrand(Checked rule, List<Object> args) {
		if ("BRAND".equals(rule.scope())) {
			args.add(rule.scopeId());
		}
		if ("OPTION".equals(rule.scope())) {
			args.add(rule.optionId());
		}
		return args;
	}

	private Rule withName(Rule rule, Map<UUID, String> names) {
		return new Rule(rule.id(), rule.kind(), rule.scope(), rule.scopeId(), rule.optionId(),
				scopeName(rule.scope(), rule.scopeId(), rule.optionId(), names), rule.from(), rule.to(), rule.priceChange(),
				rule.reason(), rule.createdAt(), rule.createdBy(), rule.past());
	}

	private Map<UUID, String> scopeNames(List<CalendarRules.Rule> rules) {
		List<UUID> ids = new ArrayList<>();
		rules.forEach((rule) -> {
			if (rule.scopeId() != null) {
				ids.add(rule.scopeId());
			}
			if (rule.optionId() != null) {
				ids.add(rule.optionId());
			}
		});
		return names(ids);
	}

	/** Names of categories, brands, products and options ("option · product") by id. */
	private Map<UUID, String> names(List<UUID> ids) {
		Map<UUID, String> names = new HashMap<>();
		if (ids.isEmpty()) {
			return names;
		}
		this.jdbc.query("""
				SELECT id, name FROM categories UNION ALL SELECT id, name FROM brands
				UNION ALL SELECT id, name FROM products""", (rs) -> {
			UUID id = rs.getObject("id", UUID.class);
			if (ids.contains(id)) {
				names.put(id, rs.getString("name"));
			}
		});
		this.jdbc.query("""
				SELECT o ->> 'id' AS option_id, o ->> 'name' AS option_name, p.name
				FROM products p CROSS JOIN LATERAL jsonb_array_elements(p.options) o
				WHERE o ->> 'id' IS NOT NULL""", (rs) -> {
			UUID id = UUID.fromString(rs.getString("option_id"));
			if (ids.contains(id)) {
				names.put(id, rs.getString("option_name") + " · " + rs.getString("name"));
			}
		});
		return names;
	}

	/** OPTION: "option name · product name"; ALL: "All products"; a removed one: "(removed)". */
	private static String scopeName(String scope, UUID id, UUID optionId, Map<UUID, String> names) {
		if ("OPTION".equals(scope)) {
			return names.getOrDefault(optionId, "(removed)");
		}
		return "ALL".equals(scope) ? "All products" : names.getOrDefault(id, "(removed)");
	}

	/** This category and every category below it. */
	private static Set<UUID> below(UUID id, Map<UUID, UUID> parents) {
		Set<UUID> found = new HashSet<>();
		found.add(id);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (Map.Entry<UUID, UUID> entry : parents.entrySet()) {
				if (entry.getValue() != null && found.contains(entry.getValue()) && found.add(entry.getKey())) {
					grew = true;
				}
			}
		}
		return found;
	}

	/** This category and every category above it. */
	private static Set<UUID> above(UUID id, Map<UUID, UUID> parents) {
		Set<UUID> found = new HashSet<>();
		UUID current = id;
		while (current != null && found.add(current)) {
			current = parents.get(current);
		}
		return found;
	}

	private static String key(UUID productId, LocalDate day) {
		return productId + "/" + day;
	}

	private LocalDate today() {
		return LocalDate.ofInstant(this.clock.instant(), this.zone);
	}

	private static ApiException range(String reason) {
		return ApiException.badRequest("invalid_range", "The dates are not valid", List.of(reason));
	}

	private static LocalDate parse(String value, String name) {
		if (blank(value) == null) {
			return null;
		}
		try {
			return LocalDate.parse(value.strip());
		}
		catch (DateTimeParseException ex) {
			throw range(name + ": YYYY-MM-DD");
		}
	}

	private static LocalDate parse(String value, String name, List<String> reasons) {
		if (blank(value) == null) {
			return null;
		}
		try {
			return LocalDate.parse(value.strip());
		}
		catch (DateTimeParseException ex) {
			reasons.add(name + ": YYYY-MM-DD");
			return null;
		}
	}

	private static String blank(String value) {
		return (value == null || value.isBlank()) ? null : value;
	}

	private static String upper(String value) {
		return (blank(value) != null) ? value.strip().toUpperCase(Locale.ROOT) : null;
	}

	/** The calendar filters (all optional except the dates). */
	public record Filters(String from, String to, UUID categoryId, UUID brandId, UUID productId, String assignedTo,
			String status) {
	}

	private record Product(UUID id, String name, boolean active, UUID categoryId) {
	}

	/**
	 * One option of a product, with its seats per day.
	 * @param seatsPerDay null = unlimited
	 * @param weekdays the schedule's weekdays as JSON text (null = every day)
	 */
	private record ProductOption(Product product, UUID id, String name, Integer seatsPerDay, String weekdays) {

		boolean runsOn(LocalDate day) {
			String code = List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun").get(day.getDayOfWeek().getValue() - 1);
			return this.weekdays == null || this.weekdays.contains("\"" + code + "\"");
		}

	}

	private static String string(java.sql.ResultSet rs, String column) {
		try {
			return rs.getString(column);
		}
		catch (java.sql.SQLException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static boolean bool(java.sql.ResultSet rs, String column) {
		try {
			return rs.getBoolean(column);
		}
		catch (java.sql.SQLException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private record Checked(String kind, String scope, UUID scopeId, UUID optionId, LocalDate from, LocalDate to,
			ProductCalendarService.PriceChange change, String reason) {
	}

}
