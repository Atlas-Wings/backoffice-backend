package ma.atlaswings.backoffice.promo;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Promo codes (batch 17, design/batch-17/promo-codes-contract.md): the back office's codes, and the rules a code
 * must pass on the forms. A use = a booking with the code that is not cancelled (counted, never stored).
 */
@Service
public class PromoService {

	static final Pattern CODE = Pattern.compile("[A-Z0-9-]{4,20}");

	static final List<String> APPLIES = List.of("all", "products", "categories", "none");

	static final List<String> STATUSES = List.of("active", "scheduled", "expired", "off");

	private static final String TARGET = "PROMO_CODE";

	private static final String GENERATE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

	private static final Map<String, String> SORTS = Map.of("code", "upper(x.code)", "-code", "upper(x.code) DESC",
			"uses", "x.uses, upper(x.code)", "-uses", "x.uses DESC, upper(x.code)", "validUntil",
			"x.valid_until NULLS LAST, upper(x.code)", "-validUntil", "x.valid_until DESC NULLS LAST, upper(x.code)",
			"createdAt", "x.created_at", "-createdAt", "x.created_at DESC");

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ZoneId zone;

	private final SecureRandom random = new SecureRandom();

	public PromoService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock, @Value("${app.time-zone}") String timeZone) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	// ---------------------------------------------------------------- shapes

	public record Ref(UUID id, String name) {
	}

	public record PromoCode(UUID id, String code, String type, BigDecimal value, String appliesTo, List<UUID> productIds,
			List<Ref> products, List<UUID> categoryIds, List<Ref> categories, boolean transfers, LocalDate validFrom,
			LocalDate validUntil, Integer maxUses, BigDecimal minTotal, boolean oncePerEmail, boolean active, int uses,
			String status, Instant createdAt, Instant updatedAt, Ref updatedBy) {
	}

	public record Body(String code, String type, BigDecimal value, String appliesTo, List<UUID> productIds,
			List<UUID> categoryIds, Boolean transfers, String validFrom, String validUntil, Integer maxUses,
			BigDecimal minTotal, Boolean oncePerEmail, Boolean active) {
	}

	public record Page(List<PromoCode> items, int page, int size, long totalItems, int totalPages,
			Map<String, Long> counts) {
	}

	/** A code that passed: the discount on this total. */
	public record Applied(UUID id, String code, String type, BigDecimal value, BigDecimal discount,
			BigDecimal totalBefore, BigDecimal newTotal) {
	}

	/** Why a code can't be used; min for minimum_not_reached. */
	public static final class Rejected extends RuntimeException {

		private final String reason;

		private final BigDecimal min;

		private final LocalDate validFrom;

		private final LocalDate validUntil;

		Rejected(String reason, BigDecimal min) {
			this(reason, min, null, null);
		}

		Rejected(String reason, BigDecimal min, LocalDate validFrom, LocalDate validUntil) {
			super(reason);
			this.reason = reason;
			this.min = min;
			this.validFrom = validFrom;
			this.validUntil = validUntil;
		}

		/** not_started: the first day. */
		public LocalDate validFrom() {
			return this.validFrom;
		}

		/** expired: the last day (null when it ran out of uses). */
		public LocalDate validUntil() {
			return this.validUntil;
		}

		public String reason() {
			return this.reason;
		}

		public BigDecimal min() {
			return this.min;
		}

	}

	// ---------------------------------------------------------------- the rules (forms, bookings)

	/**
	 * Checks a code for a trip and works out the discount. lock = true (saving a booking): the code's row is locked
	 * until the commit, so two bookings can't both take its last use.
	 * @param kind "booking" or "transfer"
	 * @param productId the booking form's product (null for a transfer)
	 * @param total the total before the promo (after any lower day price)
	 * @param email the customer's email, or null (once per email is then checked when the booking is saved)
	 * @throws Rejected unknown, inactive, not_started, expired, used_up, not_for_this_trip, minimum_not_reached,
	 * already_used
	 */
	public Applied evaluate(String code, String kind, UUID productId, BigDecimal total, String email, boolean lock) {
		String clean = (code != null) ? code.strip().toUpperCase(Locale.ROOT) : "";
		if (!CODE.matcher(clean).matches()) {
			throw new Rejected("unknown", null);
		}
		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"SELECT * FROM promo_codes WHERE upper(code) = ?" + (lock ? " FOR UPDATE" : ""), clean);
		if (rows.isEmpty()) {
			throw new Rejected("unknown", null);
		}
		Map<String, Object> p = rows.get(0);
		UUID id = (UUID) p.get("id");
		LocalDate today = today();
		if (!Boolean.TRUE.equals(p.get("active"))) {
			throw new Rejected("inactive", null);
		}
		LocalDate from = date(p.get("valid_from"));
		LocalDate until = date(p.get("valid_until"));
		if (from != null && from.isAfter(today)) {
			throw new Rejected("not_started", null, from, null);
		}
		if (until != null && until.isBefore(today)) {
			throw new Rejected("expired", null, null, until);
		}
		Integer max = (Integer) p.get("max_uses");
		if (max != null && uses(id) >= max) {
			throw new Rejected("used_up", null);
		}
		if (!forTrip(p, kind, productId)) {
			throw new Rejected("not_for_this_trip", null);
		}
		BigDecimal min = (BigDecimal) p.get("min_total");
		BigDecimal before = (total != null) ? total.setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
		if (min != null && before.compareTo(min) < 0) {
			throw new Rejected("minimum_not_reached", min.setScale(2, RoundingMode.HALF_UP));
		}
		if (Boolean.TRUE.equals(p.get("once_per_email")) && email != null && !email.isBlank()) {
			Integer used = this.jdbc.queryForObject("""
					SELECT count(*) FROM bookings WHERE promo_code_id = ? AND lower(customer_email) = lower(?)
					  AND status <> 'CANCELLED'""", Integer.class, id, email.strip());
			if (used != null && used > 0) {
				throw new Rejected("already_used", null);
			}
		}
		String type = (String) p.get("type");
		BigDecimal value = (BigDecimal) p.get("value");
		BigDecimal discount = discount(type, value, before);
		return new Applied(id, (String) p.get("code"), type, value.stripTrailingZeros(), discount, before,
				before.subtract(discount));
	}

	/** percent: of the total (cents half up); fixed: the amount, at most the total. */
	public static BigDecimal discount(String type, BigDecimal value, BigDecimal total) {
		BigDecimal d = "percent".equals(type)
				? total.multiply(value).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
				: value.setScale(2, RoundingMode.HALF_UP);
		return d.min(total).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
	}

	private boolean forTrip(Map<String, Object> p, String kind, UUID productId) {
		if ("transfer".equals(kind)) {
			return Boolean.TRUE.equals(p.get("transfers"));
		}
		String applies = (String) p.get("applies_to");
		if ("all".equals(applies)) {
			return productId != null;
		}
		if (productId == null) {
			return false;
		}
		if ("products".equals(applies)) {
			return uuids(p.get("product_ids")).contains(productId);
		}
		if ("categories".equals(applies)) {
			List<UUID> categories = uuids(p.get("category_ids"));
			// The product's category or any of its parents.
			List<UUID> path = this.jdbc.queryForList("""
					WITH RECURSIVE path AS (SELECT c.id, c.parent_id, 0 AS depth FROM categories c
					                        JOIN products p ON p.category_id = c.id WHERE p.id = ?
					  UNION ALL SELECT c.id, c.parent_id, path.depth + 1 FROM categories c
					  JOIN path ON c.id = path.parent_id WHERE path.depth < 20)
					SELECT id FROM path""", UUID.class, productId);
			return path.stream().anyMatch(categories::contains);
		}
		return false;
	}

	/** Bookings with the code that are not cancelled. */
	int uses(UUID id) {
		Integer n = this.jdbc.queryForObject(
				"SELECT count(*) FROM bookings WHERE promo_code_id = ? AND status <> 'CANCELLED'", Integer.class, id);
		return (n != null) ? n : 0;
	}

	// ---------------------------------------------------------------- the back office

	@Transactional(readOnly = true)
	public Page list(String search, String status, String appliesTo, int page, int size, String sort) {
		int pageSize = (size < 1 || size > 100) ? 20 : size;
		int pageNo = Math.max(0, page);
		List<String> reasons = new ArrayList<>();
		List<String> statuses = values(status, STATUSES, "status", reasons);
		List<String> applies = values(appliesTo, List.of("all", "products", "categories", "none", "transfers"),
				"appliesTo", reasons);
		String order = SORTS.get((sort != null && !sort.isBlank()) ? sort.strip() : "code");
		if (order == null) {
			reasons.add("sort: one of " + String.join(", ", SORTS.keySet().stream().sorted().toList()));
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_filter", "The filters are not valid", reasons);
		}
		StringBuilder where = new StringBuilder(" WHERE true");
		List<Object> args = new ArrayList<>();
		args.add(Date.valueOf(today()));
		args.add(Date.valueOf(today()));
		if (search != null && !search.isBlank()) {
			where.append(" AND upper(x.code) LIKE ?");
			args.add("%" + search.strip().toUpperCase(Locale.ROOT).replace("%", "").replace("_", "") + "%");
		}
		if (!applies.isEmpty()) {
			List<String> parts = new ArrayList<>();
			for (String a : applies) {
				if ("transfers".equals(a)) {
					parts.add("x.transfers");
				}
				else {
					parts.add("x.applies_to = ?");
					args.add(a);
				}
			}
			where.append(" AND (").append(String.join(" OR ", parts)).append(")");
		}
		List<Object> countArgs = new ArrayList<>(args);
		Map<String, Long> counts = new LinkedHashMap<>();
		counts.put("all", 0L);
		STATUSES.forEach((s) -> counts.put(s, 0L));
		this.jdbc.query(WITH + "SELECT x.status, count(*) AS n FROM x" + where + " GROUP BY x.status", (rs) -> {
			counts.put(rs.getString("status"), rs.getLong("n"));
			counts.merge("all", rs.getLong("n"), Long::sum);
		}, countArgs.toArray());
		if (!statuses.isEmpty()) {
			where.append(" AND x.status IN (").append(String.join(", ", statuses.stream().map((s) -> "?").toList()))
				.append(")");
			args.addAll(statuses);
		}
		Long total = this.jdbc.queryForObject(WITH + "SELECT count(*) FROM x" + where, Long.class, args.toArray());
		List<Object> pageArgs = new ArrayList<>(args);
		pageArgs.add(pageSize);
		pageArgs.add((long) pageNo * pageSize);
		List<PromoCode> items = this.jdbc.queryForList(WITH + "SELECT x.* FROM x" + where + " ORDER BY " + order
				+ " LIMIT ? OFFSET ?", pageArgs.toArray()).stream().map(this::view).toList();
		long totalItems = (total != null) ? total : 0;
		return new Page(items, pageNo, pageSize, totalItems, (int) ((totalItems + pageSize - 1) / pageSize), counts);
	}

	/** Every code with its uses and status (params: today, today). */
	private static final String WITH = """
			WITH x AS (
			  SELECT p.*, u.display_name AS updated_by_name, coalesce(c.uses, 0) AS uses,
			         CASE WHEN NOT p.active THEN 'off'
			              WHEN p.valid_until < ? OR (p.max_uses IS NOT NULL AND coalesce(c.uses, 0) >= p.max_uses)
			                THEN 'expired'
			              WHEN p.valid_from > ? THEN 'scheduled'
			              ELSE 'active' END AS status
			  FROM promo_codes p
			  LEFT JOIN users u ON u.id = p.updated_by
			  LEFT JOIN (SELECT promo_code_id, count(*) AS uses FROM bookings
			             WHERE promo_code_id IS NOT NULL AND status <> 'CANCELLED' GROUP BY promo_code_id) c
			    ON c.promo_code_id = p.id)
			""";

	/** @throws ApiException 404 promo_not_found */
	@Transactional(readOnly = true)
	public PromoCode get(UUID id) {
		List<Map<String, Object>> rows = this.jdbc.queryForList(WITH + "SELECT x.* FROM x WHERE x.id = ?",
				Date.valueOf(today()), Date.valueOf(today()), id);
		if (rows.isEmpty()) {
			throw notFound();
		}
		return view(rows.get(0));
	}

	/** @throws ApiException 400 invalid_promo {reasons} */
	@Transactional
	public PromoCode create(UUID actorId, Body body) {
		Clean c = clean(body, null);
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.update("""
				INSERT INTO promo_codes (id, code, type, value, applies_to, product_ids, category_ids, transfers,
				                         valid_from, valid_until, max_uses, min_total, once_per_email, active, created_at,
				                         updated_at, updated_by)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, c.code, c.type, c.value, c.appliesTo,
				c.productIds.toArray(new UUID[0]), c.categoryIds.toArray(new UUID[0]), c.transfers, date(c.validFrom),
				date(c.validUntil), c.maxUses, c.minTotal, c.oncePerEmail, c.active, now, now, actorId);
		PromoCode created = get(id);
		this.auditLog.record(AuditAction.PROMO_CODE_CREATED, actorId, TARGET, id, null, trace(created));
		return created;
	}

	/** @throws ApiException 400 invalid_promo, 404 promo_not_found */
	@Transactional
	public PromoCode update(UUID actorId, UUID id, Body body) {
		PromoCode before = get(id);
		Clean c = clean(body, id);
		this.jdbc.update("""
				UPDATE promo_codes SET code = ?, type = ?, value = ?, applies_to = ?, product_ids = ?, category_ids = ?,
				       transfers = ?, valid_from = ?, valid_until = ?, max_uses = ?, min_total = ?, once_per_email = ?,
				       active = ?, updated_at = ?, updated_by = ?
				WHERE id = ?""", c.code, c.type, c.value, c.appliesTo, c.productIds.toArray(new UUID[0]),
				c.categoryIds.toArray(new UUID[0]), c.transfers, date(c.validFrom), date(c.validUntil), c.maxUses,
				c.minTotal, c.oncePerEmail, c.active, Timestamp.from(this.clock.instant()), actorId, id);
		PromoCode after = get(id);
		this.auditLog.record(AuditAction.PROMO_CODE_UPDATED, actorId, TARGET, id, trace(before), trace(after));
		return after;
	}

	/** On or off (the row menu). @throws ApiException 404 */
	@Transactional
	public PromoCode setActive(UUID actorId, UUID id, Boolean active) {
		PromoCode before = get(id);
		if (active == null) {
			throw ApiException.badRequest("invalid_promo", "Some fields need a fix", List.of("active: true or false"));
		}
		this.jdbc.update("UPDATE promo_codes SET active = ?, updated_at = ?, updated_by = ? WHERE id = ?", active,
				Timestamp.from(this.clock.instant()), actorId, id);
		this.auditLog.record(active ? AuditAction.PROMO_CODE_ACTIVATED : AuditAction.PROMO_CODE_DEACTIVATED, actorId,
				TARGET, id, null, Map.of("code", before.code()));
		return get(id);
	}

	/** A code that was used (any booking, cancelled too) can't be deleted: 409 promo_used. @throws ApiException 404 */
	@Transactional
	public void delete(UUID actorId, UUID id) {
		PromoCode before = get(id);
		Integer used = this.jdbc.queryForObject(
				"SELECT count(*) FROM bookings WHERE promo_code_id = ? OR promo ->> 'promoCodeId' = ?::text", Integer.class,
				id, id);
		if (used != null && used > 0) {
			throw new ApiException(HttpStatus.CONFLICT, "promo_used",
					"This code is on bookings. Turn it off instead.");
		}
		this.jdbc.update("DELETE FROM promo_codes WHERE id = ?", id);
		this.auditLog.record(AuditAction.PROMO_CODE_DELETED, actorId, TARGET, id, trace(before), null);
	}

	/** A free code like "K7Q2-MX4P" (not saved). */
	public String generate() {
		for (int attempt = 0; attempt < 20; attempt++) {
			StringBuilder code = new StringBuilder();
			for (int i = 0; i < 8; i++) {
				if (i == 4) {
					code.append('-');
				}
				code.append(GENERATE_LETTERS.charAt(this.random.nextInt(GENERATE_LETTERS.length())));
			}
			Integer n = this.jdbc.queryForObject("SELECT count(*) FROM promo_codes WHERE upper(code) = ?", Integer.class,
					code.toString());
			if (n == null || n == 0) {
				return code.toString();
			}
		}
		throw new IllegalStateException("No free promo code");
	}

	// ---------------------------------------------------------------- helpers

	private record Clean(String code, String type, BigDecimal value, String appliesTo, List<UUID> productIds,
			List<UUID> categoryIds, boolean transfers, LocalDate validFrom, LocalDate validUntil, Integer maxUses,
			BigDecimal minTotal, boolean oncePerEmail, boolean active) {
	}

	private Clean clean(Body b, UUID self) {
		if (b == null) {
			throw ApiException.badRequest("invalid_promo", "Some fields need a fix", List.of("body: required"));
		}
		List<String> reasons = new ArrayList<>();
		String code = (b.code() != null) ? b.code().strip().toUpperCase(Locale.ROOT) : "";
		if (!CODE.matcher(code).matches()) {
			reasons.add("code: letters, numbers and -, 4 to 20");
		}
		else {
			Integer taken = this.jdbc.queryForObject("""
					SELECT count(*) FROM promo_codes WHERE upper(code) = ? AND (?::uuid IS NULL OR id <> ?::uuid)""",
					Integer.class, code, self, self);
			if (taken != null && taken > 0) {
				reasons.add("code: already used");
			}
		}
		String type = (b.type() != null) ? b.type().strip().toLowerCase(Locale.ROOT) : "";
		BigDecimal value = b.value();
		if (!"percent".equals(type) && !"fixed".equals(type)) {
			reasons.add("type: percent or fixed");
		}
		else if ("percent".equals(type) && (value == null || value.compareTo(BigDecimal.ONE) < 0
				|| value.compareTo(BigDecimal.valueOf(100)) > 0 || value.stripTrailingZeros().scale() > 2)) {
			reasons.add("value: 1 to 100 %");
		}
		else if ("fixed".equals(type) && (value == null || value.signum() <= 0
				|| value.compareTo(BigDecimal.valueOf(100_000)) > 0 || value.stripTrailingZeros().scale() > 2)) {
			reasons.add("value: more than 0 €, 2 decimals at most");
		}
		String applies = (b.appliesTo() != null) ? b.appliesTo().strip() : "";
		boolean transfers = Boolean.TRUE.equals(b.transfers());
		List<UUID> products = (b.productIds() != null) ? b.productIds().stream().distinct().toList() : List.of();
		List<UUID> categories = (b.categoryIds() != null) ? b.categoryIds().stream().distinct().toList() : List.of();
		if (!APPLIES.contains(applies)) {
			reasons.add("appliesTo: all, products, categories or none");
		}
		else if ("products".equals(applies)) {
			categories = List.of();
			if (products.isEmpty()) {
				reasons.add("productIds: choose at least one product");
			}
			else if (count("SELECT count(*) FROM products WHERE id = ANY (?) AND type = 'DAY_TRIP'", products) != products.size()) {
				reasons.add("productIds: a product does not exist");
			}
		}
		else if ("categories".equals(applies)) {
			products = List.of();
			if (categories.isEmpty()) {
				reasons.add("categoryIds: choose at least one category");
			}
			else if (count("SELECT count(*) FROM categories WHERE id = ANY (?)", categories) != categories.size()) {
				reasons.add("categoryIds: a category does not exist");
			}
		}
		else {
			products = List.of();
			categories = List.of();
			if ("none".equals(applies) && !transfers) {
				reasons.add("transfers: choose the transfer form when appliesTo is none");
			}
		}
		LocalDate from = parse(b.validFrom(), "validFrom", reasons);
		LocalDate until = parse(b.validUntil(), "validUntil", reasons);
		if (from != null && until != null && until.isBefore(from)) {
			reasons.add("validUntil: on or after validFrom");
		}
		if (b.maxUses() != null && b.maxUses() < 1) {
			reasons.add("maxUses: 1 or more");
		}
		if (b.minTotal() != null && (b.minTotal().signum() < 0 || b.minTotal().stripTrailingZeros().scale() > 2)) {
			reasons.add("minTotal: 0 or more, 2 decimals at most");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_promo", "Some fields need a fix", reasons);
		}
		return new Clean(code, type, value.setScale(2, RoundingMode.HALF_UP), applies, products, categories, transfers,
				from, until, b.maxUses(), (b.minTotal() != null) ? b.minTotal().setScale(2, RoundingMode.HALF_UP) : null,
				Boolean.TRUE.equals(b.oncePerEmail()), !Boolean.FALSE.equals(b.active()));
	}

	private int count(String sql, List<UUID> ids) {
		Integer n = this.jdbc.queryForObject(sql, Integer.class, (Object) ids.toArray(new UUID[0]));
		return (n != null) ? n : 0;
	}

	private static LocalDate parse(String text, String field, List<String> reasons) {
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			return LocalDate.parse(text.strip());
		}
		catch (DateTimeParseException ex) {
			reasons.add(field + ": a date like 2027-01-31");
			return null;
		}
	}

	private static List<String> values(String param, List<String> allowed, String field, List<String> reasons) {
		List<String> out = new ArrayList<>();
		if (param == null || param.isBlank()) {
			return out;
		}
		for (String v : param.split(",")) {
			String s = v.strip();
			if (s.isEmpty()) {
				continue;
			}
			if (!allowed.contains(s)) {
				reasons.add(field + ": " + String.join(", ", allowed));
			}
			else {
				out.add(s);
			}
		}
		return out;
	}

	private PromoCode view(Map<String, Object> r) {
		List<UUID> products = uuids(r.get("product_ids"));
		List<UUID> categories = uuids(r.get("category_ids"));
		UUID by = (UUID) r.get("updated_by");
		Number uses = (Number) r.get("uses");
		return new PromoCode((UUID) r.get("id"), (String) r.get("code"), (String) r.get("type"),
				((BigDecimal) r.get("value")).stripTrailingZeros(), (String) r.get("applies_to"), products,
				names("products", products), categories, names("categories", categories),
				Boolean.TRUE.equals(r.get("transfers")), date(r.get("valid_from")), date(r.get("valid_until")),
				(Integer) r.get("max_uses"), (BigDecimal) r.get("min_total"), Boolean.TRUE.equals(r.get("once_per_email")),
				Boolean.TRUE.equals(r.get("active")), (uses != null) ? uses.intValue() : 0, (String) r.get("status"),
				((Timestamp) r.get("created_at")).toInstant(), ((Timestamp) r.get("updated_at")).toInstant(),
				(by != null) ? new Ref(by, (String) r.get("updated_by_name")) : null);
	}

	private List<Ref> names(String table, List<UUID> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		Map<UUID, String> found = new LinkedHashMap<>();
		this.jdbc.query("SELECT id, name FROM " + table + " WHERE id = ANY (?)",
				(rs) -> {
					found.put(rs.getObject("id", UUID.class), rs.getString("name"));
				}, (Object) ids.toArray(new UUID[0]));
		return ids.stream().filter(found::containsKey).map((id) -> new Ref(id, found.get(id))).toList();
	}

	private static Map<String, Object> trace(PromoCode p) {
		Map<String, Object> t = new LinkedHashMap<>();
		t.put("code", p.code());
		t.put("type", p.type());
		t.put("value", p.value().toPlainString());
		t.put("appliesTo", p.appliesTo());
		t.put("transfers", p.transfers());
		t.put("validFrom", (p.validFrom() != null) ? p.validFrom().toString() : null);
		t.put("validUntil", (p.validUntil() != null) ? p.validUntil().toString() : null);
		t.put("maxUses", p.maxUses());
		t.put("minTotal", (p.minTotal() != null) ? p.minTotal().toPlainString() : null);
		t.put("oncePerEmail", p.oncePerEmail());
		t.put("active", p.active());
		return t;
	}

	@SuppressWarnings("unchecked")
	private static List<UUID> uuids(Object array) {
		List<UUID> ids = new ArrayList<>();
		try {
			if (array instanceof java.sql.Array sql) {
				for (Object o : (Object[]) sql.getArray()) {
					ids.add((UUID) o);
				}
			}
			else if (array instanceof Object[] values) {
				for (Object o : values) {
					ids.add((UUID) o);
				}
			}
		}
		catch (java.sql.SQLException ex) {
			throw new IllegalStateException(ex);
		}
		return ids;
	}

	private static LocalDate date(Object value) {
		return (value instanceof Date d) ? d.toLocalDate() : null;
	}

	private static Date date(LocalDate value) {
		return (value != null) ? Date.valueOf(value) : null;
	}

	LocalDate today() {
		return LocalDate.now(this.clock.withZone(this.zone));
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "promo_not_found", "Promo code not found");
	}

	static Set<String> statuses() {
		return Set.copyOf(STATUSES);
	}

}
