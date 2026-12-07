package ma.atlaswings.backoffice.audit;

/** Action log categories. A MANAGER only sees OPERATIONS (ACC-22). */
public enum AuditCategory {

	/** Logins, logouts, passwords, two-factor. */
	ACCESS,
	/** Invites, roles, disable/enable, 2FA rules set by the OWNER. */
	USERS,
	/** Day-to-day work (bookings, payments...): later modules. */
	OPERATIONS,
	/** Configuration (Module 2): categories, brands, channels, form settings. OWNER only. */
	CONFIG,
	/** Products (Module 3): created and edited by the OWNER and MANAGERs. */
	PRODUCTS

}
