package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The product calendar (v3): day by day, the seats, the bookings and the price, and the changes
 * for single days (day overrides: price raised or lowered by % or EUR, active or not, seats
 * limit). No override row = the day follows the product. Days are dates in Africa/Casablanca.
 * Changes are in the action log, category OPERATIONS (Managers see them).
 * <p>
 * Per option (V34): each option has its own seats per day and its own day overrides; the bookings
 * of an option take that option's seats only. The Module 5 rules (stops, price rules) hit every
 * option of the products they cover.
 */
@Service
public class ProductCalendarService {

	/** Days per call (GET range, PUT and DELETE dates). */
	static final int MAX_DAYS = 366;

	static final int MAX_SEATS_LIMIT = 10_000;

	static final BigDecimal MAX_RAISE_PERCENT = new BigDecimal("1000");

	static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000");

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	private final JdbcTemplate jdbc;

	private final ProductService products;

	private final ProductUsage usage;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ZoneId zone;

	private final CalendarRules rules;

	public ProductCalendarService(JdbcTemplate jdbc, ProductService products, ProductUsage usage, AuditLog auditLog,
			Clock clock, @Value("${app.time-zone}") String timeZone, CalendarRules rules) {
		this.jdbc = jdbc;
		this.products = products;
		this.usage = usage;
		this.rules = rules;
		this.auditLog = auditLog;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	/**
	 * The days of one option from {@code from} to {@code to} (both included). Without from/to: the
	 * month ({@code YYYY-MM}, left out = this month).
	 * @param optionId left out = the first option
	 * @throws ApiException 400 invalid_range, 404 product_not_found
	 */
	@Transactional(readOnly = true)
	public Calendar calendar(UUID id, UUID optionId, String from, String to, String month) {
		ProductService.requireType(this.jdbc, id, ProductService.DAY_TRIP);
		ProductService.Stored stored = this.products.load(id);
		Option option = optionOrFirst(stored.product(), optionId, true);
		LocalDate today = today();
		LocalDate start;
		LocalDate end;
		if (blank(from) && blank(to)) {
			YearMonth ym;
			try {
				ym = blank(month) ? YearMonth.from(today) : YearMonth.parse(month.strip());
			}
			catch (DateTimeParseException ex) {
				throw invalidRange("month: \"YYYY-MM\"");
			}
			start = ym.atDay(1);
			end = ym.atEndOfMonth();
		}
		else {
			if (blank(from) || blank(to)) {
				throw invalidRange("from and to: both or none");
			}
			start = parseDate(from, "from");
			end = parseDate(to, "to");
			if (end.isBefore(start)) {
				throw invalidRange("to: on or after from");
			}
		}
		if (start.getYear() < 2000 || end.getYear() > 2100) {
			throw invalidRange("dates: years 2000 to 2100");
		}
		if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_DAYS) {
			throw invalidRange("at most " + MAX_DAYS + " days");
		}
		List<LocalDate> dates = start.datesUntil(end.plusDays(1)).toList();
		return new Calendar(id, option.id(), option.name(), start, end, today, ProductService.CURRENCY,
				OptionDefaults.capacity(stored.product(), option).seatsPerDay(), optionPriceFrom(option),
				stored.product().active(), days(id, stored, option, dates, today));
	}

	/**
	 * Changes some days of some options. Only what the body gives changes; the rest of each day
	 * stays. A day that ends up like the option (active, no seats limit, no price change) has no row.
	 * @throws ApiException 400 invalid_day_change, 404 product_not_found
	 */
	@Transactional
	public Days change(UUID actorId, UUID id, DaysChange body) {
		ProductService.requireType(this.jdbc, id, ProductService.DAY_TRIP);
		lock(id);
		ProductService.Stored stored = this.products.load(id);
		LocalDate today = today();
		List<String> reasons = new ArrayList<>();
		List<LocalDate> dates = dates((body != null) ? body.dates() : null, today, reasons);
		List<Option> options = options(stored.product(), (body != null) ? body.optionIds() : null, reasons);
		if (body == null || (body.price() == null && body.active() == null && body.seatsLimit() == null)) {
			reasons.add("give a price change, active or seatsLimit");
		}
		Change price = (body != null && body.price() != null) ? priceChange(body.price(), stored.product(), reasons)
				: null;
		if (body != null && body.seatsLimit() != null
				&& (body.seatsLimit() < 1 || body.seatsLimit() > MAX_SEATS_LIMIT)) {
			reasons.add("seatsLimit: 1 to " + MAX_SEATS_LIMIT);
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_day_change", "These days can't be changed", reasons);
		}
		Timestamp now = Timestamp.from(this.clock.instant());
		List<Map<String, Object>> changed = new ArrayList<>();
		for (Option option : options) {
			Map<LocalDate, DayOverride> before = overrides(id, option.id(), dates.get(0), dates.get(dates.size() - 1));
			for (LocalDate date : dates) {
				DayOverride old = before.get(date);
				DayOverride next = new DayOverride((body.active() != null) ? body.active() : (old == null || old.active()),
						(body.seatsLimit() != null) ? body.seatsLimit() : (old != null) ? old.seatsLimit() : null,
						(price != null) ? price.response() : (old != null) ? old.priceChange() : null);
				if (next.equals(old) || (old == null && next.isDefault())) {
					continue;
				}
				if (next.isDefault()) {
					this.jdbc.update("DELETE FROM product_day_overrides WHERE product_id = ? AND option_id = ? AND day = ?",
							id, option.id(), Date.valueOf(date));
				}
				else {
					Change row = (next.priceChange() != null) ? Change.of(next.priceChange()) : null;
					this.jdbc.update("""
							INSERT INTO product_day_overrides (id, product_id, option_id, day, active, seats_limit,
							            price_change_type, price_change_value, created_at, created_by, updated_at, updated_by)
							VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
							ON CONFLICT (product_id, option_id, day) DO UPDATE SET active = EXCLUDED.active,
							       seats_limit = EXCLUDED.seats_limit, price_change_type = EXCLUDED.price_change_type,
							       price_change_value = EXCLUDED.price_change_value, updated_at = EXCLUDED.updated_at,
							       updated_by = EXCLUDED.updated_by""", UUID.randomUUID(), id, option.id(), Date.valueOf(date),
							next.active(), next.seatsLimit(), (row != null) ? row.type() : null,
							(row != null) ? row.value() : null, now, actorId, now, actorId);
				}
				changed.add(logged(option, date, old));
			}
		}
		if (!changed.isEmpty()) {
			Map<String, Object> change = new LinkedHashMap<>();
			change.put("options", options.stream().map(Option::name).toList());
			change.put("dates", changed.stream().map((day) -> day.get("date")).distinct().toList());
			if (body.price() != null) {
				change.put("price", price.response());
			}
			if (body.active() != null) {
				change.put("active", body.active());
			}
			if (body.seatsLimit() != null) {
				change.put("seatsLimit", body.seatsLimit());
			}
			this.auditLog.record(AuditAction.PRODUCT_DAYS_CHANGED, actorId, ProductService.TARGET, id,
					Map.of("days", changed), change);
		}
		return new Days(options.get(0).id(), days(id, stored, options.get(0), dates, today));
	}

	/**
	 * Sets days back to the product settings (removes their overrides).
	 * @throws ApiException 400 invalid_day_change, 404 product_not_found
	 */
	@Transactional
	public Days reset(UUID actorId, UUID id, DaysReset body) {
		lock(id);
		ProductService.Stored stored = this.products.load(id);
		LocalDate today = today();
		List<String> reasons = new ArrayList<>();
		List<LocalDate> dates = dates((body != null) ? body.dates() : null, today, reasons);
		List<Option> options = options(stored.product(), (body != null) ? body.optionIds() : null, reasons);
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_day_change", "These days can't be reset", reasons);
		}
		List<Map<String, Object>> removed = new ArrayList<>();
		for (Option option : options) {
			Map<LocalDate, DayOverride> before = overrides(id, option.id(), dates.get(0),
					dates.get(dates.size() - 1));
			for (LocalDate date : dates) {
				if (before.containsKey(date)) {
					this.jdbc.update(
							"DELETE FROM product_day_overrides WHERE product_id = ? AND option_id = ? AND day = ?", id,
							option.id(), Date.valueOf(date));
					removed.add(logged(option, date, before.get(date)));
				}
			}
		}
		if (!removed.isEmpty()) {
			this.auditLog.record(AuditAction.PRODUCT_DAYS_RESET, actorId, ProductService.TARGET, id,
					Map.of("days", removed), Map.of("options", options.stream().map(Option::name).toList(), "dates",
							removed.stream().map((day) -> day.get("date")).distinct().toList()));
		}
		return new Days(options.get(0).id(), days(id, stored, options.get(0), dates, today));
	}

	/** The days of one option, in the given order. */
	private List<Day> days(UUID id, ProductService.Stored stored, Option option, List<LocalDate> dates,
			LocalDate today) {
		LocalDate first = dates.get(0);
		LocalDate last = dates.get(dates.size() - 1);
		Map<LocalDate, DayOverride> overrides = overrides(id, option.id(), first, last);
		Map<LocalDate, ProductUsage.Taken> taken = this.usage.taken(id, option.id(), first, last);
		BigDecimal basePrice = optionPriceFrom(option);
		Integer productLimit = OptionDefaults.capacity(stored.product(), option).seatsPerDay();
		CalendarRules.ForProduct rules = this.rules.forProduct(id, option.id(), stored.product().categoryId(), null,
				first, last);
		List<Day> days = new ArrayList<>();
		for (LocalDate date : dates) {
			DayOverride override = overrides.get(date);
			ProductUsage.Taken t = taken.getOrDefault(date, new ProductUsage.Taken(0, 0));
			Integer limit = (override != null && override.seatsLimit() != null) ? override.seatsLimit() : productLimit;
			PriceChange change = (override != null) ? override.priceChange() : null;
			// An unticked weekday of the option's schedule is closed (V41).
			boolean active = (override == null || override.active()) && !rules.stopped(date)
					&& OptionDefaults.runsOn(option, date);
			days.add(new Day(date, active, limit, t.seats(), t.reservations(), ProductService.full(t, limit),
					date.isBefore(today), basePrice, dayPrice(basePrice, rules.raise(date), change),
					override != null, override));
		}
		return days;
	}

	private Map<LocalDate, DayOverride> overrides(UUID id, UUID optionId, LocalDate from, LocalDate to) {
		Map<LocalDate, DayOverride> found = new HashMap<>();
		if (optionId == null) {
			return found;
		}
		this.jdbc.query("""
				SELECT day, active, seats_limit, price_change_type, price_change_value FROM product_day_overrides
				WHERE product_id = ? AND option_id = ? AND day BETWEEN ? AND ?""", (rs) -> {
			String type = rs.getString("price_change_type");
			found.put(rs.getDate("day").toLocalDate(),
					new DayOverride(rs.getBoolean("active"), rs.getObject("seats_limit", Integer.class),
							(type != null) ? new Change(type, rs.getBigDecimal("price_change_value")).response()
									: null));
		}, id, optionId, Date.valueOf(from), Date.valueOf(to));
		return found;
	}

	/**
	 * A product on one day, for a booking: the product, open or not, the seats limit and the price
	 * changes. Open = the product is on, the day override (if any) is active and no Module 5 stop
	 * (all, category or product) hits it. A brand stop only sets brandStopped (owner: a manual
	 * booking is allowed with a warning; the brand's form is blocked).
	 * @param optionId the option (its seats and day override); unknown or null = the first option
	 * @param brandId the booking's brand (brand rules), or null
	 * @throws ApiException 404 product_not_found
	 */
	public ProductDay productDay(UUID productId, UUID optionId, LocalDate date, UUID brandId) {
		ProductService.Stored stored = this.products.load(productId);
		Option option = optionOrFirst(stored.product(), optionId, false);
		DayOverride override = overrides(productId, (option != null) ? option.id() : null, date, date).get(date);
		Capacity capacity = OptionDefaults.capacity(stored.product(), option);
		CalendarRules.ForProduct rules = this.rules.forProduct(productId, (option != null) ? option.id() : null,
				stored.product().categoryId(), brandId, date, date);
		boolean stopped = rules.stopped(date);
		boolean open = Boolean.TRUE.equals(stored.product().active()) && (override == null || override.active())
				&& !stopped && OptionDefaults.runsOn(option, date);
		return new ProductDay(productId, stored.product(), open, stopped, rules.brandStopped(date),
				(override != null && override.seatsLimit() != null) ? override.seatsLimit() : capacity.seatsPerDay(),
				rules.raise(date), (override != null) ? override.priceChange() : null);
	}

	/**
	 * The product as stored, for the public booking form.
	 * @throws ApiException 404 product_not_found
	 */
	@Transactional(readOnly = true)
	public ProductRequest product(UUID productId) {
		return this.products.load(productId).product();
	}

	/**
	 * The days of the public booking form, from {@code from} to {@code to}: the same rules as
	 * {@link #productDay} (product switch, day override, Module 5 stops, the brand's stops count
	 * as stopped here) and the seats taken.
	 * @param option the option (its seats, day overrides and bookings)
	 * @param brandId the form's brand (its stops close the day), or null
	 */
	@Transactional(readOnly = true)
	public List<FormDay> formDays(UUID productId, ProductRequest product, Option option, UUID brandId, LocalDate from,
			LocalDate to) {
		Map<LocalDate, DayOverride> overrides = overrides(productId, option.id(), from, to);
		Map<LocalDate, ProductUsage.Taken> taken = this.usage.taken(productId, option.id(), from, to);
		CalendarRules.ForProduct rules = this.rules.forProduct(productId, option.id(), product.categoryId(), brandId,
				from, to);
		Integer productLimit = OptionDefaults.capacity(product, option).seatsPerDay();
		List<FormDay> days = new ArrayList<>();
		for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
			DayOverride override = overrides.get(date);
			boolean stopped = rules.stopped(date) || rules.brandStopped(date);
			boolean open = Boolean.TRUE.equals(product.active()) && (override == null || override.active())
					&& !stopped && OptionDefaults.runsOn(option, date);
			Integer limit = (override != null && override.seatsLimit() != null) ? override.seatsLimit() : productLimit;
			days.add(new FormDay(date, open, limit, taken.getOrDefault(date, new ProductUsage.Taken(0, 0)).seats(),
					rules.raise(date), (override != null) ? override.priceChange() : null));
		}
		return days;
	}

	/** The price of a day: the Module 5 rule first, then the day override on top. 2 decimals, never below 0. */
	public static BigDecimal dayPrice(BigDecimal base, PriceChange rule, PriceChange override) {
		BigDecimal price = (rule != null) ? Change.of(rule).apply(base) : base;
		return (override != null) ? Change.of(override).apply(price) : price;
	}

	/** Locks the product row until the end of the transaction (seats checks, day changes). */
	public void lockProduct(UUID id) {
		lock(id);
	}

	/** One locked product row: two changes of the same product's days wait for each other. */
	private void lock(UUID id) {
		if (this.jdbc.queryForList("SELECT id FROM products WHERE id = ? FOR UPDATE", UUID.class, id).isEmpty()) {
			throw ProductService.notFound();
		}
	}

	/** The option with this id; null id = the first option. @throws ApiException 400 when unknown (strict) */
	private static Option optionOrFirst(ProductRequest product, UUID optionId, boolean strict) {
		Option option = OptionDefaults.option(product, optionId);
		if (option != null) {
			return option;
		}
		if (optionId != null && strict) {
			throw invalidRange("optionId: not an option of this product");
		}
		return product.options().isEmpty() ? null : product.options().get(0);
	}

	/** The options of a PUT or DELETE: left out or empty = every option. */
	private static List<Option> options(ProductRequest product, List<UUID> optionIds, List<String> reasons) {
		if (optionIds == null || optionIds.isEmpty()) {
			return product.options();
		}
		List<Option> found = new ArrayList<>();
		for (UUID id : optionIds) {
			Option option = OptionDefaults.option(product, id);
			if (option == null) {
				reasons.add("optionIds: " + id + " is not an option of this product");
			}
			else if (!found.contains(option)) {
				found.add(option);
			}
		}
		return found.isEmpty() ? product.options() : found;
	}

	/** The "from" price of one option: its Adult or traveler price (else its lowest price). */
	public static BigDecimal optionPriceFrom(Option option) {
		return option.prices()
			.stream()
			.filter((price) -> "adult".equals(price.peopleType()) || ProductCatalog.TRAVELER.equals(price.peopleType()))
			.map(OptionPrice::price)
			.findFirst()
			.orElse(option.prices().stream().map(OptionPrice::price).min(BigDecimal::compareTo).orElse(null));
	}

	/** The dates of a PUT or DELETE: sorted, repeats removed, none in the past. */
	static List<LocalDate> dates(List<String> values, LocalDate today, List<String> reasons) {
		TreeSet<LocalDate> dates = new TreeSet<>();
		if (values == null || values.isEmpty()) {
			reasons.add("dates: at least one");
			return List.of(today);
		}
		if (values.size() > MAX_DAYS) {
			reasons.add("dates: at most " + MAX_DAYS);
			return List.of(today);
		}
		for (String value : values) {
			LocalDate date;
			try {
				date = LocalDate.parse((value != null) ? value.strip() : "");
			}
			catch (DateTimeParseException ex) {
				reasons.add("dates: \"" + value + "\" is not a date (YYYY-MM-DD)");
				continue;
			}
			if (date.isBefore(today)) {
				reasons.add("dates: " + date + " is in the past");
			}
			else if (date.getYear() > 2100) {
				reasons.add("dates: " + date + " is after 2100");
			}
			else {
				dates.add(date);
			}
		}
		return dates.isEmpty() ? List.of(today) : List.copyOf(dates);
	}

	/** Checks a price change; the price of a day never goes below 0. */
	static Change priceChange(PriceChange price, ProductRequest product, List<String> reasons) {
		int before = reasons.size();
		boolean raise = "raise".equals(price.direction());
		if (!raise && !"lower".equals(price.direction())) {
			reasons.add("price.direction: raise or lower");
		}
		boolean percent = "percent".equals(price.type());
		if (!percent && !"amount".equals(price.type())) {
			reasons.add("price.type: percent or amount");
		}
		BigDecimal value = price.value();
		if (value == null || value.signum() <= 0) {
			reasons.add("price.value: more than 0");
		}
		else if (value.stripTrailingZeros().scale() > 2) {
			reasons.add("price.value: at most 2 decimals");
		}
		else if (percent && raise && value.compareTo(MAX_RAISE_PERCENT) > 0) {
			reasons.add("price.value: at most " + MAX_RAISE_PERCENT + "%");
		}
		else if (percent && !raise && value.compareTo(HUNDRED) > 0) {
			reasons.add("price.value: a price can't go below 0 (lower by 100% at most)");
		}
		else if (!percent && value.compareTo(MAX_AMOUNT) > 0) {
			reasons.add("price.value: at most 1000000 EUR");
		}
		else if (!percent && !raise) {
			BigDecimal lowest = product.options()
				.stream()
				.flatMap((option) -> option.prices().stream())
				.map(OptionPrice::price)
				.min(BigDecimal::compareTo)
				.orElse(null);
			if (lowest != null && value.compareTo(lowest) > 0) {
				reasons.add("price.value: a price can't go below 0 (the lowest price is " + lowest.toPlainString()
						+ " EUR)");
			}
		}
		if (reasons.size() > before) {
			return null;
		}
		return new Change(price.type(), raise ? value : value.negate());
	}

	/** One day of one option for the action log: the date and what it had before (null = nothing). */
	private static Map<String, Object> logged(Option option, LocalDate date, DayOverride before) {
		Map<String, Object> day = new LinkedHashMap<>();
		day.put("option", option.name());
		day.put("date", date.toString());
		day.put("before", before);
		return day;
	}

	private LocalDate today() {
		return LocalDate.ofInstant(this.clock.instant(), this.zone);
	}

	private static LocalDate parseDate(String value, String name) {
		try {
			return LocalDate.parse(value.strip());
		}
		catch (DateTimeParseException ex) {
			throw invalidRange(name + ": \"YYYY-MM-DD\"");
		}
	}

	private static ApiException invalidRange(String reason) {
		return ApiException.badRequest("invalid_range", "The dates are not valid", List.of(reason));
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	/**
	 * A stored price change.
	 * @param type percent or amount
	 * @param value + raises, - lowers
	 */
	record Change(String type, BigDecimal value) {

		static Change of(PriceChange change) {
			return new Change(change.type(),
					"lower".equals(change.direction()) ? change.value().negate() : change.value());
		}

		PriceChange response() {
			return new PriceChange((this.value.signum() < 0) ? "lower" : "raise", this.type,
					this.value.abs().setScale(2, RoundingMode.UNNECESSARY));
		}

		/** The changed price: 2 decimals (half up), never below 0. Null stays null. */
		BigDecimal apply(BigDecimal price) {
			if (price == null) {
				return null;
			}
			BigDecimal changed = "percent".equals(this.type)
					? price.multiply(HUNDRED.add(this.value)).divide(HUNDRED, 2, RoundingMode.HALF_UP)
					: price.add(this.value);
			return changed.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
		}

	}

	/**
	 * @param from first day, @param to last day (both included)
	 * @param today in Casablanca
	 * @param optionId the option shown (one calendar per option)
	 * @param seatsPerDay the option's seats limit (null = unlimited)
	 * @param basePrice the option's price of a day: its Adult price (adult off: its lowest)
	 * @param productActive the product switch (off = no day is on the form)
	 */
	public record Calendar(UUID productId, UUID optionId, String optionName, LocalDate from, LocalDate to,
			LocalDate today, String currency, Integer seatsPerDay, BigDecimal basePrice, boolean productActive,
			List<Day> days) {
	}

	/**
	 * One day.
	 * @param active false = the form doesn't offer this day
	 * @param seatsLimit the override's limit, else the option's (null = unlimited, never full)
	 * @param seatsTaken seats of the bookings of the day (0 until Module 4)
	 * @param bookings bookings of the day (0 until Module 4)
	 * @param full seatsTaken reached seatsLimit
	 * @param basePrice the product price (Adult, cheapest option)
	 * @param price the price of this day (basePrice with the price change)
	 * @param custom the day has an override
	 * @param override what is changed for this day (null = nothing)
	 */
	public record Day(LocalDate date, boolean active, Integer seatsLimit, int seatsTaken, int bookings, boolean full,
			boolean past, BigDecimal basePrice, BigDecimal price, boolean custom, DayOverride override) {
	}

	/** @param seatsLimit null = the product's; @param priceChange null = the product's prices */
	public record DayOverride(boolean active, Integer seatsLimit, PriceChange priceChange) {

		boolean isDefault() {
			return this.active && this.seatsLimit == null && this.priceChange == null;
		}

	}

	/**
	 * @param direction raise or lower
	 * @param type percent or amount (EUR)
	 * @param value more than 0, 2 decimals at most
	 */
	public record PriceChange(String direction, String type, BigDecimal value) {

		@Override
		public boolean equals(Object other) {
			return other instanceof PriceChange that && java.util.Objects.equals(this.direction, that.direction)
					&& java.util.Objects.equals(this.type, that.type) && this.value != null && that.value != null
					&& this.value.compareTo(that.value) == 0;
		}

		@Override
		public int hashCode() {
			return java.util.Objects.hash(this.direction, this.type,
					(this.value != null) ? this.value.stripTrailingZeros() : null);
		}

	}

	/**
	 * PUT body. Left out (null) = no change for that part.
	 * @param optionIds the options to change; left out or empty = every option
	 */
	public record DaysChange(List<String> dates, PriceChange price, Boolean active, Integer seatsLimit,
			List<UUID> optionIds) {

		public DaysChange(List<String> dates, PriceChange price, Boolean active, Integer seatsLimit) {
			this(dates, price, active, seatsLimit, null);
		}

	}

	/** DELETE body. @param optionIds left out or empty = every option */
	public record DaysReset(List<String> dates, List<UUID> optionIds) {

		public DaysReset(List<String> dates) {
			this(dates, null);
		}

	}

	/** @param optionId the option the days are of (the first of the changed ones) */
	public record Days(UUID optionId, List<Day> days) {
	}

	/**
	 * One day of the public booking form.
	 * @param open the product is on, the day is on and no stop (brand included) hits it
	 * @param seatsLimit null = unlimited
	 * @param seatsTaken seats of the bookings of the day (cancelled ones not counted)
	 */
	public record FormDay(LocalDate date, boolean open, Integer seatsLimit, int seatsTaken, PriceChange rule,
			PriceChange override) {

		/** Null = unlimited. */
		public Integer seatsLeft() {
			return (this.seatsLimit == null) ? null : Math.max(0, this.seatsLimit - this.seatsTaken);
		}

		/** Enough seats left for {@code seats} (always, when unlimited). */
		public boolean hasSeats(int seats) {
			return this.seatsLimit == null || this.seatsLeft() >= seats;
		}

		public BigDecimal price(BigDecimal base) {
			return dayPrice(base, this.rule, this.override);
		}

	}

	/**
	 * @param open bookings can be made on this day
	 * @param stopped a Module 5 stop (all, category or product) closes it
	 * @param brandStopped a Module 5 stop for the booking's brand (form blocked, manual = warning)
	 * @param rule the Module 5 price rule (null = none)
	 * @param override the day override's price change (null = none)
	 * @param seatsLimit null = unlimited
	 */
	public record ProductDay(UUID productId, ProductRequest product, boolean open, boolean stopped,
			boolean brandStopped, Integer seatsLimit, PriceChange rule, PriceChange override) {

		/** The day price of a product price. */
		public BigDecimal price(BigDecimal base) {
			return dayPrice(base, this.rule, this.override);
		}

	}

}
