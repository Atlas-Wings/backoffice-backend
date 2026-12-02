package ma.atlaswings.backoffice.twofactor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;

import ma.atlaswings.backoffice.config.AppProperties;
import org.junit.jupiter.api.Test;

/** AES-GCM for TOTP secrets; the key is required in prod. */
class SecretCipherTests {

	private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

	@Test
	void encryptsAndDecrypts() {
		SecretCipher cipher = new SecretCipher(properties(KEY, true));
		byte[] secret = "12345678901234567890".getBytes(StandardCharsets.UTF_8);
		String stored = cipher.encrypt(secret);
		assertThat(stored).isNotEqualTo(cipher.encrypt(secret));
		assertThat(cipher.decrypt(stored)).isEqualTo(secret);
	}

	@Test
	void anotherKeyCannotDecrypt() {
		String stored = new SecretCipher(properties(KEY, true)).encrypt(new byte[20]);
		String otherKey = Base64.getEncoder().encodeToString("abcdefghijklmnopqrstuvwxyz012345".getBytes());
		assertThatIllegalStateException().isThrownBy(() -> new SecretCipher(properties(otherKey, true)).decrypt(stored));
	}

	@Test
	void keyIsRequiredInProdAndMustBe32Bytes() {
		assertThatIllegalStateException().isThrownBy(() -> new SecretCipher(properties("", true)))
			.withMessageContaining("APP_TOTP_ENCRYPTION_KEY");
		assertThatIllegalStateException()
			.isThrownBy(() -> new SecretCipher(properties(Base64.getEncoder().encodeToString(new byte[16]), true)))
			.withMessageContaining("32 bytes");
		assertThatIllegalStateException().isThrownBy(() -> new SecretCipher(properties("not base64!!", true)));
		assertThatIllegalStateException().isThrownBy(() -> new AppProperties.TwoFactor("${APP_TOTP_ENCRYPTION_KEY}",
				true, "Atlas Wings", Duration.ofMinutes(10)));
		// Locally an empty key is allowed (random key for this run).
		assertThat(new SecretCipher(properties("", false)).encrypt(new byte[20])).isNotBlank();
	}

	@Test
	void totpMatchesTheRfc6238TestVector() {
		// RFC 6238 appendix B, SHA1, T = 59 s -> step 1, 8 digits 94287082 -> 6 digits 287082.
		byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
		assertThat(Totp.code(secret, 1)).isEqualTo("287082");
		assertThat(Totp.fromBase32(Totp.base32(secret))).isEqualTo(secret);
	}

	private static AppProperties properties(String key, boolean required) {
		return new AppProperties("http://localhost:3000", new AppProperties.Mail("x@example.test", "", false),
				new AppProperties.Bootstrap("a@example.test", Path.of("target/x.txt")),
				new AppProperties.Auth(5, Duration.ofMinutes(15), Duration.ofHours(1), Duration.ofDays(7),
						Duration.ofHours(12), 3, Duration.ofMinutes(15)),
				new AppProperties.TwoFactor(key, required, "Atlas Wings", Duration.ofMinutes(10)));
	}

}
