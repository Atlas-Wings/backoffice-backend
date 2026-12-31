package ma.atlaswings.backoffice.transfer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transfer form settings (owner, back office): read and saved as one object (one row), every change in the
 * action log. Checks every field (design/transfer-form/api-contract.md, section a).
 */
@Service
public class TransferSettingsService {

	static final String TARGET = "TRANSFER_SETTINGS";

	static final List<BigDecimal> ROUNDING_STEPS = List.of(new BigDecimal("0.01"), new BigDecimal("0.5"),
			BigDecimal.ONE, new BigDecimal("5"), BigDecimal.TEN);

	private static final Pattern HH_MM = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");

	private static final Pattern CODE = Pattern.compile("^[A-Z]{3}$");

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final AuditLog auditLog;

	private final Clock clock;

	public TransferSettingsService(JdbcTemplate jdbc, JsonMapper json, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * The saved settings. general.active is the Forms table's "transfer" row (design/form-off: ONE value; the stored
	 * copy is only used when there is no such row).
	 */
	@Transactional(readOnly = true)
	public TransferSettings current() {
		String stored = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
		TransferSettings s = this.json.readValue(stored, TransferSettings.class);
		List<Boolean> row = this.jdbc.queryForList("SELECT active FROM booking_forms WHERE key = 'transfer'",
				Boolean.class);
		return row.isEmpty() ? s : s.withActive(Boolean.TRUE.equals(row.get(0)));
	}

	/** What stops the transfer form from being turned on (empty = it can be); the Forms table uses it too. */
	@Transactional(readOnly = true)
	public List<String> problemsToTurnOn() {
		return onProblems(current());
	}

	/**
	 * The full object, version 1. @throws ApiException 400 invalid_transfer_settings (one reason per problem)
	 */
	@Transactional
	public TransferSettings update(UUID actorId, JsonNode body) {
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		// Owner, 2026-12-31: the types, the round trip switch and its discount are gone (always all on / true / 0); a
		// save may leave them out, and an old tab that sends them is accepted (the values are ignored).
		if (body.get("general") instanceof tools.jackson.databind.node.ObjectNode generalObject) {
			generalObject.set("types", this.json.valueToTree(TransferSettings.Types.ALL));
			generalObject.put("roundTrip", true);
			generalObject.put("roundTripDiscountPercent", 0);
		}
		// Owner, 2026-12-31: the transfer form's own payment switch and rule; an old hub tab that leaves them out keeps
		// the stored values.
		JsonNode rulesNode = body.get("rules");
		if (rulesNode instanceof tools.jackson.databind.node.ObjectNode rulesObject) {
			TransferSettings.Rules stored = current().rules();
			if (rulesObject.has("onlineEnabled") && !rulesObject.get("onlineEnabled").isBoolean()) {
				throw invalid(List.of("rules.onlineEnabled: true or false"));
			}
			if (!rulesObject.has("onlineEnabled")) {
				rulesObject.put("onlineEnabled", stored != null && stored.onlineOn());
			}
			if (!rulesObject.has("payment") && stored != null && stored.payment() != null) {
				rulesObject.set("payment", this.json.valueToTree(stored.payment()));
			}
		}
		TransferSettings given;
		try {
			given = this.json.treeToValue(body, TransferSettings.class);
		}
		catch (JacksonException ex) {
			throw invalid(List.of("body: a value has the wrong type (" + ex.getOriginalMessage() + ")"));
		}
		TransferSettings next = check(given);
		TransferSettings before = current();
		if (!next.equals(before)) {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb, updated_at = ?, updated_by = ? WHERE id = 1",
					this.json.writeValueAsString(next), Timestamp.from(this.clock.instant()), actorId);
			this.auditLog.record(AuditAction.TRANSFER_SETTINGS_CHANGED, actorId, TARGET, null, before, next);
		}
		// The one on/off value lives in the Forms table (form-off contract): the tab writes it there too.
		if (next.general() != null && before.general() != null && next.general().active() != before.general().active()) {
			this.jdbc.update("UPDATE booking_forms SET active = ?, updated_at = ?, updated_by = ? WHERE key = 'transfer'",
					next.general().active(), Timestamp.from(this.clock.instant()), actorId);
		}
		return current();
	}

	/** Checks and cleans (ids made, texts trimmed, money to 2 decimals). */
	TransferSettings check(TransferSettings s) {
		List<String> reasons = new ArrayList<>();
		if (s.version() != TransferSettings.CURRENT_VERSION) {
			reasons.add("version: must be " + TransferSettings.CURRENT_VERSION);
		}
		// General.
		TransferSettings.General general = s.general();
		TransferSettings.General cleanGeneral = null;
		if (general == null || general.types() == null) {
			reasons.add("general: required");
		}
		else {
			if (general.roundTripDiscountPercent() < 0 || general.roundTripDiscountPercent() > 50) {
				reasons.add("general.roundTripDiscountPercent: 0 to 50");
			}
			BigDecimal step = general.roundingStep();
			if (step == null || ROUNDING_STEPS.stream().noneMatch((allowed) -> allowed.compareTo(step) == 0)) {
				reasons.add("general.roundingStep: 0.01, 0.5, 1, 5 or 10");
			}
			cleanGeneral = new TransferSettings.General(general.active(),
					text(general.offMessage(), "general.offMessage", 300, reasons), general.types(), general.roundTrip(),
					general.roundTripDiscountPercent(), (step != null) ? step.setScale(2, RoundingMode.HALF_UP) : null);
		}
		// Window.
		TransferSettings.Window window = s.window();
		if (window == null || window.serviceHours() == null) {
			reasons.add("window: required (with serviceHours)");
		}
		else {
			if (window.minNoticeHours() < 0 || window.minNoticeHours() > 720) {
				reasons.add("window.minNoticeHours: 0 to 720");
			}
			if (window.maxMonthsAhead() < 1 || window.maxMonthsAhead() > 24) {
				reasons.add("window.maxMonthsAhead: 1 to 24");
			}
			String from = window.serviceHours().from();
			String to = window.serviceHours().to();
			if (from == null || to == null || !HH_MM.matcher(from).matches() || !HH_MM.matcher(to).matches()) {
				reasons.add("window.serviceHours: from and to \"HH:mm\"");
			}
			else if (from.compareTo(to) >= 0) {
				reasons.add("window.serviceHours.to: after from");
			}
		}
		// Places.
		TransferSettings.Places places = s.places();
		TransferSettings.Places cleanPlaces = null;
		if (places == null) {
			reasons.add("places: required");
		}
		else {
			List<TransferSettings.Airport> airports = new ArrayList<>();
			List<TransferSettings.Airport> givenAirports = (places.airports() != null) ? places.airports() : List.of();
			if (givenAirports.size() > 20) {
				reasons.add("places.airports: 20 at most");
			}
			Set<String> codes = new HashSet<>();
			for (int i = 0; i < givenAirports.size(); i++) {
				TransferSettings.Airport a = givenAirports.get(i);
				String at = "places.airports[" + i + "]";
				String code = (a.code() != null) ? a.code().strip().toUpperCase(java.util.Locale.ROOT) : "";
				if (!CODE.matcher(code).matches()) {
					reasons.add(at + ".code: 3 letters, like RAK");
				}
				else if (!codes.add(code)) {
					reasons.add(at + ".code: already in the list");
				}
				point(a.lat(), a.lng(), at, reasons);
				airports.add(new TransferSettings.Airport(id(a.id()), code, name(a.name(), at + ".name", 80, reasons),
						a.lat(), a.lng(), money(a.fee(), at + ".fee", 1000, reasons), a.active()));
			}
			List<TransferSettings.GolfCourse> golf = new ArrayList<>();
			List<TransferSettings.GolfCourse> givenGolf = (places.golfCourses() != null) ? places.golfCourses()
					: List.of();
			if (givenGolf.size() > 50) {
				reasons.add("places.golfCourses: 50 at most");
			}
			for (int i = 0; i < givenGolf.size(); i++) {
				TransferSettings.GolfCourse g = givenGolf.get(i);
				String at = "places.golfCourses[" + i + "]";
				point(g.lat(), g.lng(), at, reasons);
				golf.add(new TransferSettings.GolfCourse(id(g.id()), name(g.name(), at + ".name", 80, reasons), g.lat(),
						g.lng(), g.active()));
			}
			List<TransferSettings.Area> areas = new ArrayList<>();
			List<TransferSettings.Area> givenAreas = (places.serviceArea() != null) ? places.serviceArea() : List.of();
			if (givenAreas.size() > 30) {
				reasons.add("places.serviceArea: 30 at most");
			}
			for (int i = 0; i < givenAreas.size(); i++) {
				TransferSettings.Area a = givenAreas.get(i);
				String at = "places.serviceArea[" + i + "]";
				point(a.lat(), a.lng(), at, reasons);
				if (a.radiusKm() < 1 || a.radiusKm() > 500) {
					reasons.add(at + ".radiusKm: 1 to 500");
				}
				areas.add(new TransferSettings.Area(id(a.id()), name(a.name(), at + ".name", 60, reasons), a.lat(),
						a.lng(), a.radiusKm(), a.active()));
			}
			if (places.inCityMaxKm() < 1 || places.inCityMaxKm() > 200) {
				reasons.add("places.inCityMaxKm: 1 to 200");
			}
			cleanPlaces = new TransferSettings.Places(airports, golf, areas, places.inCityMaxKm());
		}
		// Prices per vehicle class: an existing class with a capacity.
		Map<UUID, Integer> capacities = new HashMap<>();
		this.jdbc.query("SELECT id, capacity FROM vehicle_classes", (rs) -> {
			capacities.put(rs.getObject("id", UUID.class), rs.getObject("capacity", Integer.class));
		});
		List<TransferSettings.ClassPrice> prices = new ArrayList<>();
		List<TransferSettings.ClassPrice> givenPrices = (s.prices() != null) ? s.prices() : List.of();
		if (givenPrices.size() > 20) {
			reasons.add("prices: 20 at most");
		}
		Set<UUID> classes = new HashSet<>();
		for (int i = 0; i < givenPrices.size(); i++) {
			TransferSettings.ClassPrice p = givenPrices.get(i);
			String at = "prices[" + i + "]";
			if (p.vehicleClassId() == null || !capacities.containsKey(p.vehicleClassId())) {
				reasons.add(at + ".vehicleClassId: unknown vehicle class");
			}
			else if (!classes.add(p.vehicleClassId())) {
				reasons.add(at + ".vehicleClassId: already in the list");
			}
			else if (capacities.get(p.vehicleClassId()) == null) {
				reasons.add(at + ".vehicleClassId: give this vehicle class a capacity first");
			}
			prices.add(new TransferSettings.ClassPrice(p.vehicleClassId(), money(p.baseFare(), at + ".baseFare", 10000,
					reasons), money(p.perKm(), at + ".perKm", 1000, reasons),
					money(p.minimumFare(), at + ".minimumFare", 10000, reasons), p.active()));
		}
		// Night extra.
		TransferSettings.Night night = s.night();
		TransferSettings.Night cleanNight = null;
		if (night == null) {
			reasons.add("night: required");
		}
		else {
			if (night.from() == null || night.to() == null || !HH_MM.matcher(night.from()).matches()
					|| !HH_MM.matcher(night.to()).matches() || night.from().equals(night.to())) {
				reasons.add("night: from and to \"HH:mm\", not the same");
			}
			BigDecimal value = null;
			if ("percent".equals(night.type())) {
				value = money(night.value(), "night.value", 100, reasons);
			}
			else if ("fixed".equals(night.type())) {
				value = money(night.value(), "night.value", 1000, reasons);
			}
			else {
				reasons.add("night.type: percent or fixed");
			}
			cleanNight = new TransferSettings.Night(night.enabled(), night.from(), night.to(), night.type(), value);
		}
		// Extras.
		List<TransferSettings.Extra> extras = new ArrayList<>();
		List<TransferSettings.Extra> givenExtras = (s.extras() != null) ? s.extras() : List.of();
		if (givenExtras.size() > 20) {
			reasons.add("extras: 20 at most");
		}
		for (int i = 0; i < givenExtras.size(); i++) {
			TransferSettings.Extra e = givenExtras.get(i);
			String at = "extras[" + i + "]";
			if (e.maxQuantity() < 1 || e.maxQuantity() > 10) {
				reasons.add(at + ".maxQuantity: 1 to 10");
			}
			extras.add(new TransferSettings.Extra(id(e.id()), name(e.name(), at + ".name", 40, reasons),
					money(e.price(), at + ".price", 1000, reasons), e.maxQuantity(), e.active()));
		}
		// Rules and texts.
		TransferSettings.Rules rules = s.rules();
		if (rules == null) {
			reasons.add("rules: required");
		}
		else {
			if (rules.freeCancellationHours() != null
					&& (rules.freeCancellationHours() < 1 || rules.freeCancellationHours() > 168)) {
				reasons.add("rules.freeCancellationHours: null or 1 to 168");
			}
			// Owner, 2026-12-31: the transfer form's own rule (none, fixed or percent; no "default") and switch.
			rules = new TransferSettings.Rules(rules.flightRequiredForAirportPickup(), rules.freeCancellationHours(),
					ma.atlaswings.backoffice.product.PaymentRules.check(rules.payment(), "rules.payment", false, reasons),
					rules.onlineOn());
		}
		TransferSettings.Texts texts = s.texts();
		TransferSettings.Texts cleanTexts = null;
		if (texts == null) {
			reasons.add("texts: required");
		}
		else {
			if (texts.termsLegalPageId() != null && this.jdbc
				.queryForObject("SELECT count(*) FROM legal_pages WHERE id = ?", Integer.class, texts.termsLegalPageId()) == 0) {
				reasons.add("texts.termsLegalPageId: unknown legal page");
			}
			cleanTexts = new TransferSettings.Texts(text(texts.trustLine(), "texts.trustLine", 200, reasons),
					text(texts.intro(), "texts.intro", 1000, reasons), text(texts.infoBox(), "texts.infoBox", 1000, reasons),
					text(texts.thankYou(), "texts.thankYou", 1000, reasons), texts.termsLegalPageId());
		}
		// Turning the form on needs something to sell.
		if (cleanGeneral != null && cleanGeneral.active()) {
			reasons.addAll(onProblems(cleanGeneral.types(), prices, cleanPlaces));
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return new TransferSettings(s.version(), cleanGeneral, window, cleanPlaces, prices, cleanNight, extras, rules,
				cleanTexts);
	}

	private static UUID id(UUID given) {
		return (given != null) ? given : UUID.randomUUID();
	}

	private static void point(double lat, double lng, String at, List<String> reasons) {
		if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
			reasons.add(at + ": lat -90 to 90, lng -180 to 180");
		}
	}

	private static String name(String value, String field, int max, List<String> reasons) {
		String text = (value != null) ? value.strip().replaceAll("\\s+", " ") : "";
		if (text.isEmpty() || text.length() > max) {
			reasons.add(field + ": 1 to " + max + " characters");
		}
		return text;
	}

	private static String text(String value, String field, int max, List<String> reasons) {
		String text = (value != null) ? value.strip() : "";
		if (text.length() > max) {
			reasons.add(field + ": " + max + " characters at most");
		}
		return text;
	}

	private static BigDecimal money(BigDecimal value, String field, int max, List<String> reasons) {
		if (value == null || value.signum() < 0 || value.compareTo(BigDecimal.valueOf(max)) > 0
				|| value.stripTrailingZeros().scale() > 2) {
			reasons.add(field + ": 0 to " + max + ", 2 decimals at most");
			return null;
		}
		return value.setScale(2, RoundingMode.UNNECESSARY);
	}

	private static List<String> onProblems(TransferSettings s) {
		return (s.general() == null) ? List.of("general.active: the settings are missing")
				: onProblems(s.general().types(), (s.prices() != null) ? s.prices() : List.of(), s.places());
	}

	private static List<String> onProblems(TransferSettings.Types t, List<TransferSettings.ClassPrice> prices,
			TransferSettings.Places places) {
		List<String> reasons = new ArrayList<>();
		if (t == null || (!t.airport() && !t.cityToCity() && !t.inCity() && !t.golf())) {
			reasons.add("general.active: turn on at least one type first");
		}
		if (prices.stream().noneMatch(TransferSettings.ClassPrice::active)) {
			reasons.add("general.active: give at least one vehicle class a price first");
		}
		if (places != null && places.serviceArea().stream().noneMatch(TransferSettings.Area::active)) {
			reasons.add("general.active: add (or turn on) at least one service area first");
		}
		return reasons;
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_transfer_settings", "The transfer settings are not valid", reasons);
	}

}
