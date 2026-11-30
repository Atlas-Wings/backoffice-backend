package ma.atlaswings.backoffice.auth;

/** What happened, in the login history (table login_events). */
public enum LoginEvent {

	/** Right password, logged in. */
	LOGIN_SUCCESS,
	/** Wrong password. */
	LOGIN_FAILED,
	/** Wrong password that locked the account (the 5th in a row). */
	ACCOUNT_LOCKED,
	/** Login tried while the account is locked. */
	LOGIN_BLOCKED,
	/** Logged out of this session. */
	LOGOUT,
	/** Logged out of every session. */
	LOGOUT_ALL,
	/** A reset link was emailed. */
	PASSWORD_RESET_REQUESTED,
	/** The password was changed with a reset link (every session logged out). */
	PASSWORD_RESET

}
