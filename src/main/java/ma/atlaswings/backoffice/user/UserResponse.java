package ma.atlaswings.backoffice.user;

import java.time.Instant;
import java.util.UUID;

/**
 * A user as Owners and Managers see it.
 * @param fleetType null unless the role is FLEET
 * @param invitedBy null for the bootstrap OWNER
 * @param activatedAt null while the invite is pending
 */
public record UserResponse(UUID id, String email, String displayName, Role role, FleetType fleetType,
		UserStatus status, boolean enabled, Inviter invitedBy, Instant invitedAt, Instant activatedAt,
		Instant lastLoginAt, Instant createdAt, boolean twoFactorRequired, boolean twoFactorEnabled) {

	public static UserResponse from(User user) {
		User inviter = user.getInvitedBy();
		return new UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
				user.getFleetType(), user.status(), user.isEnabled(),
				(inviter != null) ? new Inviter(inviter.getId(), inviter.getDisplayName()) : null, user.getInvitedAt(),
				user.getActivatedAt(), user.getLastLoginAt(), user.getCreatedAt(), user.isTwoFactorRequired(),
				user.isTwoFactorEnabled());
	}

	public record Inviter(UUID id, String displayName) {
	}

}
