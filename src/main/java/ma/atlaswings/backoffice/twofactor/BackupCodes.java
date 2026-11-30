package ma.atlaswings.backoffice.twofactor;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 10 single-use backup codes per user (ACC-13), like {@code k7m2-x9qp}. Stored hashed
 * (Argon2); shown once when made. A new set replaces the old one.
 */
@Service
public class BackupCodes {

	public static final int COUNT = 10;

	private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";

	private static final int HALF = 4;

	private final SecureRandom random = new SecureRandom();

	private final BackupCodeRepository codes;

	private final PasswordEncoder encoder;

	private final Clock clock;

	public BackupCodes(BackupCodeRepository codes, PasswordEncoder encoder, Clock clock) {
		this.codes = codes;
		this.encoder = encoder;
		this.clock = clock;
	}

	/** Replaces the user's codes. @return the new plain codes (shown once, never stored) */
	@Transactional
	public List<String> regenerate(UUID userId) {
		this.codes.deleteAllByUserId(userId);
		List<String> plain = new ArrayList<>(COUNT);
		for (int i = 0; i < COUNT; i++) {
			String code = randomPart() + "-" + randomPart();
			plain.add(code);
			this.codes.save(new BackupCode(userId, this.encoder.encode(normalize(code)), this.clock.instant()));
		}
		return plain;
	}

	/** Uses up a matching unused code. @return false if no unused code matches */
	@Transactional
	public boolean use(UUID userId, String code) {
		String normalized = normalize(code);
		if (normalized.length() != HALF * 2) {
			return false;
		}
		for (BackupCode candidate : this.codes.findByUserIdAndUsedAtIsNull(userId)) {
			if (this.encoder.matches(normalized, candidate.getCodeHash())) {
				candidate.markUsed(this.clock.instant());
				return true;
			}
		}
		return false;
	}

	@Transactional(readOnly = true)
	public long remaining(UUID userId) {
		return this.codes.countByUserIdAndUsedAtIsNull(userId);
	}

	@Transactional
	public void deleteAll(UUID userId) {
		this.codes.deleteAllByUserId(userId);
	}

	private String randomPart() {
		StringBuilder part = new StringBuilder(HALF);
		for (int i = 0; i < HALF; i++) {
			part.append(ALPHABET.charAt(this.random.nextInt(ALPHABET.length())));
		}
		return part.toString();
	}

	/** Lowercase, no spaces or dashes. */
	static String normalize(String code) {
		return (code != null) ? code.toLowerCase(Locale.ROOT).replaceAll("[\s-]", "") : "";
	}

}
