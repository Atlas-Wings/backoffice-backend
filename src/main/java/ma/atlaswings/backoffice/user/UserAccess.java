package ma.atlaswings.backoffice.user;

/**
 * Who may see and manage whom (deny by default):
 * <ul>
 * <li>OWNER: sees everyone; manages (disable, enable, invites) MANAGER and FLEET users;
 * changes roles; invites MANAGER and FLEET.</li>
 * <li>MANAGER: sees and manages FLEET users only; invites FLEET only.</li>
 * <li>FLEET: sees and manages nobody.</li>
 * <li>Nobody manages an OWNER or themself here: the OWNER can never be disabled or
 * demoted. Nobody can invite or promote to OWNER in v1.</li>
 * </ul>
 */
public final class UserAccess {

	private UserAccess() {
	}

	public static boolean canSee(User actor, User target) {
		return switch (actor.getRole()) {
			case OWNER -> true;
			case MANAGER -> target.getRole() == Role.FLEET;
			case FLEET -> false;
		};
	}

	public static boolean canManage(User actor, User target) {
		if (actor.getId().equals(target.getId()) || target.getRole() == Role.OWNER) {
			return false;
		}
		return canSee(actor, target);
	}

	public static boolean canInvite(User actor, Role role) {
		return switch (actor.getRole()) {
			case OWNER -> role == Role.MANAGER || role == Role.FLEET;
			case MANAGER -> role == Role.FLEET;
			case FLEET -> false;
		};
	}

	public static boolean canChangeRole(User actor, User target, Role newRole) {
		return actor.getRole() == Role.OWNER && canManage(actor, target) && newRole != Role.OWNER;
	}

}
