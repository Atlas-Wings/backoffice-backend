package ma.atlaswings.backoffice.user;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.databind.JsonNode;

/**
 * One user's saved settings for one table: column order and hidden columns. The server
 * does not know the columns: it only checks that every id is a slug and the sizes.
 * Empty lists = the table's defaults.
 */
public record TablePrefs(int version, List<String> order, List<String> hidden) {

	public static final int CURRENT_VERSION = 1;

	/** Table and column ids: lowercase letters, digits and dashes, 1 to 40 characters. */
	static final Pattern SLUG = Pattern.compile("[a-z0-9-]{1,40}");

	static final int MAX_COLUMNS = 30;

	private static final Set<String> KEYS = Set.of("version", "order", "hidden");

	public static TablePrefs empty() {
		return new TablePrefs(CURRENT_VERSION, List.of(), List.of());
	}

	boolean resetsTheTable() {
		return this.order.isEmpty() && this.hidden.isEmpty();
	}

	/** @throws ApiException 400 {@code invalid_table_prefs} when the id is not a slug */
	public static String checkTableId(String tableId) {
		if (tableId == null || !SLUG.matcher(tableId).matches()) {
			throw invalid(List.of("tableId: must be 1 to 40 of a-z, 0-9 and -"));
		}
		return tableId;
	}

	/**
	 * The body of a PUT: {@code {"version":1,"order":[...],"hidden":[...]}}, all three
	 * required, no other keys.
	 * @throws ApiException 400 {@code invalid_table_prefs} with one reason per problem
	 */
	public static TablePrefs fromRequest(JsonNode body) {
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
		if (version == null || !version.isIntegralNumber() || !version.canConvertToInt()
				|| version.intValue() != CURRENT_VERSION) {
			reasons.add("version: must be " + CURRENT_VERSION);
		}
		List<String> order = columns(body, "order", reasons);
		List<String> hidden = columns(body, "hidden", reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return new TablePrefs(CURRENT_VERSION, order, hidden);
	}

	private static List<String> columns(JsonNode body, String key, List<String> reasons) {
		JsonNode list = body.get(key);
		if (list == null || !list.isArray()) {
			reasons.add(key + ": must be a list of column ids");
			return List.of();
		}
		if (list.size() > MAX_COLUMNS) {
			reasons.add(key + ": at most " + MAX_COLUMNS + " columns");
			return List.of();
		}
		Set<String> ids = new LinkedHashSet<>();
		for (JsonNode item : list) {
			if (!item.isString() || !SLUG.matcher(item.stringValue()).matches()) {
				reasons.add(key + ": every column id must be 1 to 40 of a-z, 0-9 and -");
				return List.of();
			}
			if (!ids.add(item.stringValue())) {
				reasons.add(key + ": column \"" + item.stringValue() + "\" is listed twice");
				return List.of();
			}
		}
		return List.copyOf(ids);
	}

	static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_table_prefs", "The table settings are not valid", reasons);
	}

}
