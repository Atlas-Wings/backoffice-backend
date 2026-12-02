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
 * Creates and checks one-time invite tokens (see {@link OneTimeTokens}), valid 7 days. A
 * user has at most one: a new one (resend) kills the old one, accepting deletes it.
 */
@Service
public class InvitationTokens {

	private final InvitationTokenRepository tokens;

	private final Duration ttl;

	private final Clock clock;

	public InvitationTokens(InvitationTokenRepository tokens, AppProperties properties, Clock clock) {
		this.tokens = tokens;
		this.ttl = properties.auth().inviteTokenTtl();
		this.clock = clock;
	}

	/**
	 * Also marks the invite as sent on the user (new expiry, one more send).
	 * @return the raw token, to put in the email link (it is not stored)
	 */
	@Transactional
	public String issue(User user) {
		this.tokens.deleteAllByUserId(user.getId());
		String rawToken = OneTimeTokens.newRawToken();
		Instant now = this.clock.instant();
		Instant expiresAt = now.plus(this.ttl);
		this.tokens.save(new InvitationToken(user, OneTimeTokens.hash(rawToken), expiresAt, now));
		user.inviteSent(now, expiresAt);
		return rawToken;
	}

	/** A known, not expired token of a pending, enabled invite. */
	@Transactional(readOnly = true)
	public Optional<InvitationToken> findValid(String rawToken) {
		if (!OneTimeTokens.looksValid(rawToken)) {
			return Optional.empty();
		}
		Instant now = this.clock.instant();
		return this.tokens.findByTokenHash(OneTimeTokens.hash(rawToken))
			.filter((token) -> token.getExpiresAt().isAfter(now))
			.filter((token) -> token.getUser().isPendingInvite() && token.getUser().isEnabled());
	}

	@Transactional
	public void deleteAll(User user) {
		this.tokens.deleteAllByUserId(user.getId());
	}

	public Duration ttl() {
		return this.ttl;
	}

}
