package ma.atlaswings.backoffice.configuration;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.PhoneNumbers;
import ma.atlaswings.backoffice.user.UserResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The settings of every booking form (CFG-19..23): one row, JSON with a version. Version 2
 * (the one-page booking form, owner's final keys): dates and time slots, tickets, contact
 * (languages, pasting the confirm email) and the help WhatsApp number. The WhatsApp note is a
 * fixed text and the messaging apps a fixed list in the form: no longer settings (old saved
 * values are ignored). A version 1 save is read with the defaults below.
 * <p>
 * CFG-22 (for Module 4): a request copies the values it needs when it is submitted, so
 * changing these settings never changes requests already received.
 */
@Service
public class FormSettingsService {

	public static final int CURRENT_VERSION = 2;

	static final String TARGET = "FORM_SETTINGS";

	public static final List<String> LANGUAGES = List.of("en", "fr", "ar", "es", "de", "it", "pt", "nl");

	/** Fixed in the form (owner decision), not a setting; the requests endpoint checks it. */
	public static final List<String> MESSAGING_APPS = List.of("whatsapp", "telegram", "signal", "other");

	public static final List<Integer> SLOT_STEPS = List.of(15, 30, 60);

	private static final Pattern HH_MM = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	/** The defaults (also for the parts a version 1 save does not have). */
	public static final FormSettings DEFAULTS = new FormSettings(CURRENT_VERSION,
			new FormSettings.Dates(24, 6, "08:00", "20:00", 15), new FormSettings.Tickets(15, true),
			new FormSettings.Contact(List.of("en", "fr", "ar", "es"), true), new FormSettings.Help(null));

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
			FormSettings s = read(row.getString("settings"));
			UUID byId = row.getObject("by_id", UUID.class);
			return new FormSettingsResponse(s.version(), s.dates(), s.tickets(), s.contact(), s.help(),
					row.getTimestamp("updated_at").toInstant(),
					(byId != null) ? new UserResponse.Inviter(byId, row.getString("by_name")) : null);
		});
	}

	/** The current settings only (for the public booking form and the request checks). */
	@Transactional(readOnly = true)
	public FormSettings current() {
		return read(this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1", String.class));
	}

	/**
	 * The full settings, version 2 (see {@link FormSettings}). No other keys.
	 * @throws ApiException 400 {@code invalid_form_settings} with one reason per problem
	 */
	@Transactional
	public FormSettingsResponse update(UUID actorId, JsonNode body) {
		FormSettings next = parse(body);
		FormSettings before = current();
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
		keys(body, "", Set.of("version", "dates", "tickets", "contact", "help"), reasons);
		JsonNode version = body.get("version");
		if (version == null || !version.isIntegralNumber() || version.asInt() != CURRENT_VERSION) {
			reasons.add("version: must be " + CURRENT_VERSION);
		}

		JsonNode dates = object(body, "dates", reasons);
		keys(dates, "dates.", Set.of("minNoticeHours", "maxMonthsAhead", "firstSlot", "lastSlot", "slotStepMinutes"),
				reasons);
		int minNotice = integer(dates, "dates.minNoticeHours", 0, 720, reasons);
		int maxMonths = integer(dates, "dates.maxMonthsAhead", 1, 24, reasons);
		String first = time(dates, "dates.firstSlot", reasons);
		String last = time(dates, "dates.lastSlot", reasons);
		if (first != null && last != null && first.compareTo(last) >= 0) {
			reasons.add("dates.lastSlot: must be after dates.firstSlot");
		}
		JsonNode step = dates.get("slotStepMinutes");
		if (step == null || !step.isIntegralNumber() || !SLOT_STEPS.contains(step.asInt())) {
			reasons.add("dates.slotStepMinutes: one of 15, 30, 60");
		}

		JsonNode tickets = object(body, "tickets", reasons);
		keys(tickets, "tickets.", Set.of("maxPerBooking", "infantsCountTowardMax"), reasons);
		int max = integer(tickets, "tickets.maxPerBooking", 1, 50, reasons);
		boolean infants = bool(tickets, "tickets.infantsCountTowardMax", reasons);

		JsonNode contact = object(body, "contact", reasons);
		keys(contact, "contact.", Set.of("languages", "allowPasteConfirmEmail"), reasons);
		List<String> languages = list(contact, "contact.languages", LANGUAGES, reasons);
		boolean paste = bool(contact, "contact.allowPasteConfirmEmail", reasons);

		JsonNode help = object(body, "help", reasons);
		keys(help, "help.", Set.of("whatsappNumber"), reasons);
		JsonNode number = help.get("whatsappNumber");
		String whatsapp = null;
		if (number != null && !number.isNull()) {
			String value = number.isString() ? number.stringValue().strip() : null;
			if (value != null && value.isEmpty()) {
				whatsapp = null;
			}
			else {
				whatsapp = PhoneNumbers.toE164(value).orElse(null);
				if (whatsapp == null) {
					reasons.add("help.whatsappNumber: null or a valid number with its country code, like +212 650 123456");
				}
			}
		}

		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return new FormSettings(CURRENT_VERSION, new FormSettings.Dates(minNotice, maxMonths, first, last, step.asInt()),
				new FormSettings.Tickets(max, infants), new FormSettings.Contact(languages, paste),
				new FormSettings.Help(whatsapp));
	}

	/**
	 * What is stored; a version 1 save (only the old WhatsApp note), old keys, or anything
	 * missing gets the default, so the forms always get usable settings.
	 */
	private FormSettings read(String stored) {
		JsonNode node = this.json.readTree(stored);
		FormSettings d = DEFAULTS;
		if (node.path("version").asInt(1) < 2) {
			return d;
		}
		JsonNode dates = node.path("dates");
		JsonNode tickets = node.path("tickets");
		JsonNode contact = node.path("contact");
		return new FormSettings(CURRENT_VERSION,
				new FormSettings.Dates(dates.path("minNoticeHours").asInt(d.dates().minNoticeHours()),
						dates.path("maxMonthsAhead").asInt(d.dates().maxMonthsAhead()),
						text(dates, "firstSlot", d.dates().firstSlot()), text(dates, "lastSlot", d.dates().lastSlot()),
						dates.path("slotStepMinutes").asInt(d.dates().slotStepMinutes())),
				new FormSettings.Tickets(tickets.path("maxPerBooking").asInt(d.tickets().maxPerBooking()),
						tickets.path("infantsCountTowardMax").asBoolean(d.tickets().infantsCountTowardMax())),
				new FormSettings.Contact(strings(contact.path("languages"), d.contact().languages()),
						contact.path("allowPasteConfirmEmail").asBoolean(d.contact().allowPasteConfirmEmail())),
				new FormSettings.Help(node.path("help").path("whatsappNumber").isString()
						? node.path("help").path("whatsappNumber").stringValue() : null));
	}

	// ---- parsing helpers ----

	private static JsonNode object(JsonNode parent, String key, List<String> reasons) {
		return object(parent, key, key, reasons);
	}

	private static JsonNode object(JsonNode parent, String key, String path, List<String> reasons) {
		JsonNode node = parent.get(key);
		if (node == null || !node.isObject()) {
			reasons.add(path + ": required object");
			return JsonMapper.builder().build().createObjectNode();
		}
		return node;
	}

	private static void keys(JsonNode node, String prefix, Set<String> allowed, List<String> reasons) {
		for (String key : node.propertyNames()) {
			if (!allowed.contains(key)) {
				reasons.add(prefix + key + ": unknown setting");
			}
		}
	}

	private static int integer(JsonNode parent, String path, int min, int max, List<String> reasons) {
		JsonNode node = parent.get(last(path));
		if (node == null || !node.isIntegralNumber() || node.asInt() < min || node.asInt() > max) {
			reasons.add(path + ": " + min + " to " + max);
			return min;
		}
		return node.asInt();
	}

	private static boolean bool(JsonNode parent, String path, List<String> reasons) {
		JsonNode node = parent.get(last(path));
		if (node == null || !node.isBoolean()) {
			reasons.add(path + ": true or false");
			return false;
		}
		return node.booleanValue();
	}

	private static String time(JsonNode parent, String path, List<String> reasons) {
		JsonNode node = parent.get(last(path));
		String value = (node != null && node.isString()) ? node.stringValue().trim() : "";
		if (!HH_MM.matcher(value).matches()) {
			reasons.add(path + ": \"HH:mm\", 00:00 to 23:59");
			return null;
		}
		try {
			return LocalTime.parse(value, TIME).format(TIME);
		}
		catch (DateTimeParseException ex) {
			reasons.add(path + ": \"HH:mm\", 00:00 to 23:59");
			return null;
		}
	}

	private static List<String> list(JsonNode parent, String path, List<String> allowed, List<String> reasons) {
		JsonNode node = parent.get(last(path));
		if (node == null || !node.isArray() || node.isEmpty()) {
			reasons.add(path + ": at least one of " + String.join(", ", allowed));
			return List.of();
		}
		Set<String> seen = new LinkedHashSet<>();
		for (JsonNode item : node) {
			String value = item.isString() ? item.stringValue() : null;
			if (value == null || !allowed.contains(value)) {
				reasons.add(path + ": only " + String.join(", ", allowed));
				return List.of();
			}
			if (!seen.add(value)) {
				reasons.add(path + ": no repeats");
				return List.of();
			}
		}
		return List.copyOf(seen);
	}

	private static String last(String path) {
		return path.substring(path.lastIndexOf('.') + 1);
	}

	private static String text(JsonNode node, String key, String fallback) {
		return node.path(key).isString() ? node.path(key).stringValue() : fallback;
	}

	private static List<String> strings(JsonNode node, List<String> fallback) {
		if (!node.isArray() || node.isEmpty()) {
			return fallback;
		}
		List<String> values = new ArrayList<>();
		node.forEach((item) -> values.add(item.asString()));
		return List.copyOf(values);
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_form_settings", "The form settings are not valid", reasons);
	}

	/** The stored JSON (version 2). */
	public record FormSettings(int version, Dates dates, Tickets tickets, Contact contact, Help help) {

		/**
		 * @param minNoticeHours how soon a booking can start, 0 to 720 hours (Africa/Casablanca)
		 * @param maxMonthsAhead how far ahead, 1 to 24 months (a date up to today + N months)
		 * @param firstSlot first pick-up time "HH:mm"
		 * @param lastSlot last pick-up time "HH:mm", after firstSlot
		 * @param slotStepMinutes 15, 30 or 60; times are firstSlot + n × step, up to lastSlot
		 */
		public record Dates(int minNoticeHours, int maxMonthsAhead, String firstSlot, String lastSlot,
				int slotStepMinutes) {
		}

		/**
		 * @param maxPerBooking 1 to 50 tickets in one request
		 * @param infantsCountTowardMax true: infants count in maxPerBooking
		 */
		public record Tickets(int maxPerBooking, boolean infantsCountTowardMax) {
		}

		/**
		 * @param languages the languages people can pick, 1+ of en fr ar es de it pt nl
		 * @param allowPasteConfirmEmail false: the form blocks pasting into "confirm email"
		 */
		public record Contact(List<String> languages, boolean allowPasteConfirmEmail) {
		}

		/** @param whatsappNumber E.164, the form's "Help on WhatsApp"; null hides it */
		public record Help(String whatsappNumber) {
		}

	}

}
