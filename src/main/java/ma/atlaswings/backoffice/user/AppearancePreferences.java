package ma.atlaswings.backoffice.user;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 */
public record AppearancePreferences(int version, String theme, String template, String accent, String shape,
		String sidebar, String font, String textSize, String iconSet, String iconStyle, String density,
		boolean reduceMotion, boolean activeMarker, boolean menuOpenOnHover, boolean stickyHeaders,
		boolean showTooltips, boolean showNavCounts) {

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
			"showNavCounts");

	static final String VERSION = "version";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static Map<String, List<String>> choices() {
		Map<String, List<String>> choices = new LinkedHashMap<>();
		choices.put("theme", List.of("system", "light", "dark"));
		choices.put("template", List.of("atlas", "claude", "supabase", "modern-minimal", "violet-bloom",
				"ocean-breeze", "sunset-horizon", "nature", "mocha-mousse", "solar-dusk", "sage-garden"));
		choices.put("accent", List.of("auto", "graphite", "blue", "teal", "green", "saffron", "terracotta", "rose",
				"violet", "sky", "indigo", "cyan", "emerald", "lime", "sand", "pink", "slate", "amber", "coral",
				"mint", "plum", "olive"));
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
		return Collections.unmodifiableMap(switches);
	}

	public static AppearancePreferences defaults() {
		return fromValues(Map.of(), Map.of());
	}

	/**
	 * What is saved in the database, merged over the defaults. Missing, unknown or no
	 * longer allowed values fall back to the default (never fails).
	 */
	public static AppearancePreferences fromStored(String json) {
		Map<String, String> values = new LinkedHashMap<>();
		Map<String, Boolean> flags = new LinkedHashMap<>();
		try {
			JsonNode stored = (json != null) ? JSON.readTree(json) : null;
			if (stored != null && stored.isObject()) {
				for (Map.Entry<String, List<String>> field : CHOICES.entrySet()) {
					JsonNode value = stored.get(field.getKey());
					if (value != null && value.isString()) {
						String text = RENAMED.getOrDefault(field.getKey(), Map.of())
							.getOrDefault(value.stringValue(), value.stringValue());
						if (field.getValue().contains(text)) {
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
			}
		}
		catch (JacksonException ex) {
			// Bad JSON in the column: use the defaults.
		}
		return fromValues(values, flags);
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
			if (!CHOICES.containsKey(key) && !SWITCHES.containsKey(key) && !VERSION.equals(key)) {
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
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return fromValues(values, flags);
	}

	/** The JSON saved in {@code users.preferences}. */
	public String toJson() {
		return JSON.writeValueAsString(JSON.valueToTree(this));
	}

	private static AppearancePreferences fromValues(Map<String, String> values, Map<String, Boolean> flags) {
		return new AppearancePreferences(CURRENT_VERSION, value(values, "theme"), value(values, "template"),
				value(values, "accent"), value(values, "shape"), value(values, "sidebar"), value(values, "font"),
				value(values, "textSize"), value(values, "iconSet"), value(values, "iconStyle"),
				value(values, "density"), flag(flags, "reduceMotion"), flag(flags, "activeMarker"),
				flag(flags, "menuOpenOnHover"), flag(flags, "stickyHeaders"), flag(flags, "showTooltips"),
				flag(flags, "showNavCounts"));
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
			default -> throw new IllegalArgumentException(key);
		};
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_preferences", "The preferences are not valid", reasons);
	}

}
