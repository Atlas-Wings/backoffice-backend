package ma.atlaswings.backoffice.configuration;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The booking form types (batch 5, section 5): fixed keys (transfer, circuit, day-trip), seeded by V47.
 * The owner edits the name, the short description and the on/off switch; no create or delete in v1.
 * A form turned off hides the categories that use it from the public form.
 */
@Service
public class BookingFormService {

	static final String TARGET = "BOOKING_FORM";

	static final int NAME_MAX = 40;

	static final int DESCRIPTION_MAX = 160;

	private static final String SELECT = """
			SELECT f.key, f.name, f.description, f.active, f.updated_at,
			       (SELECT count(*) FROM categories c WHERE c.booking_form_key = f.key) AS category_count
			FROM booking_forms f""";

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	public BookingFormService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/** Every form, in their fixed order, with how many categories use each. */
	@Transactional(readOnly = true)
	public List<BookingForm> list() {
		return this.jdbc.query(SELECT + " ORDER BY f.position, f.key", this::form);
	}

	/** @throws ApiException 404 booking_form_not_found */
	@Transactional(readOnly = true)
	public BookingForm get(String key) {
		return this.jdbc.query(SELECT + " WHERE f.key = ?", this::form, key)
			.stream()
			.findFirst()
			.orElseThrow(BookingFormService::notFound);
	}

	/** The keys, in order. */
	@Transactional(readOnly = true)
	public List<String> keys() {
		return this.jdbc.queryForList("SELECT key FROM booking_forms ORDER BY position, key", String.class);
	}

	/** The keys of the forms that are off. */
	@Transactional(readOnly = true)
	public Set<String> offKeys() {
		return new HashSet<>(this.jdbc.queryForList("SELECT key FROM booking_forms WHERE NOT active", String.class));
	}

	/**
	 * {name, description, active}: the full form (description may be empty); no other keys.
	 * @throws ApiException 400 invalid_booking_form, 404 booking_form_not_found
	 */
	@Transactional
	public BookingForm update(UUID actorId, String key, JsonNode body) {
		if (this.jdbc.queryForList("SELECT key FROM booking_forms WHERE key = ? FOR UPDATE", String.class, key)
			.isEmpty()) {
			throw notFound();
		}
		BookingForm before = get(key);
		List<String> reasons = new ArrayList<>();
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		for (String field : body.propertyNames()) {
			if (!List.of("name", "description", "active").contains(field)) {
				reasons.add(field + ": unknown field");
			}
		}
		JsonNode nameNode = body.get("name");
		String name = (nameNode != null && nameNode.isString()) ? nameNode.stringValue().strip().replaceAll("\\s+", " ")
				: "";
		if (name.isEmpty() || name.length() > NAME_MAX) {
			reasons.add("name: 1 to " + NAME_MAX + " characters");
		}
		JsonNode descriptionNode = body.get("description");
		String description = "";
		if (descriptionNode != null && !descriptionNode.isNull()) {
			if (!descriptionNode.isString()) {
				reasons.add("description: text, " + DESCRIPTION_MAX + " characters at most");
			}
			else {
				description = descriptionNode.stringValue().strip().replaceAll("\\s+", " ");
				if (description.length() > DESCRIPTION_MAX) {
					reasons.add("description: " + DESCRIPTION_MAX + " characters at most");
				}
			}
		}
		JsonNode activeNode = body.get("active");
		if (activeNode == null || !activeNode.isBoolean()) {
			reasons.add("active: true or false");
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		boolean active = activeNode.booleanValue();
		if (name.equals(before.name()) && description.equals(before.description()) && active == before.active()) {
			return before;
		}
		this.jdbc.update("""
				UPDATE booking_forms SET name = ?, description = ?, active = ?, updated_at = ?, updated_by = ?
				WHERE key = ?""", name, description, active, Timestamp.from(this.clock.instant()), actorId, key);
		this.auditLog.record(AuditAction.BOOKING_FORM_UPDATED, actorId, TARGET, key, values(before),
				values(get(key)));
		return get(key);
	}

	private static Map<String, Object> values(BookingForm form) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("key", form.key());
		values.put("name", form.name());
		values.put("description", form.description());
		values.put("active", form.active());
		return values;
	}

	private BookingForm form(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
		return new BookingForm(rs.getString("key"), rs.getString("name"), rs.getString("description"),
				rs.getBoolean("active"), rs.getLong("category_count"), rs.getTimestamp("updated_at").toInstant());
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_booking_form", "The booking form is not valid", reasons);
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "booking_form_not_found", "Booking form not found");
	}

	/** @param categoryCount categories that use it (on or off) */
	public record BookingForm(String key, String name, String description, boolean active, long categoryCount,
			Instant updatedAt) {
	}

}
