package ma.atlaswings.backoffice.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.mail.AuthMails;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login with account lock, forgot password and reset password.
 * <p>
 * Unknown email and wrong password give the same 401 {@code invalid_credentials}, and
 * an unknown email is locked the same way as an account (see {@link UnknownEmailLocks}),
 * so nobody can find out which emails have an account.
 */
@Service
public class AuthService {

	private final UserRepository users;

	private final PasswordResetTokens tokens;

	private final InvitationTokens invitationTokens;

	private final PasswordEncoder passwordEncoder;

	private final PasswordPolicy passwordPolicy;

	private final AuthMails mails;

	private final UserSessions sessions;

	private final UnknownEmailLocks unknownEmailLocks;

	private final AttemptLimiter forgotPasswordLimiter;

	private final AuditLog auditLog;

	private final AppProperties.Auth settings;

	private final Clock clock;

	/** Checked when the email is unknown, so every failed login takes about the same time. */
	private final String dummyHash;

	public AuthService(UserRepository users, PasswordResetTokens tokens, InvitationTokens invitationTokens,
			PasswordEncoder passwordEncoder,
			PasswordPolicy passwordPolicy, AuthMails mails, UserSessions sessions, UnknownEmailLocks unknownEmailLocks,
			AuditLog auditLog, AppProperties properties, Clock clock) {
		this.users = users;
		this.tokens = tokens;
		this.invitationTokens = invitationTokens;
		this.passwordEncoder = passwordEncoder;
		this.passwordPolicy = passwordPolicy;
		this.mails = mails;
		this.sessions = sessions;
		this.unknownEmailLocks = unknownEmailLocks;
		this.auditLog = auditLog;
		this.settings = properties.auth();
		this.clock = clock;
		this.forgotPasswordLimiter = new AttemptLimiter(this.settings.forgotPasswordMaxRequests(),
				this.settings.forgotPasswordWindow(), clock);
		this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
	}

	/**
	 * Checks email and password. 5 wrong passwords in a row lock the account for 15
	 * minutes; the 5th wrong one already answers 423. While locked, even the right
	 * password gets 423. The transaction is not rolled back by the error, so the counter
	 * and the login history stay saved.
	 * @return the logged-in user
	 * @throws ApiException 401 {@code invalid_credentials} or 423 {@code locked}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public User login(String email, String password) {
		String normalized = Emails.normalize(email);
		Instant now = this.clock.instant();
		Optional<User> found = this.users.findByEmailForUpdate(normalized);
		if (found.isEmpty()) {
			return failUnknownEmail(normalized, password);
		}
		User user = found.get();
		if (user.isLocked(now)) {
			this.auditLog.recordOwn(AuditAction.LOGIN_BLOCKED, user.getId(), null);
			throw ApiException.locked(user.lockSecondsLeft(now));
		}
		// An invited user has no password yet: check against the dummy hash (same time, always wrong).
		String hash = (user.getPasswordHash() != null) ? user.getPasswordHash() : this.dummyHash;
		boolean passwordOk = !PasswordPolicy.isTooLong(password) && this.passwordEncoder.matches(password, hash);
		if (!passwordOk || !user.canLogIn()) {
			boolean lockedNow = user.recordFailedLogin(this.settings.maxFailedAttempts(), this.settings.lockTime(),
					now);
			this.auditLog.recordOwn(lockedNow ? AuditAction.ACCOUNT_LOCKED : AuditAction.LOGIN_FAILED, user.getId(),
					Map.of("reason", "wrong_password"));
			throw lockedNow ? ApiException.locked(user.lockSecondsLeft(now)) : invalidCredentials();
		}
		finishOrWaitForSecondStep(user, now);
		return user;
	}

	/**
	 * Right password. Without 2FA the login is done. With 2FA the wrong-try counter is NOT
	 * cleared yet (so wrong codes keep counting toward the lock); see TwoFactorService.
	 */
	private void finishOrWaitForSecondStep(User user, Instant now) {
		if (TwoFactorStage.after(user) == null) {
			user.recordLogin(now);
			this.auditLog.recordOwn(AuditAction.LOGIN_SUCCESS, user.getId(), null);
		}
	}

	private User failUnknownEmail(String email, String password) {
		long lockLeft = this.unknownEmailLocks.lockSecondsLeft(email);
		if (lockLeft > 0) {
			throw ApiException.locked(lockLeft);
		}
		// Same work as a real check, so the answer time does not tell the email is unknown.
		this.passwordEncoder.matches(PasswordPolicy.isTooLong(password) ? "" : password, this.dummyHash);
		this.unknownEmailLocks.recordFailure(email);
		lockLeft = this.unknownEmailLocks.lockSecondsLeft(email);
		throw (lockLeft > 0) ? ApiException.locked(lockLeft) : invalidCredentials();
	}

	/**
	 * Emails a reset link if the email belongs to an enabled user, and returns quietly for an
	 * unknown or disabled email, so the caller cannot tell whether it exists. Over the limit
	 * (3 per 15 minutes per email and IP), nothing is sent and the answer is the same.
	 * <p>
	 * Owner decision: when the OWNER turned "forgot password" off for this account, the user is
	 * told so (403 {@code password_reset_disabled}, logged as {@code PASSWORD_RESET_BLOCKED}).
	 * This tells the caller that the account exists; the owner accepts that.
	 * @throws ApiException 403 {@code password_reset_disabled}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public void forgotPassword(String email, String ip) {
		String normalized = Emails.normalize(email);
		if (!this.forgotPasswordLimiter.tryAcquire(normalized + "|" + ip)) {
			return;
		}
		Optional<User> found = this.users.findByEmail(normalized).filter(User::canLogIn);
		if (found.isEmpty()) {
			return;
		}
		User user = found.get();
		if (!user.isPasswordResetAllowed()) {
			this.auditLog.recordOwn(AuditAction.PASSWORD_RESET_BLOCKED, user.getId(), null);
			throw new ApiException(HttpStatus.FORBIDDEN, "password_reset_disabled",
					"Password reset is turned off for this account. Ask the owner for help.");
		}
		this.mails.sendPasswordReset(user.getEmail(), this.tokens.issue(user));
		this.auditLog.recordOwn(AuditAction.PASSWORD_RESET_REQUESTED, user.getId(), null);
	}

	/**
	 * Sets a new password with a reset token, uses up the token, clears the lock and logs
	 * the user out of every session. Does not log in.
	 * @throws ApiException 400 {@code invalid_or_expired_token} or 422
	 * {@code weak_password} (the token still works then)
	 */
	@Transactional
	public void resetPassword(String rawToken, String newPassword) {
		PasswordResetToken token = this.tokens.findValid(rawToken).orElseThrow(AuthService::invalidToken);
		User user = token.getUser();
		this.passwordPolicy.check(newPassword, user.getEmail());
		user.changePassword(this.passwordEncoder.encode(newPassword), this.clock.instant());
		this.tokens.deleteAll(user);
		this.sessions.invalidateAll(user.getId());
		this.auditLog.recordOwn(AuditAction.PASSWORD_RESET, user.getId(), null);
	}

	/**
	 * Shows who an invite is for (the accept-invite page).
	 * @throws ApiException 400 {@code invalid_or_expired_token}
	 */
	@Transactional(readOnly = true)
	public InvitationInfo invitation(String rawToken) {
		User user = this.invitationTokens.findValid(rawToken).orElseThrow(AuthService::invalidToken).getUser();
		return new InvitationInfo(user.getEmail(), user.getDisplayName(), user.getRole(), user.getFleetType());
	}

	/**
	 * Accepts an invite: sets the password (same rules as a reset), marks the email
	 * verified, uses up the token. The caller then starts the session.
	 * @throws ApiException 400 {@code invalid_or_expired_token} or 422 {@code weak_password}
	 */
	@Transactional
	public User acceptInvite(String rawToken, String password) {
		User user = this.invitationTokens.findValid(rawToken).orElseThrow(AuthService::invalidToken).getUser();
		this.passwordPolicy.check(password, user.getEmail());
		Instant now = this.clock.instant();
		user.activate(this.passwordEncoder.encode(password), now);
		this.invitationTokens.deleteAll(user);
		this.auditLog.recordOwn(AuditAction.USER_ACTIVATED, user.getId(), null);
		finishOrWaitForSecondStep(user, now);
		return user;
	}

	/**
	 * Loads the logged-in user again, so a session cannot outlive a disabled user.
	 * @return empty if the user is gone or disabled
	 */
	@Transactional(readOnly = true)
	public Optional<User> current(AuthUser principal) {
		return this.users.findById(principal.id()).filter(User::canLogIn);
	}

	/** Forgets the in-memory counters (used by tests). */
	public void clearLimits() {
		this.forgotPasswordLimiter.clear();
		this.unknownEmailLocks.clear();
	}

	private static ApiException invalidToken() {
		return new ApiException(HttpStatus.BAD_REQUEST, "invalid_or_expired_token", "This link is invalid or has expired");
	}

	private static ApiException invalidCredentials() {
		return new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Invalid email or password");
	}

	public record InvitationInfo(String email, String displayName, ma.atlaswings.backoffice.user.Role role,
			ma.atlaswings.backoffice.user.FleetType fleetType) {
	}

}
