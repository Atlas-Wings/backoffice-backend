package ma.atlaswings.backoffice.user;

/**
 * User roles, exactly one per user. OWNER: everything. MANAGER: the office, manages
 * FLEET users. FLEET: drivers and cars, only their own trips.
 */
public enum Role {

	OWNER, MANAGER, FLEET

}
