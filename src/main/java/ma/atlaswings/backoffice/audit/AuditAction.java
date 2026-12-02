package ma.atlaswings.backoffice.audit;

/**
 * What happened (ACC-18). Later modules add their own actions here. The code is stored as
 * text, so renaming one breaks old rows: only add.
 */
public enum AuditAction {

	// ACCESS
	LOGIN_SUCCESS(AuditCategory.ACCESS),
	/** Wrong password or wrong 2FA code ({@code newValue.reason}). */
	LOGIN_FAILED(AuditCategory.ACCESS),
	/** The 5th wrong try locked the account. */
	ACCOUNT_LOCKED(AuditCategory.ACCESS),
	/** Login tried while locked. */
	LOGIN_BLOCKED(AuditCategory.ACCESS),
	LOGOUT(AuditCategory.ACCESS),
	LOGOUT_ALL(AuditCategory.ACCESS),
	/** The user signed out all their other sessions in one go ({@code newValue.count}). */
	LOGOUT_OTHERS(AuditCategory.ACCESS),
	/** The user signed out one of their other sessions (active sessions list). */
	SESSION_REVOKED(AuditCategory.ACCESS),
	PASSWORD_RESET_REQUESTED(AuditCategory.ACCESS),
	PASSWORD_RESET(AuditCategory.ACCESS),
	/** The user set up the authenticator app (2FA on). */
	TWO_FACTOR_ENABLED(AuditCategory.ACCESS),
	/** The user turned their 2FA off. */
	TWO_FACTOR_DISABLED(AuditCategory.ACCESS),
	BACKUP_CODES_REGENERATED(AuditCategory.ACCESS),

	// USERS
	USER_INVITED(AuditCategory.USERS),
	INVITE_RESENT(AuditCategory.USERS),
	INVITE_CANCELLED(AuditCategory.USERS),
	/** The invite was accepted. */
	USER_ACTIVATED(AuditCategory.USERS),
	USER_DISABLED(AuditCategory.USERS),
	USER_ENABLED(AuditCategory.USERS),
	ROLE_CHANGED(AuditCategory.USERS),
	/** The OWNER turned "2FA required" on or off for a user. */
	TWO_FACTOR_REQUIRED_CHANGED(AuditCategory.USERS),
	/** The OWNER removed a user's 2FA. */
	TWO_FACTOR_RESET(AuditCategory.USERS),
	/** The OWNER turned "forgot password allowed" on or off for a user. */
	PASSWORD_RESET_ALLOWED_CHANGED(AuditCategory.USERS),
	/** First OWNER created at startup (actor SYSTEM). */
	OWNER_CREATED(AuditCategory.USERS);

	private final AuditCategory category;

	AuditAction(AuditCategory category) {
		this.category = category;
	}

	public AuditCategory category() {
		return this.category;
	}

}
