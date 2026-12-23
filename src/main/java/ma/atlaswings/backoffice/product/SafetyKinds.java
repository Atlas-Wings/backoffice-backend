package ma.atlaswings.backoffice.product;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Batch 19: the "Safety" items an option can offer (design/batch-19/safety-section-contract.md). A new kind = one
 * line here (the form shows a fixed icon per kind).
 */
public final class SafetyKinds {

	private SafetyKinds() {
	}

	/** kind → the name shown on the form, the receipt and the booking. */
	public static final Map<String, String> NAMES = names();

	/** At most this many of one item per booking (and the highest limit). */
	public static final int MAX_QUANTITY = 20;

	private static Map<String, String> names() {
		Map<String, String> names = new LinkedHashMap<>();
		names.put("booster", "Booster seat");
		names.put("child_seat", "Child seat");
		return java.util.Collections.unmodifiableMap(names);
	}

	public static List<String> kinds() {
		return List.copyOf(NAMES.keySet());
	}

	public static String name(String kind) {
		return NAMES.getOrDefault(kind, kind);
	}

}
