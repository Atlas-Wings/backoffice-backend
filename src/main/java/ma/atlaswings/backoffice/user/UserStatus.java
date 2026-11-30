package ma.atlaswings.backoffice.user;

/** Status shown in the API. Derived from enabled + activated_at (not stored). */
public enum UserStatus {

	/** Invited, has not accepted yet (no password). */
	INVITED,
	/** Accepted the invite, can log in. */
	ACTIVE,
	/** Turned off by an Owner or Manager. Never deleted. */
	DISABLED

}
