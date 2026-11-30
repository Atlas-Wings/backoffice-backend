package ma.atlaswings.backoffice.user;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A back office user. The email is stored lowercased. */
@Entity
@Table(name = "users")
public class User {

	@Id
	private UUID id;

	@Column(nullable = false, unique = true, length = 320)
	private String email;

	@Column(name = "password_hash", nullable = false)
	private String passwordHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Role role;

	@Column(nullable = false)
	private boolean enabled;

	@Column(name = "failed_attempts", nullable = false)
	private int failedAttempts;

	@Column(name = "locked_until")
	private Instant lockedUntil;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@Column(name = "password_changed_at", nullable = false)
	private Instant passwordChangedAt;

	protected User() {
	}

	public User(String email, String passwordHash, Role role, Instant now) {
		this.id = UUID.randomUUID();
		this.email = email;
		this.passwordHash = passwordHash;
		this.role = role;
		this.enabled = true;
		this.createdAt = now;
		this.updatedAt = now;
		this.passwordChangedAt = now;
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
	 * Counts one wrong password. At {@code maxFailedAttempts} in a row the account is
	 * locked for {@code lockTime} and the counter starts again from 0.
	 * @return true if this wrong password locked the account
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

	public void recordSuccessfulLogin(Instant now) {
		if (this.failedAttempts != 0 || this.lockedUntil != null) {
			this.failedAttempts = 0;
			this.lockedUntil = null;
			this.updatedAt = now;
		}
	}

	/** New password: also clears the lock (the owner of the email proved who they are). */
	public void changePassword(String passwordHash, Instant now) {
		this.passwordHash = passwordHash;
		this.passwordChangedAt = now;
		this.failedAttempts = 0;
		this.lockedUntil = null;
		this.updatedAt = now;
	}

	public UUID getId() {
		return this.id;
	}

	public String getEmail() {
		return this.email;
	}

	public String getPasswordHash() {
		return this.passwordHash;
	}

	public Role getRole() {
		return this.role;
	}

	public boolean isEnabled() {
		return this.enabled;
	}

	public void setEnabled(boolean enabled, Instant now) {
		this.enabled = enabled;
		this.updatedAt = now;
	}

	public int getFailedAttempts() {
		return this.failedAttempts;
	}

	public Instant getLockedUntil() {
		return this.lockedUntil;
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

}
