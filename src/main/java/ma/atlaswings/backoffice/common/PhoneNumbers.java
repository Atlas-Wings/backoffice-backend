package ma.atlaswings.backoffice.common;

import java.util.Optional;
import java.util.regex.Pattern;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;

/**
 * Checks a phone number typed in international form ("+", country code, number) with
 * libphonenumber, and gives it back as E.164 ("+212650123456"). Used for the help WhatsApp
 * number of the booking form and for the phone of a booking request.
 */
public final class PhoneNumbers {

	private static final PhoneNumberUtil UTIL = PhoneNumberUtil.getInstance();

	/** Longer input is refused before parsing. */
	private static final int MAX_INPUT = 40;

	/** What people type between digits: spaces, dashes, dots and brackets. */
	private static final Pattern SEPARATORS = Pattern.compile("[\\s\\u00A0\\-.()]");

	/** Only "+" and digits are left to parse (no letters, no extensions). */
	private static final Pattern PLUS_DIGITS = Pattern.compile("\\+[0-9]{4,17}");

	private PhoneNumbers() {
	}

	/**
	 * @param input a number with its country code, like "+212 650-123456" or "00212650123456"
	 * @return the number as E.164, or empty when it is not a valid number for its country
	 */
	public static Optional<String> toE164(String input) {
		if (input == null || input.length() > MAX_INPUT) {
			return Optional.empty();
		}
		String compact = SEPARATORS.matcher(input).replaceAll("");
		if (compact.startsWith("00")) {
			compact = "+" + compact.substring(2);
		}
		if (!PLUS_DIGITS.matcher(compact).matches()) {
			return Optional.empty();
		}
		try {
			PhoneNumber number = UTIL.parse(compact, "ZZ");
			return UTIL.isValidNumber(number)
					? Optional.of(UTIL.format(number, PhoneNumberUtil.PhoneNumberFormat.E164)) : Optional.empty();
		}
		catch (NumberParseException ex) {
			return Optional.empty();
		}
	}

}
