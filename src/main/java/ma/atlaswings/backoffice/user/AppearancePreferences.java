package ma.atlaswings.backoffice.user;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A user's appearance settings (Settings &gt; General). Every field has an allow-list
 * and a default. {@code version} is the field set: a PUT sends the current one
 * (older clients may still send {@link #OLDEST_ACCEPTED_VERSION} or later).
 * Saved settings of an older version still load (migrated on read): renamed values
 * follow {@link #RENAMED}, unknown or removed values and new fields get their default.
 * <p>
 * To allow a new value: add it to its list in {@link #CHOICES}. To add a field: add it
 * to {@link #CHOICES} or {@link #SWITCHES}, to the record, and raise
 * {@link #CURRENT_VERSION}.
 * <p>
 * Versions: 1 = first set; 2 = {@code activeMarker} added; 3 = {@code template} added,
 * more shapes, sidebars, accents and fonts, shape "sharp" became "soft",
 * {@code activeMarker} off by default, icon choice dropped (always iconsax / bulk);
 * later in v3, fonts "roboto" and "ibm-plex" removed, then templates "vercel" and
 * "elegant-luxury", sidebars "glass" and "dual" and fonts inter and plus-jakarta (saved
 * ones load as the default); templates solar-dusk and sage-garden and five accents added;
 * 4 = Comfort switches {@code menuOpenOnHover}, {@code stickyHeaders} and
 * {@code showTooltips} added (optional on PUT: a missing one keeps its saved value).
 * Later in v4: {@code showNavCounts} (counters in the sidebar, default on), optional the same way.
 * Later in v4: accent presets removed; {@code accent} is "auto" or a custom hex colour (saved as
 * {@code #rrggbb}); saved preset names load as auto. Later in v4: {@code customAccents}, the
 * user's saved colours to pick from (default []; optional on PUT: missing keeps the saved list;
 * {@code accent} does not have to be in it). Later in v4: templates violet-bloom, sunset-horizon,
 * nature, mocha-mousse and solar-dusk removed (saved ones load as atlas). Later in v4:
 * {@code subMenuOpenOnHover} (sub-menus open on hover, default off), optional like {@code menuOpenOnHover}.
 * Later in v4 (batch 5): {@code navCountModules}, the sidebar count switch per module
 * ({@link #NAV_COUNT_MODULES} to true/false, a missing module = true; unknown ids refused; optional on PUT:
 * missing keeps the saved map). Always returned with every known module.
 * Later in v4 (batch 11): {@code productTabs} (the product editor shows one section at a time, default off),
 * optional like {@code menuOpenOnHover}. Later in v4 (batch 15): {@code optionsAccordion} (the product editor keeps
 * one option open at a time, default on), optional the same way.
 */
public record AppearancePreferences(int version, String theme, String template, String accent, String shape,
		String sidebar, String font, String textSize, String iconSet, String iconStyle, String density,
		boolean reduceMotion, boolean activeMarker, boolean menuOpenOnHover, boolean stickyHeaders,
		boolean showTooltips, boolean showNavCounts, boolean subMenuOpenOnHover, boolean productTabs,
		boolean optionsAccordion, Map<String, Boolean> navCountModules,
		List<String> customAccents) {

	public AppearancePreferences {
		customAccents = (customAccents != null) ? List.copyOf(customAccents) : List.of();
		navCountModules = navCounts(navCountModules);
	}

	public static final int CURRENT_VERSION = 4;

	/** Oldest version a PUT may send: clients made before the Comfort switches. */
	public static final int OLDEST_ACCEPTED_VERSION = 3;

	/** Allowed values per text field. The first value is the default. */
	static final Map<String, List<String>> CHOICES = choices();

	/** On/off fields with their default. */
	static final Map<String, Boolean> SWITCHES = switches();

	/** Old saved values that now mean another value, per field. */
	static final Map<String, Map<String, String>> RENAMED = Map.of("shape", Map.of("sharp", "soft"));

	/** Fields with one fixed value: optional on PUT, and only that value is accepted. */
	static final Set<String> FIXED = Set.of("iconSet", "iconStyle");

	/** On/off fields a PUT may leave out: the saved value (or the default) is kept. */
	static final Set<String> OPTIONAL_SWITCHES = Set.of("menuOpenOnHover", "stickyHeaders", "showTooltips",
			"showNavCounts", "subMenuOpenOnHover", "productTabs", "optionsAccordion");

	static final String VERSION = "version";

	static final String ACCENT = "accent";

	/** The user's saved custom colours (a list, not a choice): "#rrggbb", no repeats, at most 8. */
	static final String CUSTOM_ACCENTS = "customAccents";

	static final int MAX_CUSTOM_ACCENTS = 8;

	/** The sidebar entries that can show a count (batch 5), in sidebar order. Add new ones here. */
	public static final List<String> NAV_COUNT_MODULES = List.of("bookings", "action-log");

	static final String NAV_COUNT_MODULES_KEY = "navCountModules";

	private static final Pattern HEX = Pattern.compile("^#?([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static Map<String, List<String>> choices() {
		Map<String, List<String>> choices = new LinkedHashMap<>();
		choices.put("theme", List.of("system", "light", "dark"));
		// Removed 2026-12-11 (owner): violet-bloom, sunset-horizon, nature, mocha-mousse, solar-dusk.
		choices.put("template", List.of("atlas", "claude", "supabase", "modern-minimal", "ocean-breeze",
				"sage-garden"));
		// Not a list since v4 (owner): "auto" or a custom hex colour, see accentValue.
		choices.put(ACCENT, List.of("auto"));
		choices.put("shape", List.of("rounded", "soft", "medium", "smooth", "pill"));
		choices.put("sidebar", List.of("inset", "flush", "floating", "lined"));
		choices.put("font", List.of("geist", "dm-sans", "manrope", "poppins", "montserrat", "outfit",
				"figtree", "space-grotesk"));
		choices.put("textSize", List.of("md", "sm", "lg"));
		choices.put("iconSet", List.of("iconsax"));
		choices.put("iconStyle", List.of("bulk"));
		choices.put("density", List.of("comfortable", "compact"));
		return Collections.unmodifiableMap(choices);
	}

	private static Map<String, Boolean> switches() {
		Map<String, Boolean> switches = new LinkedHashMap<>();
		switches.put("reduceMotion", false);
		switches.put("activeMarker", false);
		switches.put("menuOpenOnHover", false);
		switches.put("stickyHeaders", true);
		switches.put("showTooltips", true);
		switches.put("showNavCounts", true);
		switches.put("subMenuOpenOnHover", false);
		switches.put("productTabs", false);
		switches.put("optionsAccordion", true);
		return Collections.unmodifiableMap(switches);
	}

	public static AppearancePreferences defaults() {
		return fromValues(Map.of(), Map.of(), List.of());
	}

	/**
	 * What is saved in the database, merged over the defaults. Missing, unknown or no
	 * longer allowed values fall back to the default (never fails).
	 */
	public static AppearancePreferences fromStored(String json) {
		Map<String, String> values = new LinkedHashMap<>();
		Map<String, Boolean> flags = new LinkedHashMap<>();
		List<String> custom = new ArrayList<>();
		Map<String, Boolean> navCounts = new LinkedHashMap<>();
		try {
			JsonNode stored = (json != null) ? JSON.readTree(json) : null;
			if (stored != null && stored.isObject()) {
				for (Map.Entry<String, List<String>> field : CHOICES.entrySet()) {
					JsonNode value = stored.get(field.getKey());
					if (value != null && value.isString()) {
						String text = RENAMED.getOrDefault(field.getKey(), Map.of())
							.getOrDefault(value.stringValue(), value.stringValue());
						if (ACCENT.equals(field.getKey())) {
							// An old preset name (blue, teal...) or bad text: the default (auto).
							String accent = accentValue(text);
							if (accent != null) {
								values.put(ACCENT, accent);
							}
						}
						else if (field.getValue().contains(text)) {
							values.put(field.getKey(), text);
						}
					}
				}
				for (String key : SWITCHES.keySet()) {
					JsonNode value = stored.get(key);
					if (value != null && value.isBoolean()) {
						flags.put(key, value.booleanValue());
					}
				}
				// Old rows have none: every module on. Unknown ids and non-booleans are skipped.
				JsonNode counts = stored.get(NAV_COUNT_MODULES_KEY);
				if (counts != null && counts.isObject()) {
					for (String module : NAV_COUNT_MODULES) {
						JsonNode value = counts.get(module);
						if (value != null && value.isBoolean()) {
							navCounts.put(module, value.booleanValue());
						}
					}
				}
				// Old rows have none: []. Bad items are skipped, repeats removed, at most 8 kept.
				JsonNode list = stored.get(CUSTOM_ACCENTS);
				if (list != null && list.isArray()) {
					for (JsonNode item : list) {
						String hex = item.isString() ? accentValue(item.stringValue()) : null;
						if (hex != null && !"auto".equals(hex) && !custom.contains(hex)
								&& custom.size() < MAX_CUSTOM_ACCENTS) {
							custom.add(hex);
						}
					}
				}
			}
		}
		catch (JacksonException ex) {
			// Bad JSON in the column: use the defaults.
			custom.clear();
			navCounts.clear();
		}
		return fromValues(values, flags, custom).withNavCountModules(navCounts);
	}

	/**
	 * A full object sent by the user. Every field is required (except the {@link #FIXED}
	 * and {@link #OPTIONAL_SWITCHES} ones), with an allowed value; unknown keys are refused.
	 * @param current the saved settings: a missing optional switch keeps its value here
	 * @throws ApiException 400 {@code invalid_preferences} with one reason per problem
	 */
	public static AppearancePreferences fromRequest(JsonNode body, AppearancePreferences current) {
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		List<String> reasons = new ArrayList<>();
		for (String key : body.propertyNames()) {
			if (!CHOICES.containsKey(key) && !SWITCHES.containsKey(key) && !VERSION.equals(key)
					&& !CUSTOM_ACCENTS.equals(key) && !NAV_COUNT_MODULES_KEY.equals(key)) {
				reasons.add(key + ": unknown setting");
			}
		}
		JsonNode version = body.get(VERSION);
		if (version == null || !version.isIntegralNumber() || !version.canConvertToInt()
				|| version.intValue() < OLDEST_ACCEPTED_VERSION || version.intValue() > CURRENT_VERSION) {
			reasons.add(VERSION + ": must be " + CURRENT_VERSION);
		}
		Map<String, String> values = new LinkedHashMap<>();
		for (Map.Entry<String, List<String>> field : CHOICES.entrySet()) {
			JsonNode value = body.get(field.getKey());
			if (value == null && FIXED.contains(field.getKey())) {
				continue;
			}
			if (ACCENT.equals(field.getKey())) {
				String accent = (value != null && value.isString()) ? accentValue(value.stringValue()) : null;
				if (accent != null) {
					values.put(ACCENT, accent);
				}
				else {
					reasons.add("accent: must be \"auto\" or a hex colour like #b4461f");
				}
				continue;
			}
			if (value != null && value.isString() && field.getValue().contains(value.stringValue())) {
				values.put(field.getKey(), value.stringValue());
			}
			else {
				reasons.add(field.getKey() + ": must be one of " + String.join(", ", field.getValue()));
			}
		}
		Map<String, Boolean> flags = new LinkedHashMap<>();
		for (String key : SWITCHES.keySet()) {
			JsonNode value = body.get(key);
			if (value == null && OPTIONAL_SWITCHES.contains(key)) {
				flags.put(key, current.flag(key));
			}
			else if (value != null && value.isBoolean()) {
				flags.put(key, value.booleanValue());
			}
			else {
				reasons.add(key + ": must be true or false");
			}
		}
		List<String> custom = customAccents(body.get(CUSTOM_ACCENTS), current, reasons);
		Map<String, Boolean> navCounts = navCountModules(body.get(NAV_COUNT_MODULES_KEY), current, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return fromValues(values, flags, custom).withNavCountModules(navCounts);
	}

	/**
	 * The count switches of a PUT: missing = the saved map; else an object of known module ids to
	 * true/false (a module left out = true).
	 */
	private static Map<String, Boolean> navCountModules(JsonNode map, AppearancePreferences current,
			List<String> reasons) {
		if (map == null) {
			return current.navCountModules();
		}
		if (!map.isObject()) {
			reasons.add(NAV_COUNT_MODULES_KEY + ": must be an object like {\"bookings\": true}");
			return Map.of();
		}
		Map<String, Boolean> given = new LinkedHashMap<>();
		for (String key : map.propertyNames()) {
			JsonNode value = map.get(key);
			if (!NAV_COUNT_MODULES.contains(key)) {
				reasons.add(NAV_COUNT_MODULES_KEY + "." + key + ": unknown module (one of "
						+ String.join(", ", NAV_COUNT_MODULES) + ")");
			}
			else if (!value.isBoolean()) {
				reasons.add(NAV_COUNT_MODULES_KEY + "." + key + ": must be true or false");
			}
			else {
				given.put(key, value.booleanValue());
			}
		}
		return given;
	}

	/** Every known module, in order: the given value, else true. */
	private static Map<String, Boolean> navCounts(Map<String, Boolean> given) {
		Map<String, Boolean> all = new LinkedHashMap<>();
		for (String module : NAV_COUNT_MODULES) {
			Boolean value = (given != null) ? given.get(module) : null;
			all.put(module, (value != null) ? value : true);
		}
		return Collections.unmodifiableMap(all);
	}

	/** The same settings with these count switches. */
	AppearancePreferences withNavCountModules(Map<String, Boolean> value) {
		return new AppearancePreferences(this.version, this.theme, this.template, this.accent, this.shape,
				this.sidebar, this.font, this.textSize, this.iconSet, this.iconStyle, this.density, this.reduceMotion,
				this.activeMarker, this.menuOpenOnHover, this.stickyHeaders, this.showTooltips, this.showNavCounts,
				this.subMenuOpenOnHover, this.productTabs, this.optionsAccordion, value, this.customAccents);
	}

	/**
	 * The saved colours of a PUT: missing = the saved list; else an array of hex colours,
	 * normalised to "#rrggbb", repeats removed, at most 8 (after removing repeats).
	 */
	private static List<String> customAccents(JsonNode list, AppearancePreferences current, List<String> reasons) {
		if (list == null) {
			return current.customAccents();
		}
		if (!list.isArray()) {
			reasons.add(CUSTOM_ACCENTS + ": must be a list of hex colours like [\"#b4461f\"]");
			return List.of();
		}
		List<String> custom = new ArrayList<>();
		for (int i = 0; i < list.size(); i++) {
			JsonNode item = list.get(i);
			String hex = item.isString() ? accentValue(item.stringValue()) : null;
			if (hex == null || "auto".equals(hex)) {
				reasons.add(CUSTOM_ACCENTS + "[" + i + "]: must be a hex colour like #b4461f");
			}
			else if (!custom.contains(hex)) {
				custom.add(hex);
			}
		}
		if (custom.size() > MAX_CUSTOM_ACCENTS) {
			reasons.add(CUSTOM_ACCENTS + ": at most " + MAX_CUSTOM_ACCENTS + " colours");
		}
		return custom;
	}

	/**
	 * "auto", or a hex colour (3 or 6 digits, # optional, any case) as "#rrggbb" lower case;
	 * null when not valid.
	 */
	static String accentValue(String raw) {
		if (raw == null) {
			return null;
		}
		String text = raw.strip();
		if ("auto".equals(text)) {
			return "auto";
		}
		Matcher matcher = HEX.matcher(text);
		if (!matcher.matches()) {
			return null;
		}
		String digits = matcher.group(1).toLowerCase(Locale.ROOT);
		if (digits.length() == 3) {
			digits = "" + digits.charAt(0) + digits.charAt(0) + digits.charAt(1) + digits.charAt(1) + digits.charAt(2)
					+ digits.charAt(2);
		}
		return "#" + digits;
	}

	/** The JSON saved in {@code users.preferences}. */
	public String toJson() {
		return JSON.writeValueAsString(JSON.valueToTree(this));
	}

	private static AppearancePreferences fromValues(Map<String, String> values, Map<String, Boolean> flags,
			List<String> customAccents) {
		return new AppearancePreferences(CURRENT_VERSION, value(values, "theme"), value(values, "template"),
				value(values, "accent"), value(values, "shape"), value(values, "sidebar"), value(values, "font"),
				value(values, "textSize"), value(values, "iconSet"), value(values, "iconStyle"),
				value(values, "density"), flag(flags, "reduceMotion"), flag(flags, "activeMarker"),
				flag(flags, "menuOpenOnHover"), flag(flags, "stickyHeaders"), flag(flags, "showTooltips"),
				flag(flags, "showNavCounts"), flag(flags, "subMenuOpenOnHover"), flag(flags, "productTabs"),
				flag(flags, "optionsAccordion"), null,
				customAccents);
	}

	private static String value(Map<String, String> values, String key) {
		return values.getOrDefault(key, CHOICES.get(key).get(0));
	}

	private static boolean flag(Map<String, Boolean> flags, String key) {
		return flags.getOrDefault(key, SWITCHES.get(key));
	}

	/** The value of one on/off field. */
	boolean flag(String key) {
		return switch (key) {
			case "reduceMotion" -> this.reduceMotion;
			case "activeMarker" -> this.activeMarker;
			case "menuOpenOnHover" -> this.menuOpenOnHover;
			case "stickyHeaders" -> this.stickyHeaders;
			case "showTooltips" -> this.showTooltips;
			case "showNavCounts" -> this.showNavCounts;
			case "subMenuOpenOnHover" -> this.subMenuOpenOnHover;
			case "productTabs" -> this.productTabs;
			case "optionsAccordion" -> this.optionsAccordion;
			default -> throw new IllegalArgumentException(key);
		};
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_preferences", "The preferences are not valid", reasons);
	}

}
