package ma.atlaswings.backoffice.twofactor;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.OptionalLong;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

/**
 * TOTP codes (RFC 6238): HMAC-SHA1, 30-second steps, 6 digits. A code is accepted for the
 * current step and one step before or after (clock drift).
 */
@Component
public class Totp {

	public static final int PERIOD_SECONDS = 30;

	public static final int DIGITS = 6;

	private static final int ALLOWED_DRIFT_STEPS = 1;

	private final Clock clock;

	public Totp(Clock clock) {
		this.clock = clock;
	}

	public long currentStep() {
		return Math.floorDiv(this.clock.millis() / 1000, PERIOD_SECONDS);
	}

	/**
	 * @param lastUsedStep the last step that was used (a code cannot be used twice), or null
	 * @return the matching step, or empty if the code is wrong (or already used)
	 */
	public OptionalLong verify(byte[] secret, String code, Long lastUsedStep) {
		if (code == null) {
			return OptionalLong.empty();
		}
		String digits = code.replace(" ", "");
		if (!digits.matches("\\d{" + DIGITS + "}")) {
			return OptionalLong.empty();
		}
		long now = currentStep();
		for (long step = now - ALLOWED_DRIFT_STEPS; step <= now + ALLOWED_DRIFT_STEPS; step++) {
			boolean unused = lastUsedStep == null || step > lastUsedStep;
			if (unused && MessageDigest.isEqual(code(secret, step).getBytes(), digits.getBytes())) {
				return OptionalLong.of(step);
			}
		}
		return OptionalLong.empty();
	}

	/** The code for one 30-second step. */
	public static String code(byte[] secret, long step) {
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(secret, "HmacSHA1"));
			byte[] hash = mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(step).array());
			int offset = hash[hash.length - 1] & 0x0F;
			int binary = ((hash[offset] & 0x7F) << 24) | ((hash[offset + 1] & 0xFF) << 16)
					| ((hash[offset + 2] & 0xFF) << 8) | (hash[offset + 3] & 0xFF);
			return String.format("%0" + DIGITS + "d", binary % 1_000_000);
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("HmacSHA1 is not available", ex);
		}
	}

	public static String base32(byte[] secret) {
		return Base32.encode(secret);
	}

	public static byte[] fromBase32(String secret) {
		return Base32.decode(secret);
	}

}
