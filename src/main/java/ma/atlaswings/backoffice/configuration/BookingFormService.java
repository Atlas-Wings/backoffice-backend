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
 * The booking forms (batch 9): a real table, seeded with booking and transfer (V50). Each has a key (fixed after
 * create), a name, a short description, the URL of the site that serves it and an on/off switch. A form turned
 * off hides the categories that use it from the public form; a form in use can't be deleted.
 */
@Service
public class BookingFormService {

	static final String TARGET = "BOOKING_FORM";

	static final int NAME_MAX = 40;

	static final int DESCRIPTION_MAX = 160;

	static final int URL_MAX = 200;

	private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("[a-z0-9-]{2,30}");

	private static final String SELECT = """
			SELECT f.key, f.name, f.description, f.url, f.active, f.updated_at,
			       (SELECT count(*) FROM categories c WHERE c.booking_form_key = f.key) AS category_count
			FROM booking_forms f""";

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.transfer.TransferSettingsService> transferSettings;

	public BookingFormService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.transfer.TransferSettingsService> transferSettings) {
		this.transferSettings = transferSettings;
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
	 * {key, name, description?, url, active?}: a new form (batch 9), last in the list, on by default.
	 * @throws ApiException 400 invalid_booking_form, 409 booking_form_key_taken
	 */
	@Transactional
	public BookingForm create(UUID actorId, JsonNode body) {
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		List<String> reasons = new ArrayList<>();
		JsonNode keyNode = body.get("key");
		String key = (keyNode != null && keyNode.isString()) ? keyNode.stringValue().strip() : "";
		if (!KEY.matcher(key).matches()) {
			reasons.add("key: 2 to 30 small letters, digits or -");
		}
		Fields fields = fields(body, true, List.of("key", "name", "description", "url", "active"), reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		if (!this.jdbc.queryForList("SELECT key FROM booking_forms WHERE key = ?", String.class, key).isEmpty()) {
			throw new ApiException(HttpStatus.CONFLICT, "booking_form_key_taken", "A form with this key already exists");
		}
		Integer last = this.jdbc.queryForObject("SELECT coalesce(max(position), 0) FROM booking_forms", Integer.class);
		this.jdbc.update("""
				INSERT INTO booking_forms (key, name, description, url, active, position, updated_at, updated_by)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", key, fields.name(), fields.description(), fields.url(),
				(fields.active() != null) ? fields.active() : true, last + 1, Timestamp.from(this.clock.instant()),
				actorId);
		BookingForm created = get(key);
		this.auditLog.record(AuditAction.BOOKING_FORM_CREATED, actorId, TARGET, key, null, values(created));
		return created;
	}

	/** {active} only. @throws ApiException 400 invalid_booking_form, 404 booking_form_not_found */
	@Transactional
	public BookingForm setActive(UUID actorId, String key, JsonNode body) {
		JsonNode active = (body != null && body.isObject()) ? body.get("active") : null;
		if (active == null || !active.isBoolean() || body.size() != 1) {
			throw invalid(List.of("active: true or false (and nothing else)"));
		}
		BookingForm before = lock(key);
		if (!before.active() && active.booleanValue()) {
			requireCanTurnOn(key);
		}
		if (before.active() != active.booleanValue()) {
			this.jdbc.update("UPDATE booking_forms SET active = ?, updated_at = ?, updated_by = ? WHERE key = ?",
					active.booleanValue(), Timestamp.from(this.clock.instant()), actorId, key);
			this.auditLog.record(active.booleanValue() ? AuditAction.BOOKING_FORM_ACTIVATED
					: AuditAction.BOOKING_FORM_DEACTIVATED, actorId, TARGET, key, java.util.Map.of("active", before.active()),
					java.util.Map.of("active", active.booleanValue()));
		}
		return get(key);
	}

	/** Only when no category uses it. @throws ApiException 404, 409 booking_form_in_use */
	@Transactional
	public void delete(UUID actorId, String key) {
		BookingForm before = lock(key);
		if (before.categoryCount() > 0) {
			throw new ApiException(HttpStatus.CONFLICT, "booking_form_in_use",
					before.categoryCount() + " categories use this form. Move them to another form first.");
		}
		this.jdbc.update("DELETE FROM booking_forms WHERE key = ?", key);
		this.auditLog.record(AuditAction.BOOKING_FORM_DELETED, actorId, TARGET, key, values(before), null);
	}

	private BookingForm lock(String key) {
		if (this.jdbc.queryForList("SELECT key FROM booking_forms WHERE key = ? FOR UPDATE", String.class, key)
			.isEmpty()) {
			throw notFound();
		}
		return get(key);
	}

	/** The checked fields of a create or edit. */
	private record Fields(String name, String description, String url, Boolean active) {
	}

	/**
	 * name 1..40, description 0..160 (null = empty), url https (required on create; on edit left out =
	 * unchanged = null here), active optional on create.
	 */
	private static Fields fields(JsonNode body, boolean create, List<String> allowed, List<String> reasons) {
		for (String field : body.propertyNames()) {
			if (!allowed.contains(field)) {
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
		JsonNode urlNode = body.get("url");
		String url = null;
		if (urlNode != null || create) {
			url = (urlNode != null && urlNode.isString()) ? urlNode.stringValue().strip() : "";
			if (!validUrl(url)) {
				reasons.add("url: an https address like https://book.atlaswings.ma (" + URL_MAX + " characters at most)");
			}
		}
		JsonNode activeNode = body.get("active");
		Boolean active = null;
		if (activeNode != null) {
			if (!activeNode.isBoolean()) {
				reasons.add("active: true or false");
			}
			else {
				active = activeNode.booleanValue();
			}
		}
		return new Fields(name, description, url, active);
	}

	static boolean validUrl(String url) {
		if (url == null || url.isEmpty() || url.length() > URL_MAX || !url.startsWith("https://")) {
			return false;
		}
		try {
			java.net.URI uri = new java.net.URI(url);
			return uri.getHost() != null && uri.getHost().contains(".") && uri.getUserInfo() == null;
		}
		catch (java.net.URISyntaxException ex) {
			return false;
		}
	}

	/**
	 * {name, description, url?, active}: the full form (description may be empty; url left out = unchanged).
	 * @throws ApiException 400 invalid_booking_form, 404 booking_form_not_found
	 */
	@Transactional
	public BookingForm update(UUID actorId, String key, JsonNode body) {
		BookingForm before = lock(key);
		List<String> reasons = new ArrayList<>();
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		Fields fields = fields(body, false, List.of("name", "description", "url", "active"), reasons);
		if (body.get("active") == null) {
			reasons.add("active: true or false");
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		String name = fields.name();
		String description = fields.description();
		String url = (fields.url() != null) ? fields.url() : before.url();
		boolean active = fields.active();
		if (!before.active() && active) {
			requireCanTurnOn(key);
		}
		if (name.equals(before.name()) && description.equals(before.description()) && active == before.active()
				&& java.util.Objects.equals(url, before.url())) {
			return before;
		}
		this.jdbc.update("""
				UPDATE booking_forms SET name = ?, description = ?, url = ?, active = ?, updated_at = ?, updated_by = ?
				WHERE key = ?""", name, description, url, active, Timestamp.from(this.clock.instant()), actorId, key);
		this.auditLog.record(AuditAction.BOOKING_FORM_UPDATED, actorId, TARGET, key, values(before),
				values(get(key)));
		return get(key);
	}

	private static Map<String, Object> values(BookingForm form) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("key", form.key());
		values.put("name", form.name());
		values.put("description", form.description());
		values.put("url", form.url());
		values.put("active", form.active());
		return values;
	}

	private BookingForm form(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
		return new BookingForm(rs.getString("key"), rs.getString("name"), rs.getString("description"),
				rs.getString("url"), rs.getBoolean("active"), rs.getLong("category_count"), rs.getTimestamp("updated_at").toInstant());
	}

	/**
	 * The transfer form turns on only with the Transfer tab's checks (form-off contract: one value, the same rules);
	 * turning a form off is never blocked. @throws ApiException 400 invalid_booking_form with the tab's reasons
	 */
	private void requireCanTurnOn(String key) {
		if ("transfer".equals(key)) {
			List<String> problems = this.transferSettings.getObject().problemsToTurnOn();
			if (!problems.isEmpty()) {
				throw invalid(problems);
			}
		}
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_booking_form", "The booking form is not valid", reasons);
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "booking_form_not_found", "Booking form not found");
	}

	/** @param categoryCount categories that use it (on or off) */
	public record BookingForm(String key, String name, String description, String url, boolean active,
			long categoryCount,
			Instant updatedAt) {
	}

}
