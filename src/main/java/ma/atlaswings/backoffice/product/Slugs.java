package ma.atlaswings.backoffice.product;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The product's website slug (owner, 2026-12-11): lower-case a-z, 0-9 and single hyphens, 3 to
 * 80 characters, unique, not a reserved word. Also used by the V29 migration (no Spring here).
 */
public final class Slugs {

	public static final int MIN = 3;

	public static final int MAX = 80;

	public static final List<String> RESERVED = List.of("new", "edit", "api", "admin", "login", "logout", "search",
			"product", "products", "category", "categories", "book", "booking", "bookings", "cart", "checkout",
			"settings", "public", "static", "assets", "www");

	private static final Pattern VALID = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

	private Slugs() {
	}

	/**
	 * Cleans any text: trimmed, lower case, accents removed, every other character a hyphen,
	 * repeated hyphens merged, none at the ends. Not cut. "" when nothing is left.
	 */
	public static String normalize(String text) {
		if (text == null) {
			return "";
		}
		String plain = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
			.replaceAll("\\p{M}+", "");
		plain = plain.replace("ß", "ss").replace("æ", "ae").replace("œ", "oe").replace("ø", "o").replace("đ", "d")
			.replace("ł", "l");
		return plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
	}

	public static boolean isValid(String slug) {
		return slug != null && slug.length() >= MIN && slug.length() <= MAX && VALID.matcher(slug).matches();
	}

	public static boolean isReserved(String slug) {
		return RESERVED.contains(slug);
	}

	/** A free slug made from a product name: the name cleaned, then -2, -3... when taken or reserved. */
	public static String fromName(String name, Predicate<String> taken) {
		String base = cut(normalize(name), MAX);
		if (base.length() < MIN) {
			base = base.isEmpty() ? "product" : "product-" + base;
		}
		if (!isReserved(base) && !taken.test(base)) {
			return base;
		}
		for (int n = 2;; n++) {
			String suffix = "-" + n;
			String candidate = cut(base, MAX - suffix.length()) + suffix;
			if (!taken.test(candidate)) {
				return candidate;
			}
		}
	}

	/** At most max characters, no hyphen at the end. */
	static String cut(String slug, int max) {
		String cut = (slug.length() > max) ? slug.substring(0, max) : slug;
		return cut.replaceAll("-+$", "");
	}

}
