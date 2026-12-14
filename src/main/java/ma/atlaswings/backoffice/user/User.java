package ma.atlaswings.backoffice.user;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import org.hibernate.annotations.ColumnTransformer;

/**
 * A back office user. The email is stored lowercased. Users are never deleted, only
 * disabled (a pending invite can be cancelled, which removes the never-used row).
 */
@Entity
@Table(name = "users")
public class User {

	@Id
	private UUID id;

	@Column(nullable = false, unique = true, length = 320)
	private String email;

	@Column(name = "display_name", nullable = false, length = 100)
	private String displayName;

	/** Null until the invite is accepted. */
	@Column(name = "password_hash")
	private String passwordHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Role role;

	/** Only for FLEET users. */
	@Enumerated(EnumType.STRING)
	@Column(name = "fleet_type", length = 10)
	private FleetType fleetType;

	@Column(nullable = false)
	private boolean enabled;

	@Column(name = "failed_attempts", nullable = false)
	private int failedAttempts;

	@Column(name = "locked_until")
	private Instant lockedUntil;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "invited_by")
	private User invitedBy;

	@Column(name = "invited_at")
	private Instant invitedAt;

	@Column(name = "activated_at")
	private Instant activatedAt;

	@Column(name = "email_verified_at")
	private Instant emailVerifiedAt;

	@Column(name = "last_login_at")
	private Instant lastLoginAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "password_changed_at")
	private Instant passwordChangedAt;

	/** When the current invite link stops working (null if never invited). */
	@Column(name = "invite_expires_at")
	private Instant inviteExpiresAt;

	/** How many times the invite was sent (first send + resends). */
	@Column(name = "invite_sent_count", nullable = false)
	private int inviteSentCount;

	/** Appearance settings as JSON (only known keys, see {@link AppearancePreferences}). */
	@Column(nullable = false, columnDefinition = "jsonb")
	@ColumnTransformer(write = "?::jsonb")
	private String preferences = "{}";

	@Column(name = "two_factor_required", nullable = false)
	private boolean twoFactorRequired;

	/** Set by the OWNER: false = "forgot password" sends nothing to this user. */
	@Column(name = "password_reset_allowed", nullable = false)
	private boolean passwordResetAllowed = true;

	/** Optional, normalised (see {@link ma.atlaswings.backoffice.common.Phones}). */
	@Column(length = 16)
	private String phone;

	/** Encrypted TOTP secret. Null = 2FA not set up. */
	@Column(name = "totp_secret")
	private String totpSecret;

	/** Encrypted secret from "setup", waiting for "confirm". */
	@Column(name = "totp_pending_secret")
	private String totpPendingSecret;

	/** When {@link #totpPendingSecret} was made (it expires, see TwoFactorService). */
	@Column(name = "totp_pending_at")
	private Instant totpPendingAt;

	@Column(name = "two_factor_enabled_at")
	private Instant twoFactorEnabledAt;

	@Column(name = "totp_last_step")
	private Long totpLastStep;

	protected User() {
	}

	private User(String email, String displayName, Role role, FleetType fleetType, Instant now) {
		this.id = UUID.randomUUID();
		this.email = email;
		this.displayName = displayName;
		this.role = role;
		this.fleetType = fleetType;
		this.enabled = true;
		this.createdAt = now;
		this.updatedAt = now;
	}

	/** An active user with a password (the bootstrap OWNER, tests). */
	public static User active(String email, String passwordHash, String displayName, Role role, FleetType fleetType,
			Instant now) {
		User user = new User(email, displayName, role, fleetType, now);
		user.passwordHash = passwordHash;
		user.passwordChangedAt = now;
		user.activatedAt = now;
		return user;
	}

	/** An invited user: no password until the invite is accepted. */
	public static User invite(String email, String displayName, Role role, FleetType fleetType, User invitedBy,
			Instant now) {
		User user = new User(email, displayName, role, fleetType, now);
		user.invitedBy = invitedBy;
		user.invitedAt = now;
		return user;
	}

	public UserStatus status(Instant now) {
		if (!this.enabled) {
			return UserStatus.DISABLED;
		}
		if (this.activatedAt != null) {
			return UserStatus.ACTIVE;
		}
		return isInviteExpired(now) ? UserStatus.INVITE_EXPIRED : UserStatus.INVITED;
	}

	/** A pending invite whose link is too old. */
	public boolean isInviteExpired(Instant now) {
		return isPendingInvite() && this.inviteExpiresAt != null && !now.isBefore(this.inviteExpiresAt);
	}

	public boolean isPendingInvite() {
		return this.activatedAt == null;
	}

	/** Enabled, invite accepted, has a password. */
	public boolean canLogIn() {
		return this.enabled && this.activatedAt != null && this.passwordHash != null;
	}

	/** True while the lock time is not over. */
	public boolean isLocked(Instant now) {
		return this.lockedUntil != null && now.isBefore(this.lockedUntil);
	}

	/** Seconds until the lock ends (0 if not locked). */
	public long lockSecondsLeft(Instant now) {
		return isLocked(now) ? Math.max(1, Duration.between(now, this.lockedUntil).toSeconds()) : 0;
	}

	/**
	 * Counts one wrong password (or 2FA code). At {@code maxFailedAttempts} in a row the
	 * account is locked for {@code lockTime} and the counter starts again from 0.
	 * @return true if this failure locked the account
	 */
	public boolean recordFailedLogin(int maxFailedAttempts, Duration lockTime, Instant now) {
		this.failedAttempts++;
		this.updatedAt = now;
		if (this.failedAttempts >= maxFailedAttempts) {
			this.failedAttempts = 0;
			this.lockedUntil = now.plus(lockTime);
			return true;
		}
		return false;
	}

	/** Right password (and code): clears the counter. */
	public void clearFailedLogins(Instant now) {
		if (this.failedAttempts != 0 || this.lockedUntil != null) {
			this.failedAttempts = 0;
			this.lockedUntil = null;
			this.updatedAt = now;
		}
	}

	/** Fully logged in (after 2FA if needed). */
	public void recordLogin(Instant now) {
		clearFailedLogins(now);
		this.lastLoginAt = now;
		this.updatedAt = now;
	}

	/** New password: also clears the lock (the owner of the email proved who they are). */
	public void changePassword(String passwordHash, Instant now) {
		this.passwordHash = passwordHash;
		this.passwordChangedAt = now;
		this.failedAttempts = 0;
		this.lockedUntil = null;
		this.updatedAt = now;
	}

	/** Invite accepted: sets the password, the email is verified (the link came by email). */
	public void activate(String passwordHash, Instant now) {
		changePassword(passwordHash, now);
		this.activatedAt = now;
		this.emailVerifiedAt = now;
	}

	public void setEnabled(boolean enabled, Instant now) {
		this.enabled = enabled;
		this.updatedAt = now;
	}

	public void changeRole(Role role, FleetType fleetType, Instant now) {
		this.role = role;
		this.fleetType = fleetType;
		this.updatedAt = now;
	}

	/** An invite link was sent (first send or resend): new expiry, one more send. */
	public void inviteSent(Instant now, Instant expiresAt) {
		this.invitedAt = now;
		this.inviteExpiresAt = expiresAt;
		this.inviteSentCount++;
		this.updatedAt = now;
	}

	/** 2FA is set up (a confirmed authenticator app). */
	public boolean isTwoFactorEnabled() {
		return this.totpSecret != null;
	}

	public void setTwoFactorRequired(boolean required, Instant now) {
		this.twoFactorRequired = required;
		this.updatedAt = now;
	}

	public void startTwoFactorSetup(String encryptedSecret, Instant now) {
		this.totpPendingSecret = encryptedSecret;
		this.totpPendingAt = now;
		this.updatedAt = now;
	}

	public void enableTwoFactor(long usedStep, Instant now) {
		this.totpSecret = this.totpPendingSecret;
		this.totpPendingSecret = null;
		this.totpPendingAt = null;
		this.twoFactorEnabledAt = now;
		this.totpLastStep = usedStep;
		this.updatedAt = now;
	}

	/** Turned off by the user, or reset by the OWNER. */
	public void clearTwoFactor(Instant now) {
		this.totpSecret = null;
		this.totpPendingSecret = null;
		this.totpPendingAt = null;
		this.twoFactorEnabledAt = null;
		this.totpLastStep = null;
		this.updatedAt = now;
	}

	public void useTotpStep(long step) {
		this.totpLastStep = step;
	}

	public boolean isTwoFactorRequired() {
		return this.twoFactorRequired;
	}

	public String getTotpSecret() {
		return this.totpSecret;
	}

	public String getTotpPendingSecret() {
		return this.totpPendingSecret;
	}

	/** The setup secret is too old (or has no time): it must not be used. */
	public boolean isTwoFactorSetupExpired(Duration timeout, Instant now) {
		return this.totpPendingAt == null || !now.isBefore(this.totpPendingAt.plus(timeout));
	}

	/** Drops an expired setup secret. */
	public void cancelTwoFactorSetup(Instant now) {
		this.totpPendingSecret = null;
		this.totpPendingAt = null;
		this.updatedAt = now;
	}

	public Instant getTwoFactorEnabledAt() {
		return this.twoFactorEnabledAt;
	}

	public Long getTotpLastStep() {
		return this.totpLastStep;
	}

	public UUID getId() {
		return this.id;
	}

	public String getEmail() {
		return this.email;
	}

	public String getDisplayName() {
		return this.displayName;
	}

	public String getPasswordHash() {
		return this.passwordHash;
	}

	public Role getRole() {
		return this.role;
	}

	public FleetType getFleetType() {
		return this.fleetType;
	}

	public boolean isEnabled() {
		return this.enabled;
	}

	public int getFailedAttempts() {
		return this.failedAttempts;
	}

	public Instant getLockedUntil() {
		return this.lockedUntil;
	}

	public User getInvitedBy() {
		return this.invitedBy;
	}

	public Instant getInvitedAt() {
		return this.invitedAt;
	}

	public Instant getActivatedAt() {
		return this.activatedAt;
	}

	public Instant getEmailVerifiedAt() {
		return this.emailVerifiedAt;
	}

	public Instant getLastLoginAt() {
		return this.lastLoginAt;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getUpdatedAt() {
		return this.updatedAt;
	}

	public Instant getPasswordChangedAt() {
		return this.passwordChangedAt;
	}

	public String getPhone() {
		return this.phone;
	}

	/** @param displayName trimmed, 1 to 80 characters (batch 7: the OWNER edits it) */
	public void setDisplayName(String displayName, Instant now) {
		this.displayName = displayName;
		this.updatedAt = now;
	}

	/** @param email normalised and unique (batch 7: the OWNER edits it) */
	public void setEmail(String email, Instant now) {
		this.email = email;
		this.updatedAt = now;
	}

	/** @param phone already normalised, or null */
	public void setPhone(String phone, Instant now) {
		this.phone = phone;
		this.updatedAt = now;
	}

	public boolean isPasswordResetAllowed() {
		return this.passwordResetAllowed;
	}

	public void setPasswordResetAllowed(boolean allowed, Instant now) {
		this.passwordResetAllowed = allowed;
		this.updatedAt = now;
	}

	public Instant getInviteExpiresAt() {
		return this.inviteExpiresAt;
	}

	public int getInviteSentCount() {
		return this.inviteSentCount;
	}

	public AppearancePreferences getPreferences() {
		return AppearancePreferences.fromStored(this.preferences);
	}

	public void changePreferences(AppearancePreferences preferences, Instant now) {
		this.preferences = preferences.toJson();
		this.updatedAt = now;
	}

}
