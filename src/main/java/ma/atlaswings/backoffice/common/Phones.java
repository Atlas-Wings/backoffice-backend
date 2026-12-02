package ma.atlaswings.backoffice.common;

import java.util.List;

import org.springframework.http.HttpStatus;

/**
 * Phone numbers are stored normalised: an optional leading + then 8 to 15 digits. Spaces,
 * dashes, dots and brackets are removed ("+212 6 12-34-56-78" becomes "+212612345678").
 */
public final class Phones {

	static final int MIN_DIGITS = 8;

	static final int MAX_DIGITS = 15;

	private Phones() {
	}

	/**
	 * @return the normalised number, or null when the input is null or blank
	 * @throws ApiException 400 {@code invalid_phone} for letters or other signs, a + that is
	 * not first, or fewer than 8 or more than 15 digits
	 */
	public static String normalize(String phone) {
		if (phone == null || phone.isBlank()) {
			return null;
		}
		String trimmed = phone.trim();
		boolean plus = trimmed.startsWith("+");
		String rest = plus ? trimmed.substring(1) : trimmed;
		if (!rest.matches("[0-9 .()-]+")) {
			throw invalid();
		}
		String digits = rest.replaceAll("[^0-9]", "");
		if (digits.length() < MIN_DIGITS || digits.length() > MAX_DIGITS) {
			throw invalid();
		}
		return plus ? "+" + digits : digits;
	}

	private static ApiException invalid() {
		return ApiException.badRequest("invalid_phone", "The phone number is not valid",
				List.of("phone: an optional + then 8 to 15 digits (spaces, dashes, dots and brackets are allowed)"));
	}

}
