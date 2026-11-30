package ma.atlaswings.backoffice.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.user.User;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates and checks one-time password reset tokens (see {@link OneTimeTokens}). A user
 * has at most one token: a new one deletes the older ones, and using a token deletes it.
 */
@Service
public class PasswordResetTokens {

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
		String rawToken = OneTimeTokens.newRawToken();
		Instant now = this.clock.instant();
		this.tokens.save(new PasswordResetToken(user, OneTimeTokens.hash(rawToken), now.plus(this.ttl), now));
		return rawToken;
	}

	/** A known, not expired token of a user who can log in. */
	@Transactional(readOnly = true)
	public Optional<PasswordResetToken> findValid(String rawToken) {
		if (!OneTimeTokens.looksValid(rawToken)) {
			return Optional.empty();
		}
		Instant now = this.clock.instant();
		return this.tokens.findByTokenHash(OneTimeTokens.hash(rawToken))
			.filter((token) -> token.getExpiresAt().isAfter(now))
			.filter((token) -> token.getUser().canLogIn());
	}

	/** Deletes all tokens of the user (after a token is used). */
	@Transactional
	public void deleteAll(User user) {
		this.tokens.deleteAllByUserId(user.getId());
	}

}
