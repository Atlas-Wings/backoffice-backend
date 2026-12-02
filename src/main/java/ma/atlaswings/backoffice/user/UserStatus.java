package ma.atlaswings.backoffice.user;

/** Status shown in the API. Derived from enabled, activated_at and the invite expiry (not stored). */
public enum UserStatus {

	/** Invited, has not accepted yet (no password); the link still works. */
	INVITED,
	/** Invited, has not accepted, and the link is too old. A resend gives a new link. */
	INVITE_EXPIRED,
	/** Accepted the invite, can log in. */
	ACTIVE,
	/** Turned off by an Owner or Manager. Never deleted. */
	DISABLED

}
