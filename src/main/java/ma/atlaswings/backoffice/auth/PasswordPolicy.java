package ma.atlaswings.backoffice.auth;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import ma.atlaswings.backoffice.common.ApiException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Password rules (ACC-06): 10 to 128 characters, not a common password, not the email.
 * <p>
 * The common passwords are in {@code common-passwords.txt} (one per line, compared
 * without case).
 */
@Component
public class PasswordPolicy {

	public static final int MIN_LENGTH = 10;

	public static final int MAX_LENGTH = 128;

	/** Reason codes sent in the 422 {@code weak_password} answer. */
	public static final String TOO_SHORT = "too_short";

	public static final String TOO_LONG = "too_long";

	public static final String TOO_COMMON = "too_common";

	public static final String SAME_AS_EMAIL = "same_as_email";

	private static final String LIST = "common-passwords.txt";

	private final Set<String> commonPasswords;

	public PasswordPolicy() {
		this.commonPasswords = load();
	}

	public static boolean isTooLong(String password) {
		return password != null && password.length() > MAX_LENGTH;
	}

	/**
	 * @return the broken rules (empty = the password is fine)
	 */
	public List<String> problems(String password, String email) {
		List<String> reasons = new ArrayList<>();
		String value = (password != null) ? password : "";
		if (value.length() < MIN_LENGTH) {
			reasons.add(TOO_SHORT);
		}
		if (value.length() > MAX_LENGTH) {
			reasons.add(TOO_LONG);
		}
		String lower = value.toLowerCase(Locale.ROOT);
		if (this.commonPasswords.contains(lower)) {
			reasons.add(TOO_COMMON);
		}
		if (email != null && lower.equals(email.trim().toLowerCase(Locale.ROOT))) {
			reasons.add(SAME_AS_EMAIL);
		}
		return reasons;
	}

	/**
	 * @throws ApiException 422 {@code weak_password} with the broken rules
	 */
	public void check(String password, String email) {
		List<String> reasons = problems(password, email);
		if (!reasons.isEmpty()) {
			throw ApiException.weakPassword(reasons);
		}
	}

	private static Set<String> load() {
		Set<String> passwords = new HashSet<>();
		try (InputStream in = new ClassPathResource(LIST).getInputStream();
				BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			reader.lines()
				.map(String::trim)
				.filter((line) -> !line.isEmpty() && !line.startsWith("#"))
				.map((line) -> line.toLowerCase(Locale.ROOT))
				.forEach(passwords::add);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not read " + LIST, ex);
		}
		return Set.copyOf(passwords);
	}

}
