package ma.atlaswings.backoffice.publicform;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.booking.BookingResponse;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.ProductCatalog;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batch 21 (design/batch-21/unfinished-bookings-contract.md): the booking form's unfinished bookings ("leads"). The
 * form saves one after step 2 and updates it during step 3; the request marks it CONVERTED. Staff list, mark and
 * delete them; they stay until deleted.
 */
@Component
public class BookingLeads {

	/** The statuses staff may set (CONVERTED is set by the booking request only). */
	public static final List<String> STAFF_STATUSES = List.of("NEW", "CONTACTED", "NOT_CONTACTING");

	static final String CONVERTED = "CONVERTED";

	/** At most this many ids in one bulk delete. */
	public static final int BULK_MAX = 200;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String TARGET = "BOOKING_LEAD";

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final AuditLog auditLog;

	private final SecureRandom random = new SecureRandom();

	public BookingLeads(JdbcTemplate jdbc, Clock clock, AuditLog auditLog) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.auditLog = auditLog;
	}

	// ---------------------------------------------------------------- the form side

	/** A lead as stored (the form side). */
	record Lead(UUID id, String token, UUID brandId, UUID productId, UUID optionId, LocalDate date, String time,
			Map<String, Integer> tickets, Map<String, Object> choices, BigDecimal estimatedTotal, String fullName,
			String email, String phone, String language, int lastStep, String status, String visitor) {
	}

	/** What a create or an update writes (values already checked). */
	record Values(UUID brandId, UUID productId, UUID optionId, String optionName, LocalDate date, String time,
			Map<String, Integer> tickets, Map<String, Object> choices, BigDecimal estimatedTotal, String fullName,
			String email, String phone, String language, int lastStep) {
	}

	Lead find(String token) {
		if (token == null || token.isBlank() || token.length() > 64) {
			return null;
		}
		List<Lead> found = this.jdbc.query("SELECT * FROM booking_leads WHERE token = ?", (rs, n) -> new Lead(
				rs.getObject("id", UUID.class), rs.getString("token"), rs.getObject("brand_id", UUID.class),
				rs.getObject("product_id", UUID.class), rs.getObject("option_id", UUID.class),
				rs.getDate("trip_date").toLocalDate(), rs.getString("start_time"),
				JSON.readValue(rs.getString("tickets"), new TypeReference<Map<String, Integer>>() {
				}), (rs.getString("choices") != null)
						? JSON.readValue(rs.getString("choices"), new TypeReference<Map<String, Object>>() {
						}) : Map.of(),
				rs.getBigDecimal("estimated_total"), rs.getString("full_name"), rs.getString("email"),
				rs.getString("phone"), rs.getString("language"), rs.getInt("last_step"), rs.getString("status"),
				rs.getString("visitor")), token.strip());
		return found.isEmpty() ? null : found.get(0);
	}

	/** The visitor's open lead (not converted) for this product and day, newest first. */
	Lead openFor(String visitor, UUID productId, LocalDate date) {
		List<String> tokens = this.jdbc.queryForList("""
				SELECT token FROM booking_leads WHERE visitor = ? AND product_id = ? AND trip_date = ? AND status <> 'CONVERTED'
				ORDER BY updated_at DESC LIMIT 1""", String.class, visitor, productId, java.sql.Date.valueOf(date));
		return tokens.isEmpty() ? null : find(tokens.get(0));
	}

	/** @return the new lead's token */
	String create(Values v, String visitor) {
		byte[] bytes = new byte[24];
		this.random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.update("""
				INSERT INTO booking_leads (id, token, brand_id, product_id, option_id, option_name, trip_date, start_time,
				       tickets, choices, estimated_total, full_name, email, phone, language, last_step, status, visitor,
				       created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, 'NEW', ?, ?, ?)""", UUID.randomUUID(),
				token, v.brandId(), v.productId(), v.optionId(), v.optionName(), java.sql.Date.valueOf(v.date()), v.time(),
				JSON.writeValueAsString(v.tickets()), JSON.writeValueAsString(v.choices()), v.estimatedTotal(),
				v.fullName(), v.email(), v.phone(), v.language(), v.lastStep(), visitor, now, now);
		return token;
	}

	/** Writes every value (the caller merged what was sent with what was stored). */
	void update(UUID id, Values v) {
		this.jdbc.update("""
				UPDATE booking_leads SET brand_id = ?, product_id = ?, option_id = ?, option_name = ?, trip_date = ?,
				       start_time = ?, tickets = ?::jsonb, choices = ?::jsonb, estimated_total = ?, full_name = ?, email = ?,
				       phone = ?, language = ?, last_step = ?, updated_at = ?
				WHERE id = ? AND status <> 'CONVERTED'""", v.brandId(), v.productId(), v.optionId(), v.optionName(),
				java.sql.Date.valueOf(v.date()), v.time(), JSON.writeValueAsString(v.tickets()),
				JSON.writeValueAsString(v.choices()), v.estimatedTotal(), v.fullName(), v.email(), v.phone(), v.language(),
				v.lastStep(), Timestamp.from(this.clock.instant()), id);
	}

	/** The booking request was saved: the lead is done (an unknown or bad token: nothing). */
	void convert(String token, UUID bookingId) {
		if (token == null || token.isBlank() || token.length() > 64) {
			return;
		}
		this.jdbc.update("""
				UPDATE booking_leads SET previous_status = status, status = 'CONVERTED', booking_id = ?, updated_at = ?
				WHERE token = ? AND status <> 'CONVERTED'""", bookingId, Timestamp.from(this.clock.instant()),
				token.strip());
	}

	// ---------------------------------------------------------------- the staff side

	/** One row of the "Unfinished bookings" table. */
	public record Row(UUID id, Instant createdAt, Instant updatedAt, BookingResponse.Ref product, UUID optionId,
			String optionName, LocalDate date, String time, List<BookingResponse.PeopleCount> people, int peopleCount,
			JsonNode choices, BigDecimal estimatedTotal, String currency, String fullName, String email, String phone,
			String language, int lastStep, String status, BookingResponse.Ref updatedBy, UUID bookingId) {
	}

	/** @param counts NEW, CONTACTED and NOT_CONTACTING (not filtered by status) */
	public record Page(List<Row> items, int page, int size, long totalItems, int totalPages,
			Map<String, Long> counts) {
	}

	/**
	 * The table. status left out = everything but CONVERTED; hasContact true = an email or a phone, false = none;
	 * search = name, email, phone or product. Newest change first.
	 * @throws ApiException 400 invalid_filter
	 */
	@Transactional(readOnly = true)
	public Page list(String status, Boolean hasContact, String search, Integer page, Integer size) {
		int p = (page != null && page >= 0) ? page : 0;
		int s = (size != null && size >= 1 && size <= 100) ? size : 25;
		StringBuilder where = new StringBuilder(" WHERE 1 = 1");
		List<Object> args = new ArrayList<>();
		if (hasContact != null) {
			where.append(hasContact ? " AND (l.email IS NOT NULL OR l.phone IS NOT NULL)"
					: " AND l.email IS NULL AND l.phone IS NULL");
		}
		if (search != null && !search.isBlank()) {
			String like = "%" + search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
				.replace("_", "\\_") + "%";
			where.append(" AND (lower(coalesce(l.full_name, '')) LIKE ? OR lower(coalesce(l.email, '')) LIKE ?"
					+ " OR coalesce(l.phone, '') LIKE ? OR lower(coalesce(p.name, '')) LIKE ?)");
			args.add(like);
			args.add(like);
			args.add(like);
			args.add(like);
		}
		Map<String, Long> counts = new LinkedHashMap<>();
		STAFF_STATUSES.forEach((key) -> counts.put(key, 0L));
		this.jdbc.query("SELECT l.status, count(*) AS c FROM booking_leads l LEFT JOIN products p ON p.id = l.product_id"
				+ where + " GROUP BY l.status", (org.springframework.jdbc.core.RowCallbackHandler) (rs) -> {
					if (counts.containsKey(rs.getString("status"))) {
						counts.put(rs.getString("status"), rs.getLong("c"));
					}
				}, args.toArray());
		if (status == null || status.isBlank()) {
			where.append(" AND l.status <> 'CONVERTED'");
		}
		else {
			String value = status.strip().toUpperCase(Locale.ROOT);
			if (!STAFF_STATUSES.contains(value) && !CONVERTED.equals(value)) {
				throw ApiException.badRequest("invalid_filter", "Unknown status",
						List.of("status: NEW, CONTACTED, NOT_CONTACTING or CONVERTED"));
			}
			where.append(" AND l.status = ?");
			args.add(value);
		}
		Long total = this.jdbc.queryForObject(
				"SELECT count(*) FROM booking_leads l LEFT JOIN products p ON p.id = l.product_id" + where, Long.class,
				args.toArray());
		List<Object> pageArgs = new ArrayList<>(args);
		pageArgs.add(s);
		pageArgs.add((long) p * s);
		List<Row> rows = this.jdbc.query(SELECT + where + " ORDER BY l.updated_at DESC, l.id LIMIT ? OFFSET ?",
				(rs, n) -> row(rs), pageArgs.toArray());
		long totalItems = (total != null) ? total : 0;
		return new Page(rows, p, s, totalItems, (int) ((totalItems + s - 1) / s), counts);
	}

	/**
	 * Staff mark a lead (NEW, CONTACTED, NOT_CONTACTING).
	 * @throws ApiException 400 invalid_lead, 404 lead_not_found
	 */
	@Transactional
	public Row setStatus(UUID actorId, UUID id, String status) {
		String value = (status != null) ? status.strip().toUpperCase(Locale.ROOT) : null;
		if (value == null || !STAFF_STATUSES.contains(value)) {
			throw ApiException.badRequest("invalid_lead", "Unknown status",
					List.of("status: NEW, CONTACTED or NOT_CONTACTING"));
		}
		int changed = this.jdbc.update("UPDATE booking_leads SET status = ?, updated_at = ?, updated_by = ? WHERE id = ?",
				value, Timestamp.from(this.clock.instant()), actorId, id);
		if (changed == 0) {
			throw notFound();
		}
		return this.jdbc.query(SELECT + " WHERE l.id = ?", (rs, n) -> row(rs), id).get(0);
	}

	/** @throws ApiException 404 lead_not_found */
	@Transactional
	public void delete(UUID actorId, UUID id) {
		if (this.jdbc.update("DELETE FROM booking_leads WHERE id = ?", id) == 0) {
			throw notFound();
		}
		this.auditLog.record(AuditAction.LEADS_DELETED, actorId, TARGET, id, null, Map.of("count", 1));
	}

	/**
	 * Bulk delete: 1 to 200 ids; unknown ones are skipped.
	 * @return how many were deleted
	 * @throws ApiException 400 invalid_lead
	 */
	@Transactional
	public int deleteMany(UUID actorId, List<UUID> ids) {
		if (ids == null || ids.isEmpty() || ids.size() > BULK_MAX || ids.contains(null)) {
			throw ApiException.badRequest("invalid_lead", "Give the leads to delete",
					List.of("ids: 1 to " + BULK_MAX + " lead ids"));
		}
		int deleted = 0;
		for (UUID id : ids.stream().distinct().toList()) {
			deleted += this.jdbc.update("DELETE FROM booking_leads WHERE id = ?", id);
		}
		this.auditLog.record(AuditAction.LEADS_DELETED, actorId, TARGET, null, null, Map.of("count", deleted));
		return deleted;
	}

	private static final String SELECT = """
			SELECT l.*, p.name AS product_name, u.display_name AS updated_by_name
			FROM booking_leads l LEFT JOIN products p ON p.id = l.product_id LEFT JOIN users u ON u.id = l.updated_by""";

	private static Row row(java.sql.ResultSet rs) throws java.sql.SQLException {
		Map<String, Integer> tickets = JSON.readValue(rs.getString("tickets"),
				new TypeReference<Map<String, Integer>>() {
				});
		List<BookingResponse.PeopleCount> people = new ArrayList<>();
		int count = 0;
		for (Map.Entry<String, Integer> t : tickets.entrySet()) {
			String label = ProductCatalog.anyPeopleType(t.getKey())
				.map(ProductCatalog.PeopleTypeDef::label)
				.orElse(t.getKey());
			people.add(new BookingResponse.PeopleCount(t.getKey(), label, t.getValue()));
			count += t.getValue();
		}
		UUID productId = rs.getObject("product_id", UUID.class);
		UUID updatedBy = rs.getObject("updated_by", UUID.class);
		return new Row(rs.getObject("id", UUID.class), rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant(), new BookingResponse.Ref(productId, rs.getString("product_name")),
				rs.getObject("option_id", UUID.class), rs.getString("option_name"), rs.getDate("trip_date").toLocalDate(),
				rs.getString("start_time"), people, count,
				(rs.getString("choices") != null) ? JSON.readTree(rs.getString("choices")) : null,
				rs.getBigDecimal("estimated_total"), "EUR", rs.getString("full_name"), rs.getString("email"),
				rs.getString("phone"), rs.getString("language"), rs.getInt("last_step"), rs.getString("status"),
				(updatedBy != null) ? new BookingResponse.Ref(updatedBy, rs.getString("updated_by_name")) : null,
				rs.getObject("booking_id", UUID.class));
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "lead_not_found", "Lead not found");
	}

}
