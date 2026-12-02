package ma.atlaswings.backoffice.user;

import java.time.Instant;
import java.util.List;

import ma.atlaswings.backoffice.audit.AuditEntryResponse;

/**
 * An opened row of the Users table.
 * @param user the same object as in the list
 * @param lastLogin null if the user never logged in
 * @param invite null unless the invite is pending (INVITED or INVITE_EXPIRED)
 * @param recentActions the last 3 action log entries done by or to this user (newest
 * first, the caller's action log rules apply; no IP or browser for a MANAGER)
 */
public record UserDetailsResponse(UserResponse user, TwoFactor twoFactor, LastLogin lastLogin, Invite invite,
		List<AuditEntryResponse> recentActions) {

	/**
	 * @param method {@code TOTP} (authenticator app) when enabled, else null
	 * @param backupCodesLeft unused backup codes; OWNER only (null for a MANAGER or when
	 * two-factor is off)
	 */
	public record TwoFactor(boolean enabled, boolean required, String method, Instant enabledAt,
			Long backupCodesLeft) {
	}

	/**
	 * @param ip OWNER only (null for a MANAGER)
	 * @param userAgent the browser, raw User-Agent; OWNER only (null for a MANAGER)
	 */
	public record LastLogin(Instant at, String ip, String userAgent) {
	}

	/**
	 * @param firstSentAt when it was first sent
	 * @param lastSentAt when it was last sent (= user.invitedAt)
	 * @param expiresAt when the current link stops working
	 * @param sentBy who invited (the first send)
	 * @param timesSent first send + resends
	 */
	public record Invite(Instant firstSentAt, Instant lastSentAt, Instant expiresAt, boolean expired,
			UserResponse.Inviter sentBy, int timesSent) {
	}

}
