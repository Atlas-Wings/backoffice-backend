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

	/** 3 = the online payment section (batch 11); a PUT with version 2 still works (payment kept). */
	public static final int CURRENT_VERSION = 3;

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
			new FormSettings.Contact(List.of("en", "fr", "ar", "es"), true), new FormSettings.Help(null),
			new FormSettings.PaymentSettings(false, ma.atlaswings.backoffice.product.PaymentRules.NONE, 30,
					FormSettings.PaymentSettings.HOLD_DEFAULT),
			FormSettings.Appearance.DEFAULT);

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ma.atlaswings.backoffice.payment.PaymentGateway gateway;

	public FormSettingsService(JdbcTemplate jdbc, JsonMapper json, AuditLog auditLog, Clock clock,
			ma.atlaswings.backoffice.payment.PaymentGateway gateway) {
		this.gateway = gateway;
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
			return new FormSettingsResponse(s.version(), s.dates(), s.tickets(), s.contact(), s.help(), s.payment(),
					onlinePaymentAvailable(s), row.getTimestamp("updated_at").toInstant(),
					(byId != null) ? new UserResponse.Inviter(byId, row.getString("by_name")) : null, s.appearance(),
					s.guideFlagOnReceipt());
		});
	}

	/**
	 * The BOOKING form's online payment can be offered: its switch and the server's Stripe key (batch 11; owner,
	 * 2026-12-31: the transfer form has its own switch, see {@link #stripeAvailable}).
	 */
	public boolean onlinePaymentAvailable(FormSettings s) {
		return s.payment().onlineEnabled() && this.gateway.available();
	}

	/** Stripe is set on the server (the keys and mode are shared by both forms). */
	public boolean stripeAvailable() {
		return this.gateway.available();
	}

	/** The booking form's own card fields (batch 14) also need the publishable key. */
	public boolean bookingFormPaymentAvailable(FormSettings s) {
		return onlinePaymentAvailable(s) && this.gateway.publishableKey() != null;
	}

	/** The public key for Stripe.js (null when not set). */
	public String publishableKey() {
		return this.gateway.publishableKey();
	}

	/** "test" or "live". */
	public String paymentMode() {
		return this.gateway.mode();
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
		FormSettings before = current();
		FormSettings next = parse(body, before);
		if (!before.dates().firstSlot().equals(next.dates().firstSlot())
				|| !before.dates().lastSlot().equals(next.dates().lastSlot())
				|| before.dates().slotStepMinutes() != next.dates().slotStepMinutes()) {
			List<SlotConflict> conflicts = slotConflicts(next.dates());
			if (!conflicts.isEmpty()) {
				throw new TimeSlotsConflict(conflicts);
			}
		}
		Instant now = this.clock.instant();
		this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb, updated_at = ?, updated_by = ? WHERE id = 1",
				this.json.writeValueAsString(next), Timestamp.from(now), actorId);
		if (!before.equals(next)) {
			this.auditLog.record(AuditAction.FORM_SETTINGS_CHANGED, actorId, TARGET, null, before, next);
		}
		return get();
	}

	/** A product option whose times do not fit new time slots. */
	public record SlotConflict(UUID productId, String productName, UUID optionId, String optionName,
			List<String> times) {
	}

	/** 409 time_slots_conflict: the new time slots leave out times products use; nothing is saved. */
	public static final class TimeSlotsConflict extends RuntimeException {

		private final List<SlotConflict> conflicts;

		TimeSlotsConflict(List<SlotConflict> conflicts) {
			super("Some products use times outside these time slots. Change them first, then save again.");
			this.conflicts = List.copyOf(conflicts);
		}

		public List<SlotConflict> conflicts() {
			return this.conflicts;
		}

	}

	/**
	 * Every product option (on or off) with start times or open-hours windows outside the slots. System products (the
	 * transfer form's, open all day) are left out: they are not edited here and have their own service hours.
	 */
	List<SlotConflict> slotConflicts(FormSettings.Dates dates) {
		List<SlotConflict> out = new ArrayList<>();
		this.jdbc.query("SELECT id, name, options::text AS options FROM products WHERE system_key IS NULL ORDER BY lower(name), id", (rs) -> {
			JsonNode options = this.json.readTree(rs.getString("options"));
			if (options == null || !options.isArray()) {
				return;
			}
			for (JsonNode node : options) {
				ma.atlaswings.backoffice.product.ProductRequest.Option option = this.json.treeToValue(node,
						ma.atlaswings.backoffice.product.ProductRequest.Option.class);
				List<String> times = ma.atlaswings.backoffice.product.TimeSlots.outside(option, dates);
				if (!times.isEmpty()) {
					out.add(new SlotConflict(rs.getObject("id", UUID.class), rs.getString("name"), option.id(),
							option.name(), times));
				}
			}
		});
		return out;
	}

	private FormSettings parse(JsonNode body, FormSettings before) {
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		List<String> reasons = new ArrayList<>();
		// Owner, 2026-12-30 (car-panel-colour/contract.md): {"appearance": {...}} alone (the Vehicle classes page saves
		// only carPanel) changes the look and nothing else.
		boolean onlyLook = body.has("appearance") && body.size() == 1;
		if (onlyLook) {
			FormSettings.Appearance look = appearance(body.get("appearance"), before.appearance(), reasons);
			if (!reasons.isEmpty()) {
				throw invalid(reasons);
			}
			return new FormSettings(CURRENT_VERSION, before.dates(), before.tickets(), before.contact(), before.help(),
					before.payment(), look, before.guideFlagOnReceipt());
		}
		keys(body, "", Set.of("version", "dates", "tickets", "contact", "help", "payment", "appearance",
				"guideFlagOnReceipt"), reasons);
		// Owner, 2026-12-31: the flag on the receipt's guide line; left out = kept.
		boolean guideFlag = body.has("guideFlagOnReceipt") ? bool(body, "guideFlagOnReceipt", reasons)
				: before.guideFlagOnReceipt();
		// Batch 16c: the forms' look; left out = kept.
		FormSettings.Appearance appearance = appearance(body.get("appearance"), before.appearance(), reasons);
		JsonNode version = body.get("version");
		if (version == null || !version.isIntegralNumber() || (version.asInt() != CURRENT_VERSION && version.asInt() != 2)) {
			reasons.add("version: must be " + CURRENT_VERSION);
		}
		// Online payment (batch 11): left out = kept.
		FormSettings.PaymentSettings payment = before.payment();
		JsonNode paymentNode = body.get("payment");
		if (paymentNode != null && !paymentNode.isNull()) {
			if (!paymentNode.isObject()) {
				reasons.add("payment: required object");
			}
			else {
				keys(paymentNode, "payment.", Set.of("onlineEnabled", "defaultRule", "timeToPayMinutes", "holdMinutes"),
						reasons);
				boolean enabled = bool(paymentNode, "payment.onlineEnabled", reasons);
				// Owner, 2026-12-31: "Time to pay" left the hub (the hold time is the only one); an old tab that still
				// sends it is checked as before, a save without it keeps the stored value.
				int minutes = paymentNode.has("timeToPayMinutes")
						? integer(paymentNode, "payment.timeToPayMinutes", 30, 1440, reasons) : payment.timeToPayMinutes();
				// Batch 16: the booking form's spot hold (= its time to pay); left out = kept.
				int hold = paymentNode.has("holdMinutes")
						? integer(paymentNode, "payment.holdMinutes", 5, 60, reasons) : payment.holdMinutes();
				ma.atlaswings.backoffice.product.ProductRequest.Payment rule = null;
				JsonNode ruleNode = paymentNode.get("defaultRule");
				if (ruleNode == null || !ruleNode.isObject()) {
					reasons.add("payment.defaultRule: required object");
				}
				else {
					rule = ma.atlaswings.backoffice.product.PaymentRules.check(
							this.json.treeToValue(ruleNode, ma.atlaswings.backoffice.product.ProductRequest.Payment.class),
							"payment.defaultRule", false, reasons);
				}
				payment = new FormSettings.PaymentSettings(enabled, rule, minutes, hold);
			}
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
				new FormSettings.Help(whatsapp), payment, appearance, guideFlag);
	}

	/**
	 * The forms' look (batch 16c): accent any "#rrggbb" (owner, 2026-12-30: no contrast rule), size 50 to 150 %,
	 * font one of {@link FormSettings.Appearance#FONTS}. Left out (or a field of it) = kept.
	 */
	private static FormSettings.Appearance appearance(JsonNode node, FormSettings.Appearance before,
			List<String> reasons) {
		if (node == null || node.isNull()) {
			return before;
		}
		if (!node.isObject()) {
			reasons.add("appearance: required object");
			return before;
		}
		keys(node, "appearance.", Set.of("accent", "size", "font", "header", "corners", "background", "carPanel",
				"accentText"),
				reasons);
		String accent = before.accent();
		if (node.has("accent")) {
			JsonNode value = node.get("accent");
			String text = value.isString() ? value.stringValue().strip() : "";
			if (!text.matches("#[0-9a-fA-F]{6}")) {
				reasons.add("appearance.accent: a colour like #008768");
			}
			else {
				accent = text.toLowerCase(java.util.Locale.ROOT);
			}
		}
		int size = before.size();
		if (node.has("size")) {
			JsonNode value = node.get("size");
			if (!value.isIntegralNumber() || !FormSettings.Appearance.validSize(value.asInt())) {
				reasons.add("appearance.size: 50 to 150, in steps of 5");
			}
			else {
				size = value.asInt();
			}
		}
		String font = before.font();
		if (node.has("font")) {
			JsonNode value = node.get("font");
			String text = value.isString() ? value.stringValue().strip() : "";
			if (!FormSettings.Appearance.FONTS.contains(text)) {
				reasons.add("appearance.font: one of " + String.join(", ", FormSettings.Appearance.FONTS));
			}
			else {
				font = text;
			}
		}
		// Owner, 2026-12-23: the header shows the logo and the brand name, or the logo only.
		String header = before.header();
		if (node.has("header")) {
			String text = node.get("header").isString() ? node.get("header").asString() : "";
			if (!FormSettings.Appearance.HEADERS.contains(text)) {
				reasons.add("appearance.header: logo_name or logo_only");
			}
			else {
				header = text;
			}
		}
		String corners = choice(node, "corners", FormSettings.Appearance.CORNERS, before.corners(),
				"appearance.corners: sharp, soft or round", reasons);
		// Background: null = each form keeps its own look (booking white, transfer warm); a value applies to both.
		String background = (node.has("background") && node.get("background").isNull()) ? null
				: choice(node, "background", FormSettings.Appearance.BACKGROUNDS, before.background(),
						"appearance.background: white, warm or grey", reasons);
		// Owner, 2026-12-30 (car-panel-colour/contract.md): the panel behind the car images; null = the accent. No
		// contrast rule (no text on it). Left out = kept.
		String carPanel = before.carPanel();
		if (node.has("carPanel")) {
			JsonNode value = node.get("carPanel");
			if (value.isNull()) {
				carPanel = null;
			}
			else {
				String text = value.isString() ? value.stringValue().strip() : "";
				if (!text.matches("#[0-9a-fA-F]{6}")) {
					reasons.add("appearance.carPanel: a colour like #008768");
				}
				else {
					carPanel = text.toLowerCase(java.util.Locale.ROOT);
				}
			}
		}
		// Owner, 2026-12-30: the text and icons on the accent, the owner's choice (no automatic rule). Left out = kept.
		String accentText = choice(node, "accentText", FormSettings.Appearance.ACCENT_TEXTS, before.accentText(),
				"appearance.accentText: white or dark", reasons);
		return new FormSettings.Appearance(accent, size, font, header, corners, background, carPanel, accentText);
	}

	/** One of a fixed list; left out = kept. */
	private static String choice(JsonNode node, String field, List<String> allowed, String before, String reason,
			List<String> reasons) {
		if (!node.has(field)) {
			return before;
		}
		String text = node.get(field).isString() ? node.get(field).asString() : "";
		if (!allowed.contains(text)) {
			reasons.add(reason);
			return before;
		}
		return text;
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
						? node.path("help").path("whatsappNumber").stringValue() : null),
				payment(node.path("payment"), d.payment()), storedAppearance(node.path("appearance"), d.appearance()),
				// Stored before 2026-12-31: true.
				node.path("guideFlagOnReceipt").asBoolean(true));
	}

	/** The stored look; missing or no longer allowed values = the default (never fails). */
	private static FormSettings.Appearance storedAppearance(JsonNode node, FormSettings.Appearance d) {
		if (node == null || !node.isObject()) {
			return d;
		}
		String accent = node.path("accent").asString(d.accent());
		int size = node.path("size").asInt(d.size());
		String font = node.path("font").asString(d.font());
		String header = node.path("header").asString(d.header());
		String corners = node.path("corners").asString(d.corners());
		String background = node.path("background").isString() ? node.path("background").asString() : null;
		String carPanel = node.path("carPanel").isString() ? node.path("carPanel").asString() : null;
		String accentText = node.path("accentText").asString(d.accentText());
		return new FormSettings.Appearance(accent.matches("#[0-9a-fA-F]{6}") ? accent : d.accent(),
				FormSettings.Appearance.validSize(size) ? size : d.size(),
				FormSettings.Appearance.FONTS.contains(font) ? font : d.font(),
				FormSettings.Appearance.HEADERS.contains(header) ? header : d.header(),
				FormSettings.Appearance.CORNERS.contains(corners) ? corners : d.corners(),
				(background != null && FormSettings.Appearance.BACKGROUNDS.contains(background)) ? background : null,
				(carPanel != null && carPanel.matches("#[0-9a-fA-F]{6}")) ? carPanel.toLowerCase(java.util.Locale.ROOT)
						: null,
				FormSettings.Appearance.ACCENT_TEXTS.contains(accentText) ? accentText : d.accentText());
	}

	/** The stored payment section; missing (older saves) = off, no deposit, 30 minutes. */
	private FormSettings.PaymentSettings payment(JsonNode node, FormSettings.PaymentSettings d) {
		if (node == null || !node.isObject()) {
			return d;
		}
		ma.atlaswings.backoffice.product.ProductRequest.Payment rule = d.defaultRule();
		if (node.path("defaultRule").isObject()) {
			rule = ma.atlaswings.backoffice.product.PaymentRules.check(
					this.json.treeToValue(node.path("defaultRule"), ma.atlaswings.backoffice.product.ProductRequest.Payment.class),
					"payment.defaultRule", false, new ArrayList<>());
		}
		return new FormSettings.PaymentSettings(node.path("onlineEnabled").asBoolean(false), rule,
				node.path("timeToPayMinutes").asInt(d.timeToPayMinutes()), node.path("holdMinutes").asInt(d.holdMinutes()));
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
	/**
	 * @param guideFlagOnReceipt owner, 2026-12-31: the booking form's receipt shows the language flag on the guide
	 * line; default true (stored settings without it too)
	 */
	public record FormSettings(int version, Dates dates, Tickets tickets, Contact contact, Help help,
			PaymentSettings payment, Appearance appearance, boolean guideFlagOnReceipt) {

		public FormSettings(int version, Dates dates, Tickets tickets, Contact contact, Help help,
				PaymentSettings payment, Appearance appearance) {
			this(version, dates, tickets, contact, help, payment, appearance, true);
		}

		public FormSettings(int version, Dates dates, Tickets tickets, Contact contact, Help help,
				PaymentSettings payment) {
			this(version, dates, tickets, contact, help, payment, Appearance.DEFAULT);
		}

		/**
		 * The look of both public forms (batch 16c). Defaults = what the forms use today: teal #008768, 90 %, Plus
		 * Jakarta Sans.
		 * @param accent any "#rrggbb", saved lower case (owner, 2026-12-30: no contrast rule)
		 * @param size 50 to 150 (%), in steps of 5 (owner, 2026-12-23)
		 * @param font one of FONTS
		 * @param header logo_name (the logo and the brand name, default) or logo_only
		 * @param corners sharp, soft or round (owner, 2026-12-23)
		 * @param background white, warm or grey; null = each form's own look (booking white, transfer warm)
		 * @param carPanel the panel behind every car image, "#rrggbb" (no contrast rule); null = the accent
		 * (owner, 2026-12-30)
		 * @param accentText the text and icons on the accent: white (default, today) or dark (#1d1d1f); the owner's
		 * choice (owner, 2026-12-30)
		 */
		public record Appearance(String accent, int size, String font, String header, String corners,
				String background, String carPanel, String accentText) {

			/** White (default) or dark #1d1d1f. */
			public static final List<String> ACCENT_TEXTS = List.of("white", "dark");

			public static final String DEFAULT_ACCENT_TEXT = "white";

			public Appearance(String accent, int size, String font, String header, String corners,
					String background, String carPanel) {
				this(accent, size, font, header, corners, background, carPanel, DEFAULT_ACCENT_TEXT);
			}

			public Appearance(String accent, int size, String font, String header, String corners,
					String background) {
				this(accent, size, font, header, corners, background, null);
			}

			/** The header styles (owner, 2026-12-23). */
			public static final List<String> HEADERS = List.of("logo_name", "logo_only");

			public static final List<String> CORNERS = List.of("sharp", "soft", "round");

			public static final List<String> BACKGROUNDS = List.of("white", "warm", "grey");

			/** What the forms use today (2026-12-23): soft corners on both. */
			public static final String DEFAULT_CORNERS = "soft";

			/** None: the booking form stays white and the transfer form warm until the owner picks one. */
			public static final String DEFAULT_BACKGROUND = null;

			public Appearance(String accent, int size, String font, String header) {
				this(accent, size, font, header, DEFAULT_CORNERS, DEFAULT_BACKGROUND);
			}

			public Appearance(String accent, int size, String font) {
				this(accent, size, font, "logo_name");
			}

			/** The fonts the forms offer (ids); jakarta = Plus Jakarta Sans. Add one here. */
			/** Owner, 2026-12-26: 10 more (figtree … playfair). */
			public static final List<String> FONTS = List.of("jakarta", "inter", "dm-sans", "manrope", "poppins",
					"outfit", "figtree", "montserrat", "work-sans", "source-sans-3", "lexend", "nunito", "quicksand",
					"rubik", "lora", "playfair");

			/** 50, 55, … 150 (%). */
			public static boolean validSize(int size) {
				return size >= 50 && size <= 150 && size % 5 == 0;
			}

			public static final Appearance DEFAULT = new Appearance("#008768", 90, "jakarta");

		}

		/**
		 * Online payment (batch 11).
		 * @param onlineEnabled the owner's switch (Stripe must also be set on the server)
		 * @param defaultRule the rule of products set to "default" (none, fixed or percent)
		 * @param timeToPayMinutes 30..1440: an unpaid booking is cancelled after it (batch 16: the transfer form only)
		 * @param holdMinutes 5..60, default 15 (batch 16): the booking form's spot hold, which is also its time to pay
		 */
		public record PaymentSettings(boolean onlineEnabled, ma.atlaswings.backoffice.product.ProductRequest.Payment defaultRule,
				int timeToPayMinutes, int holdMinutes) {

			public static final int HOLD_DEFAULT = 15;

			public PaymentSettings(boolean onlineEnabled, ma.atlaswings.backoffice.product.ProductRequest.Payment defaultRule,
					int timeToPayMinutes) {
				this(onlineEnabled, defaultRule, timeToPayMinutes, HOLD_DEFAULT);
			}

		}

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
