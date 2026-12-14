package ma.atlaswings.backoffice.product;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Colours of labels and destinations (batch 5): a named colour, or a custom hex colour saved as
 * {@code #rrggbb} (lower case; "#RGB", "rrggbb" and upper case are accepted and normalised).
 */
public final class TagColours {

	public static final List<String> NAMED = List.of("gray", "red", "orange", "amber", "green", "teal", "blue",
			"violet", "pink");

	/** The reason given for a bad colour (after "colour: "). */
	public static final String RULE = "one of " + String.join(", ", NAMED) + ", or a hex colour like #b4461f";

	private static final Pattern HEX = Pattern.compile("^#?([0-9a-f]{3}|[0-9a-f]{6})$");

	private TagColours() {
	}

	/** The colour to save, or null when not valid. */
	public static String normalize(String raw) {
		if (raw == null) {
			return null;
		}
		String text = raw.strip().toLowerCase(Locale.ROOT);
		if (NAMED.contains(text)) {
			return text;
		}
		Matcher matcher = HEX.matcher(text);
		if (!matcher.matches()) {
			return null;
		}
		String digits = matcher.group(1);
		if (digits.length() == 3) {
			digits = "" + digits.charAt(0) + digits.charAt(0) + digits.charAt(1) + digits.charAt(1)
					+ digits.charAt(2) + digits.charAt(2);
		}
		return "#" + digits;
	}

}
