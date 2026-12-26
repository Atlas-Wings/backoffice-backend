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
	/** Forgot password asked for an account where the OWNER turned it off (nothing sent). */
	PASSWORD_RESET_BLOCKED(AuditCategory.ACCESS),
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
	/** The OWNER changed a user's display name and/or email (batch 7): old / new of the changed fields. */
	USER_PROFILE_CHANGED(AuditCategory.USERS),
	/** A manager's permission keys changed (also on invite): new = {permissions, added, removed}. */
	PERMISSIONS_CHANGED(AuditCategory.USERS),
	/** The OWNER turned "2FA required" on or off for a user. */
	TWO_FACTOR_REQUIRED_CHANGED(AuditCategory.USERS),
	/** The OWNER removed a user's 2FA. */
	TWO_FACTOR_RESET(AuditCategory.USERS),
	/** The OWNER turned "forgot password allowed" on or off for a user. */
	PASSWORD_RESET_ALLOWED_CHANGED(AuditCategory.USERS),
	/** First OWNER created at startup (actor SYSTEM). */
	OWNER_CREATED(AuditCategory.USERS),

	// Configuration (Module 2), OWNER only. old/new values in old_value / new_value.
	CATEGORY_CREATED(AuditCategory.CONFIG),
	CATEGORY_UPDATED(AuditCategory.CONFIG),
	CATEGORY_ACTIVATED(AuditCategory.CONFIG),
	CATEGORY_DEACTIVATED(AuditCategory.CONFIG),
	CATEGORIES_REORDERED(AuditCategory.CONFIG),
	/** A category moved to another parent or place (drag and drop). */
	CATEGORY_MOVED(AuditCategory.CONFIG),
	BRAND_CREATED(AuditCategory.CONFIG),
	BRAND_UPDATED(AuditCategory.CONFIG),
	BRAND_LOGO_CHANGED(AuditCategory.CONFIG),
	BRAND_LOGO_REMOVED(AuditCategory.CONFIG),
	/** "Fetch again": the website was read again ({@code newValue}: url, logoUpdated, nameUpdated). */
	BRAND_REFETCHED(AuditCategory.CONFIG),
	BRAND_ACTIVATED(AuditCategory.CONFIG),
	BRAND_DEACTIVATED(AuditCategory.CONFIG),
	CHANNEL_CREATED(AuditCategory.CONFIG),
	CHANNEL_UPDATED(AuditCategory.CONFIG),
	CHANNEL_ACTIVATED(AuditCategory.CONFIG),
	CHANNEL_DEACTIVATED(AuditCategory.CONFIG),
	FORM_SETTINGS_CHANGED(AuditCategory.CONFIG),
	/** The transfer form settings changed (target TRANSFER_SETTINGS): old / new objects. */
	TRANSFER_SETTINGS_CHANGED(AuditCategory.CONFIG),
	/** A booking form type edited (target BOOKING_FORM, id = its key; batch 5). */
	BOOKING_FORM_UPDATED(AuditCategory.CONFIG),
	/** Batch 9: booking forms are created, turned on/off and deleted (target BOOKING_FORM, id = its key). */
	BOOKING_FORM_CREATED(AuditCategory.CONFIG),
	BOOKING_FORM_ACTIVATED(AuditCategory.CONFIG),
	BOOKING_FORM_DEACTIVATED(AuditCategory.CONFIG),
	BOOKING_FORM_DELETED(AuditCategory.CONFIG),
	// Legal pages (target LEGAL_PAGE): title, slug, kind (V56), brand, active; contentChanged on edits.
	// Email templates (batch 22, target EMAIL_TEMPLATE, the key).
	EMAIL_TEMPLATE_SAVED(AuditCategory.CONFIG),
	EMAIL_TEMPLATE_RESET(AuditCategory.CONFIG),
	LEGAL_PAGE_CREATED(AuditCategory.CONFIG),
	LEGAL_PAGE_UPDATED(AuditCategory.CONFIG),
	LEGAL_PAGE_DELETED(AuditCategory.CONFIG),
	/** The list switch (PATCH /active): {active} old and new. */
	LEGAL_PAGE_ACTIVATED(AuditCategory.CONFIG),
	LEGAL_PAGE_DEACTIVATED(AuditCategory.CONFIG),
	// Workspace settings (owner only), target WORKSPACE.
	FAVICON_CHANGED(AuditCategory.CONFIG),
	FAVICON_REMOVED(AuditCategory.CONFIG),
	/** The workspace appearance (Settings › General), old and new values. */
	APPEARANCE_CHANGED(AuditCategory.CONFIG),
	VEHICLE_CLASS_CREATED(AuditCategory.CONFIG),
	VEHICLE_CLASS_UPDATED(AuditCategory.CONFIG),
	VEHICLE_CLASS_ACTIVATED(AuditCategory.CONFIG),
	VEHICLE_CLASS_DEACTIVATED(AuditCategory.CONFIG),
	VEHICLE_CLASSES_REORDERED(AuditCategory.CONFIG),
	/** Only a class no booking uses; {@code oldValue} keeps what it was (its image files are deleted). */
	VEHICLE_CLASS_DELETED(AuditCategory.CONFIG),
	// Vehicle class images (target VEHICLE_CLASS).
	VEHICLE_CLASS_IMAGE_ADDED(AuditCategory.CONFIG),
	VEHICLE_CLASS_IMAGE_REMOVED(AuditCategory.CONFIG),
	VEHICLE_CLASS_IMAGES_REORDERED(AuditCategory.CONFIG),

	// Products (Module 3), OWNER and MANAGER. old/new values in old_value / new_value.
	PRODUCT_CREATED(AuditCategory.PRODUCTS),
	PRODUCT_UPDATED(AuditCategory.PRODUCTS),
	PRODUCT_ACTIVATED(AuditCategory.PRODUCTS),
	PRODUCT_DEACTIVATED(AuditCategory.PRODUCTS),
	/** Only a product with no requests (PRD-09); {@code oldValue} keeps what it was. */
	PRODUCT_DELETED(AuditCategory.PRODUCTS),
	/** A product's labels changed: new = {added: [names], removed: [names]}. */
	PRODUCT_LABELS_CHANGED(AuditCategory.PRODUCTS),
	// Labels (target LABEL).
	LABEL_CREATED(AuditCategory.PRODUCTS),
	LABEL_UPDATED(AuditCategory.PRODUCTS),
	LABEL_ACTIVATED(AuditCategory.PRODUCTS),
	LABEL_DEACTIVATED(AuditCategory.PRODUCTS),
	LABEL_DELETED(AuditCategory.PRODUCTS),
	/** A product's destinations changed: new = {added: [names], removed: [names]}. */
	PRODUCT_DESTINATIONS_CHANGED(AuditCategory.PRODUCTS),
	// Destinations (target DESTINATION, batch 5).
	DESTINATION_CREATED(AuditCategory.PRODUCTS),
	DESTINATION_UPDATED(AuditCategory.PRODUCTS),
	DESTINATION_ACTIVATED(AuditCategory.PRODUCTS),
	DESTINATION_DEACTIVATED(AuditCategory.PRODUCTS),
	DESTINATION_DELETED(AuditCategory.PRODUCTS),
	/** Batch 23: the owner created a booking's invoice (target BOOKING, new {number}). */
	BILLING_INVOICE_CREATED(AuditCategory.OPERATIONS),
	/**
	 * Billing edit (owner, 2026-12-26): a receipt or invoice was changed after issue (target BILLING_DOCUMENT, old/new =
	 * the number and the changed fields).
	 */
	BILLING_DOCUMENT_EDITED(AuditCategory.OPERATIONS),
	/** Batch 21: staff deleted unfinished bookings (new {count}). */
	LEADS_DELETED(AuditCategory.OPERATIONS),
	/** Batch 20: staff agreed a price with the client (old {total}, new {total, deposit, computedTotal}). */
	BOOKING_PRICE_SET(AuditCategory.OPERATIONS),
	/** Batch 20: the agreed price was removed (back to the computed total). */
	BOOKING_PRICE_CLEARED(AuditCategory.OPERATIONS),
	// Promo codes (batch 17, target PROMO_CODE).
	PROMO_CODE_CREATED(AuditCategory.PRODUCTS),
	PROMO_CODE_UPDATED(AuditCategory.PRODUCTS),
	PROMO_CODE_ACTIVATED(AuditCategory.PRODUCTS),
	PROMO_CODE_DEACTIVATED(AuditCategory.PRODUCTS),
	PROMO_CODE_DELETED(AuditCategory.PRODUCTS),
	PRODUCT_IMAGE_ADDED(AuditCategory.PRODUCTS),
	PRODUCT_IMAGE_REMOVED(AuditCategory.PRODUCTS),
	PRODUCT_IMAGES_REORDERED(AuditCategory.PRODUCTS),

	// Product calendar (day overrides), OWNER and MANAGER: day-to-day work, so OPERATIONS.
	/** Price, active or seats limit changed for some days ({@code newValue}: dates + the change). */
	PRODUCT_DAYS_CHANGED(AuditCategory.OPERATIONS),
	/** Days set back to the product settings ({@code oldValue}: what they had). */
	PRODUCT_DAYS_RESET(AuditCategory.OPERATIONS),

	// Bookings (Module 4), OWNER and MANAGER; target BOOKING. old/new = the fields that changed.
	BOOKING_CREATED(AuditCategory.OPERATIONS),
	BOOKING_UPDATED(AuditCategory.OPERATIONS),
	BOOKING_CONFIRMED(AuditCategory.OPERATIONS),
	BOOKING_ASSIGNED(AuditCategory.OPERATIONS),
	BOOKING_UNASSIGNED(AuditCategory.OPERATIONS),
	BOOKING_DONE(AuditCategory.OPERATIONS),
	BOOKING_CANCELLED(AuditCategory.OPERATIONS),
	BOOKING_PAYMENT_CHANGED(AuditCategory.OPERATIONS),
	/** Batch 11: a payment link made, cancelled or emailed by staff (new = {amount, expiresAt} / {to}). */
	BOOKING_PAYMENT_LINK_CREATED(AuditCategory.OPERATIONS),
	BOOKING_PAYMENT_LINK_CANCELLED(AuditCategory.OPERATIONS),
	BOOKING_PAYMENT_LINK_SENT(AuditCategory.OPERATIONS),
	/** By the system on trip day + 1 (BKG-29..31): Done, and Fully paid if it was not. */
	BOOKING_LOCKED(AuditCategory.OPERATIONS),

	// Calendar quick functions (Module 5, CAL-03), OWNER and MANAGER; target CALENDAR_RULE.
	CALENDAR_STOP_ADDED(AuditCategory.OPERATIONS),
	CALENDAR_RAISE_ADDED(AuditCategory.OPERATIONS),
	/** A price rule with a negative value (a promo): prices go down. */
	CALENDAR_LOWER_ADDED(AuditCategory.OPERATIONS),
	/** Reopen (a stop) or remove (a raise): the rule is deleted; {@code oldValue} keeps it. */
	CALENDAR_RULE_REMOVED(AuditCategory.OPERATIONS),

	// Settings › Integrations (batch 15), OWNER only; target INTEGRATION_KEY. Values: {service, kind, name, last4,
	// active} only, never the key.
	INTEGRATION_KEY_ADDED(AuditCategory.CONFIG),
	/** A new value for the key ({@code oldValue.last4} → {@code newValue.last4}). */
	INTEGRATION_KEY_REPLACED(AuditCategory.CONFIG),
	INTEGRATION_KEY_RENAMED(AuditCategory.CONFIG),
	INTEGRATION_KEY_ACTIVATED(AuditCategory.CONFIG),
	INTEGRATION_KEY_DEACTIVATED(AuditCategory.CONFIG),
	INTEGRATION_KEY_REMOVED(AuditCategory.CONFIG),
	/** Tried with its service ({@code newValue.ok}). */
	INTEGRATION_KEY_TESTED(AuditCategory.CONFIG),
	/**
	 * Batch 24: a service's Test | Live switch (target INTEGRATION_SERVICE, the service code; {service, slot}). Slot
	 * values use the INTEGRATION_KEY_* actions above with {service, kind, slot, last4} (source "env" for the startup
	 * import, by SYSTEM).
	 */
	INTEGRATION_MODE_SWITCHED(AuditCategory.CONFIG),
	/** Batch 24: Resend's plan limits on its card ({dailyLimit, monthlyLimit}; target INTEGRATION_SERVICE "resend"). */
	INTEGRATION_LIMITS_CHANGED(AuditCategory.CONFIG);

	private final AuditCategory category;

	AuditAction(AuditCategory category) {
		this.category = category;
	}

	public AuditCategory category() {
		return this.category;
	}

}
