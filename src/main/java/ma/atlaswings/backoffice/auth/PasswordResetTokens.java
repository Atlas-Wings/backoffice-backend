package ma.atlaswings.backoffice.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.user.User;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates and checks one-time password reset tokens.
 * <p>
 * A token is 32 random bytes (base64url). Only its SHA-256 hash is stored. A user has at
 * most one token: a new one deletes the older ones, and using a token deletes it.
 */
@Service
public class PasswordResetTokens {

	private static final int TOKEN_BYTES = 32;

	/** Longer input cannot be one of our tokens; skip hashing it. */
	private static final int MAX_TOKEN_LENGTH = 100;

	private final SecureRandom random = new SecureRandom();

	private final PasswordResetTokenRepository tokens;

	private final Duration ttl;

	private final Clock clock;

	public PasswordResetTokens(PasswordResetTokenRepository tokens, AppProperties properties, Clock clock) {
		this.tokens = tokens;
		this.ttl = properties.auth().resetTokenTtl();
		this.clock = clock;
	}

	/**
	 * Creates a new token for the user and deletes the user's older tokens.
	 * @return the raw token, to put in the email link (it is not stored)
	 */
	@Transactional
	public String issue(User user) {
		this.tokens.deleteAllByUserId(user.getId());
		byte[] bytes = new byte[TOKEN_BYTES];
		this.random.nextBytes(bytes);
		String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		Instant now = this.clock.instant();
		this.tokens.save(new PasswordResetToken(user, hash(rawToken), now.plus(this.ttl), now));
		return rawToken;
	}

	/** A known, not expired token of an enabled user. */
	@Transactional(readOnly = true)
	public Optional<PasswordResetToken> findValid(String rawToken) {
		if (rawToken == null || rawToken.isBlank() || rawToken.length() > MAX_TOKEN_LENGTH) {
			return Optional.empty();
		}
		Instant now = this.clock.instant();
		return this.tokens.findByTokenHash(hash(rawToken))
			.filter((token) -> token.getExpiresAt().isAfter(now))
			.filter((token) -> token.getUser().isEnabled());
	}

	/** Deletes all tokens of the user (after a token is used). */
	@Transactional
	public void deleteAll(User user) {
		this.tokens.deleteAllByUserId(user.getId());
	}

	static String hash(String rawToken) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is not available", ex);
		}
	}

}
