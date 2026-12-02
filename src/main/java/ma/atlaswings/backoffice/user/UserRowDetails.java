package ma.atlaswings.backoffice.user;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditEntryResponse;
import ma.atlaswings.backoffice.audit.AuditQueryService;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.twofactor.BackupCodes;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What an opened row of the Users table shows. Same visibility as the user itself
 * ({@link UserAccess}). Last device, IP and backup codes left are for the OWNER only.
 */
@Service
public class UserRowDetails {

	static final int RECENT_ACTIONS = 3;

	private final UserRepository users;

	private final AuditQueryService audit;

	private final BackupCodes backupCodes;

	private final JdbcTemplate jdbc;

	private final Clock clock;

	public UserRowDetails(UserRepository users, AuditQueryService audit, BackupCodes backupCodes,
			JdbcTemplate jdbc, Clock clock) {
		this.users = users;
		this.audit = audit;
		this.backupCodes = backupCodes;
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** @throws ApiException 404 {@code user_not_found} if the actor may not see the user */
	@Transactional(readOnly = true)
	public UserDetailsResponse details(UUID actorId, UUID id) {
		User actor = this.users.findById(actorId).orElseThrow(ApiException::unauthorized);
		User user = this.users.findById(id)
			.filter((candidate) -> UserAccess.canSee(actor, candidate))
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "User not found"));
		boolean owner = actor.getRole() == Role.OWNER;
		Instant now = this.clock.instant();

		UserDetailsResponse.TwoFactor twoFactor = new UserDetailsResponse.TwoFactor(user.isTwoFactorEnabled(),
				user.isTwoFactorRequired(), user.isTwoFactorEnabled() ? "TOTP" : null, user.getTwoFactorEnabledAt(),
				(owner && user.isTwoFactorEnabled()) ? this.backupCodes.remaining(user.getId()) : null);

		UserDetailsResponse.LastLogin lastLogin = null;
		if (user.getLastLoginAt() != null) {
			lastLogin = owner ? lastLoginWithDevice(user)
					: new UserDetailsResponse.LastLogin(user.getLastLoginAt(), null, null);
		}

		UserDetailsResponse.Invite invite = null;
		if (user.isPendingInvite()) {
			User inviter = user.getInvitedBy();
			invite = new UserDetailsResponse.Invite(user.getCreatedAt(), user.getInvitedAt(),
					user.getInviteExpiresAt(), user.isInviteExpired(now),
					(inviter != null) ? new UserResponse.Inviter(inviter.getId(), inviter.getDisplayName()) : null,
					user.getInviteSentCount());
		}

		List<AuditEntryResponse> recent = this.audit
			.search(actorId, user.getId(), null, null, null, null, null, null, 0, RECENT_ACTIONS)
			.items()
			.stream()
			.map((entry) -> owner ? entry : withoutDevice(entry))
			.toList();

		return new UserDetailsResponse(UserResponse.from(user, now), twoFactor, lastLogin, invite, recent);
	}

	/** At, IP and browser of the last successful login (from the action log). */
	private UserDetailsResponse.LastLogin lastLoginWithDevice(User user) {
		return this.jdbc.query("""
				SELECT client_ip, user_agent FROM audit_log
				WHERE actor_id = ? AND action = ?
				ORDER BY created_at DESC, id DESC LIMIT 1""",
				(row, n) -> new UserDetailsResponse.LastLogin(user.getLastLoginAt(), row.getString("client_ip"),
						row.getString("user_agent")),
				user.getId(), AuditAction.LOGIN_SUCCESS.name())
			.stream()
			.findFirst()
			.orElseGet(() -> new UserDetailsResponse.LastLogin(user.getLastLoginAt(), null, null));
	}

	/** Managers do not get IPs and browsers. */
	private static AuditEntryResponse withoutDevice(AuditEntryResponse entry) {
		return new AuditEntryResponse(entry.id(), entry.at(), entry.actor(), entry.action(), entry.category(),
				entry.targetType(), entry.targetId(), entry.oldValue(), entry.newValue(), null, null, null);
	}

}
