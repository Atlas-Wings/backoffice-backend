package ma.atlaswings.backoffice.configuration;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.UserResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The settings of every booking form (CFG-19..23): one row, JSON with a version, so the
 * plugin's settings can be added later as new keys. Today: only the WhatsApp note under
 * the phone field (CFG-23: always shown, only the text can change).
 * <p>
 * CFG-22 (for Module 4): a request copies the values it needs when it is submitted, so
 * changing these settings never changes requests already received.
 */
@Service
public class FormSettingsService {

	public static final int CURRENT_VERSION = 1;

	static final int WHATSAPP_TEXT_MAX = 300;

	static final String TARGET = "FORM_SETTINGS";

	private static final Set<String> KEYS = Set.of("version", "whatsappNote");

	private static final Set<String> WHATSAPP_KEYS = Set.of("enabled", "text");

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final AuditLog auditLog;

	private final Clock clock;

	public FormSettingsService(JdbcTemplate jdbc, JsonMapper json, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public FormSettingsResponse get() {
		return this.jdbc.queryForObject("""
				SELECT f.settings::text AS settings, f.updated_at, u.id AS by_id, u.display_name AS by_name
				FROM form_settings f LEFT JOIN users u ON u.id = f.updated_by WHERE f.id = 1""", (row, n) -> {
			FormSettings settings = read(row.getString("settings"));
			UUID byId = row.getObject("by_id", UUID.class);
			return new FormSettingsResponse(settings.version(), settings.whatsappNote(),
					row.getTimestamp("updated_at").toInstant(),
					(byId != null) ? new UserResponse.Inviter(byId, row.getString("by_name")) : null);
		});
	}

	/**
	 * The full settings: {@code {"version":1,"whatsappNote":{"text":"..."}}}. No other keys.
	 * @throws ApiException 400 {@code invalid_form_settings} with one reason per problem
	 */
	@Transactional
	public FormSettingsResponse update(UUID actorId, JsonNode body) {
		FormSettings next = parse(body);
		FormSettings before = read(this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1",
				String.class));
		Instant now = this.clock.instant();
		this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb, updated_at = ?, updated_by = ? WHERE id = 1",
				this.json.writeValueAsString(next), Timestamp.from(now), actorId);
		if (!before.equals(next)) {
			this.auditLog.record(AuditAction.FORM_SETTINGS_CHANGED, actorId, TARGET, null, before, next);
		}
		return get();
	}

	private FormSettings parse(JsonNode body) {
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		List<String> reasons = new ArrayList<>();
		for (String key : body.propertyNames()) {
			if (!KEYS.contains(key)) {
				reasons.add(key + ": unknown setting");
			}
		}
		JsonNode version = body.get("version");
		if (version == null || !version.isIntegralNumber() || version.asInt() != CURRENT_VERSION) {
			reasons.add("version: must be " + CURRENT_VERSION);
		}
		String text = null;
		JsonNode note = body.get("whatsappNote");
		if (note == null || !note.isObject()) {
			reasons.add("whatsappNote: required, {\"text\": \"...\"}");
		}
		else {
			for (String key : note.propertyNames()) {
				if (!WHATSAPP_KEYS.contains(key)) {
					reasons.add("whatsappNote." + key + ": unknown setting");
				}
			}
			JsonNode enabled = note.get("enabled");
			if (enabled != null && !(enabled.isBoolean() && enabled.booleanValue())) {
				reasons.add("whatsappNote.enabled: always true (the note is always shown)");
			}
			JsonNode value = note.get("text");
			String trimmed = (value != null && value.isString()) ? value.stringValue().trim() : "";
			if (trimmed.isEmpty() || trimmed.length() > WHATSAPP_TEXT_MAX) {
				reasons.add("whatsappNote.text: 1 to " + WHATSAPP_TEXT_MAX + " characters");
			}
			else {
				text = trimmed;
			}
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return new FormSettings(CURRENT_VERSION, new FormSettings.WhatsappNote(true, text));
	}

	/** What is stored; anything missing gets a safe default. */
	private FormSettings read(String stored) {
		JsonNode node = this.json.readTree(stored);
		JsonNode note = node.path("whatsappNote");
		String text = note.path("text").isString() ? note.path("text").stringValue() : "";
		return new FormSettings(node.path("version").asInt(CURRENT_VERSION), new FormSettings.WhatsappNote(true, text));
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_form_settings", "The form settings are not valid", reasons);
	}

	/** The stored JSON. */
	public record FormSettings(int version, WhatsappNote whatsappNote) {

		/** @param enabled always true (CFG-23) */
		public record WhatsappNote(boolean enabled, String text) {
		}

	}

}
