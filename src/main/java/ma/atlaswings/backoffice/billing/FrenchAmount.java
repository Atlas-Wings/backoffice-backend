package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * An amount in French words, for "Arrêté la présente facture à la somme de" (traditional spelling): 4785 MAD →
 * "Quatre mille sept cent quatre-vingt-cinq dirhams", 12.50 EUR → "Douze euros et cinquante centimes".
 */
final class FrenchAmount {

	private static final String[] UNITS = { "zéro", "un", "deux", "trois", "quatre", "cinq", "six", "sept", "huit",
			"neuf", "dix", "onze", "douze", "treize", "quatorze", "quinze", "seize", "dix-sept", "dix-huit",
			"dix-neuf" };

	private static final String[] TENS = { "", "", "vingt", "trente", "quarante", "cinquante", "soixante" };

	private FrenchAmount() {
	}

	/** The amount (rounded to cents) with its currency (EUR, MAD; else the code itself), first letter upper case. */
	static String of(BigDecimal amount, String currency) {
		BigDecimal v = amount.abs().setScale(2, RoundingMode.HALF_UP);
		long whole = v.longValue();
		int cents = v.remainder(BigDecimal.ONE).movePointRight(2).intValue();
		String[] unit = switch (currency) {
			case "EUR" -> new String[] { "euro", "euros" };
			case "MAD" -> new String[] { "dirham", "dirhams" };
			default -> new String[] { currency, currency };
		};
		StringBuilder out = new StringBuilder();
		if (whole > 0 || cents == 0) {
			out.append(words(whole)).append(' ');
			// "un million d'euros", "deux millions de dirhams"
			if (whole >= 1_000_000 && whole % 1_000_000 == 0) {
				out.append(startsWithVowel(unit[1]) ? "d'" : "de ");
			}
			out.append((whole > 1) ? unit[1] : unit[0]);
		}
		if (cents > 0) {
			if (whole > 0) {
				out.append(" et ");
			}
			out.append(words(cents)).append(' ').append((cents > 1) ? "centimes" : "centime");
		}
		String text = (amount.signum() < 0 ? "moins " : "") + out;
		return Character.toUpperCase(text.charAt(0)) + text.substring(1);
	}

	/** A whole number in words ("quatre-vingts", "deux cents", "deux cent mille", "vingt et un"). */
	static String words(long n) {
		if (n < 0) {
			throw new IllegalArgumentException("negative");
		}
		if (n == 0) {
			return UNITS[0];
		}
		StringBuilder out = new StringBuilder();
		long billions = n / 1_000_000_000L;
		long millions = (n / 1_000_000L) % 1000;
		long thousands = (n / 1000) % 1000;
		int rest = (int) (n % 1000);
		if (billions > 0) {
			append(out, below1000((int) billions, true) + ((billions > 1) ? " milliards" : " milliard"));
		}
		if (millions > 0) {
			append(out, below1000((int) millions, true) + ((millions > 1) ? " millions" : " million"));
		}
		if (thousands > 0) {
			// "mille" never takes "un" or "s"; "cent"/"vingt" before it stay singular.
			append(out, (thousands == 1) ? "mille" : below1000((int) thousands, false) + " mille");
		}
		if (rest > 0) {
			append(out, below1000(rest, true));
		}
		return out.toString();
	}

	private static void append(StringBuilder out, String part) {
		if (out.length() > 0) {
			out.append(' ');
		}
		out.append(part);
	}

	/** 1..999; plural = whether "cents"/"quatre-vingts" may take their "s" (not before "mille"). */
	private static String below1000(int n, boolean plural) {
		int hundreds = n / 100;
		int rest = n % 100;
		StringBuilder out = new StringBuilder();
		if (hundreds > 0) {
			if (hundreds > 1) {
				out.append(UNITS[hundreds]).append(' ');
			}
			out.append("cent");
			if (hundreds > 1 && rest == 0 && plural) {
				out.append('s');
			}
		}
		if (rest > 0) {
			append(out, below100(rest, plural));
		}
		return out.toString();
	}

	private static String below100(int n, boolean plural) {
		if (n < 20) {
			return UNITS[n];
		}
		int tens = n / 10;
		int unit = n % 10;
		if (tens == 7 || tens == 9) {
			// 70–79 = soixante + 10..19, 90–99 = quatre-vingt + 10..19
			String base = (tens == 7) ? "soixante" : "quatre-vingt";
			return (tens == 7 && unit == 1) ? base + " et onze" : base + "-" + UNITS[10 + unit];
		}
		if (tens == 8) {
			return (unit == 0) ? (plural ? "quatre-vingts" : "quatre-vingt") : "quatre-vingt-" + UNITS[unit];
		}
		if (unit == 0) {
			return TENS[tens];
		}
		return (unit == 1) ? TENS[tens] + " et un" : TENS[tens] + "-" + UNITS[unit];
	}

	private static boolean startsWithVowel(String word) {
		return !word.isEmpty() && "aeiouyé".indexOf(Character.toLowerCase(word.charAt(0))) >= 0;
	}

}
