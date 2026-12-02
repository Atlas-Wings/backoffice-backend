package ma.atlaswings.backoffice.user;

import java.time.Instant;
import java.util.UUID;

/**
 * A user as Owners and Managers see it.
 * @param fleetType null unless the role is FLEET
 * @param invitedBy null for the bootstrap OWNER
 * @param invitedAt when the invite was last sent (null for the bootstrap OWNER)
 * @param activatedAt null while the invite is pending
 * @param inviteExpiresAt when the last invite link stops working (null if never invited)
 * @param inviteSentCount how many times the invite was sent (0 if never invited)
 * @param passwordResetAllowed false = "forgot password" sends this user nothing (set by the OWNER)
 * @param phone optional, normalised: an optional + then 8 to 15 digits (null if none)
 */
public record UserResponse(UUID id, String email, String displayName, Role role, FleetType fleetType,
		UserStatus status, boolean enabled, Inviter invitedBy, Instant invitedAt, Instant activatedAt,
		Instant lastLoginAt, Instant createdAt, boolean twoFactorRequired, boolean twoFactorEnabled,
		Instant inviteExpiresAt, int inviteSentCount, boolean passwordResetAllowed, String phone) {

	public static UserResponse from(User user, Instant now) {
		User inviter = user.getInvitedBy();
		return new UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
				user.getFleetType(), user.status(now), user.isEnabled(),
				(inviter != null) ? new Inviter(inviter.getId(), inviter.getDisplayName()) : null, user.getInvitedAt(),
				user.getActivatedAt(), user.getLastLoginAt(), user.getCreatedAt(), user.isTwoFactorRequired(),
				user.isTwoFactorEnabled(), user.getInviteExpiresAt(), user.getInviteSentCount(),
				user.isPasswordResetAllowed(), user.getPhone());
	}

	public record Inviter(UUID id, String displayName) {
	}

}
