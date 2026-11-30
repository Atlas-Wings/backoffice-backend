package ma.atlaswings.backoffice.twofactor;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import ma.atlaswings.backoffice.config.AppProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Encrypts TOTP secrets at rest with AES-256-GCM. Key: {@code APP_TOTP_ENCRYPTION_KEY}
 * (base64, 32 bytes). Stored text: base64(12-byte IV + ciphertext + tag).
 * <p>
 * Required in prod. Locally, an empty key means a random key for this run only (2FA set up
 * locally stops working after a restart).
 */
@Component
public class SecretCipher {

	private static final Logger logger = LoggerFactory.getLogger(SecretCipher.class);

	private static final int KEY_BYTES = 32;

	private static final int IV_BYTES = 12;

	private static final int TAG_BITS = 128;

	private final SecureRandom random = new SecureRandom();

	private final SecretKey key;

	public SecretCipher(AppProperties properties) {
		AppProperties.TwoFactor settings = properties.twoFactor();
		String encoded = settings.encryptionKey();
		if (encoded == null || encoded.isBlank()) {
			if (settings.requireEncryptionKey()) {
				throw new IllegalStateException("APP_TOTP_ENCRYPTION_KEY must be set (base64 of 32 random bytes)");
			}
			logger.warn("APP_TOTP_ENCRYPTION_KEY is empty: using a random key for this run only (local dev).");
			byte[] bytes = new byte[KEY_BYTES];
			this.random.nextBytes(bytes);
			this.key = new SecretKeySpec(bytes, "AES");
			return;
		}
		byte[] bytes;
		try {
			bytes = Base64.getDecoder().decode(encoded.trim());
		}
		catch (IllegalArgumentException ex) {
			throw new IllegalStateException("APP_TOTP_ENCRYPTION_KEY is not valid base64");
		}
		if (bytes.length != KEY_BYTES) {
			throw new IllegalStateException("APP_TOTP_ENCRYPTION_KEY must be 32 bytes (got " + bytes.length + ")");
		}
		this.key = new SecretKeySpec(bytes, "AES");
	}

	public String encrypt(byte[] plain) {
		try {
			byte[] iv = new byte[IV_BYTES];
			this.random.nextBytes(iv);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, this.key, new GCMParameterSpec(TAG_BITS, iv));
			byte[] encrypted = cipher.doFinal(plain);
			return Base64.getEncoder().encodeToString(ByteBuffer.allocate(IV_BYTES + encrypted.length)
				.put(iv)
				.put(encrypted)
				.array());
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("Could not encrypt", ex);
		}
	}

	public byte[] decrypt(String stored) {
		try {
			byte[] all = Base64.getDecoder().decode(stored);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, this.key, new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
			return cipher.doFinal(all, IV_BYTES, all.length - IV_BYTES);
		}
		catch (GeneralSecurityException | IllegalArgumentException ex) {
			throw new IllegalStateException("Could not decrypt a TOTP secret (wrong APP_TOTP_ENCRYPTION_KEY?)", ex);
		}
	}

}
