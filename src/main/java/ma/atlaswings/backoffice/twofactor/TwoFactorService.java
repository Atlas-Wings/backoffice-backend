package ma.atlaswings.backoffice.twofactor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.auth.UserSessions;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserAccess;
import ma.atlaswings.backoffice.user.UserRepository;
import ma.atlaswings.backoffice.user.UserResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Two-factor login with an authenticator app (ACC-11..14).
 * <p>
 * Wrong codes count toward the same lock as wrong passwords (5 in a row = 15 minutes).
 * The transactions are not rolled back by the error, so the counter stays saved.
 */
@Service
public class TwoFactorService {

	private static final int SECRET_BYTES = 20;

	private final SecureRandom random = new SecureRandom();

	private final UserRepository users;

	private final Totp totp;

	private final SecretCipher cipher;

	private final BackupCodes backupCodes;

	private final UserSessions sessions;

	private final AuditLog auditLog;

	private final AppProperties.Auth auth;

	private final String issuer;

	private final Duration setupTimeout;

	private final PasswordEncoder passwordEncoder;

	private final Clock clock;

	public TwoFactorService(UserRepository users, Totp totp, SecretCipher cipher, BackupCodes backupCodes,
			UserSessions sessions, AuditLog auditLog, AppProperties properties, PasswordEncoder passwordEncoder,
			Clock clock) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.totp = totp;
		this.cipher = cipher;
		this.backupCodes = backupCodes;
		this.sessions = sessions;
		this.auditLog = auditLog;
		this.auth = properties.auth();
		this.issuer = properties.twoFactor().issuer();
		this.setupTimeout = properties.twoFactor().pendingTimeout();
		this.clock = clock;
	}

	/**
	 * Makes a new secret (kept until {@link #confirm}, for app.two-factor.pending-timeout:
	 * 10 minutes). Calling it again replaces it and starts the time again.
	 * @throws ApiException 409 {@code already_enabled}
	 */
	@Transactional
	public SetupResponse setup(UUID userId) {
		User user = user(userId);
		requireSetUpAllowed(user);
		if (user.isTwoFactorEnabled()) {
			throw new ApiException(HttpStatus.CONFLICT, "already_enabled", "Two-factor is already set up");
		}
		byte[] secret = new byte[SECRET_BYTES];
		this.random.nextBytes(secret);
		user.startTwoFactorSetup(this.cipher.encrypt(secret), now());
		String base32 = Totp.base32(secret);
		String label = encode(this.issuer) + ":" + encode(user.getEmail());
		String uri = "otpauth://totp/" + label + "?secret=" + base32 + "&issuer=" + encode(this.issuer)
				+ "&algorithm=SHA1&digits=" + Totp.DIGITS + "&period=" + Totp.PERIOD_SECONDS;
		return new SetupResponse(base32, uri, QrCodes.svgDataUrl(uri));
	}

	/**
	 * Turns 2FA on with the first good code from the app.
	 * @return the 10 backup codes (shown once)
	 * @throws ApiException 409 {@code setup_missing} or {@code setup_expired} (older than
	 * the pending timeout: call setup again), 401 {@code invalid_code}, 423 {@code locked}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public List<String> confirm(UUID userId, String code) {
		User user = lockedUser(userId);
		requireSetUpAllowed(user);
		if (user.getTotpPendingSecret() == null) {
			throw new ApiException(HttpStatus.CONFLICT, "setup_missing", "Call POST /api/auth/2fa/setup first");
		}
		if (user.isTwoFactorSetupExpired(this.setupTimeout, now())) {
			user.cancelTwoFactorSetup(now());
			throw new ApiException(HttpStatus.CONFLICT, "setup_expired",
					"The setup is too old: call POST /api/auth/2fa/setup again");
		}
		OptionalLong step = this.totp.verify(this.cipher.decrypt(user.getTotpPendingSecret()), code, null);
		if (step.isEmpty()) {
			throw wrongCode(user);
		}
		user.enableTwoFactor(step.getAsLong(), now());
		user.clearFailedLogins(now());
		this.auditLog.recordOwn(AuditAction.TWO_FACTOR_ENABLED, user.getId(), null);
		return this.backupCodes.regenerate(user.getId());
	}

	/**
	 * The second step of a login: a code from the app, or one backup code.
	 * @throws ApiException 401 {@code invalid_code}, 423 {@code locked}, 409
	 * {@code not_enabled}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public User verifyLogin(UUID userId, String code, String backupCode) {
		User user = lockedUser(userId);
		if (!user.isTwoFactorEnabled()) {
			throw new ApiException(HttpStatus.CONFLICT, "not_enabled", "Two-factor is not set up");
		}
		if (!checkCodeOrBackup(user, code, backupCode)) {
			throw wrongCode(user);
		}
		user.recordLogin(now());
		this.auditLog.recordOwn(AuditAction.LOGIN_SUCCESS, user.getId(), null);
		return user;
	}

	/** After a confirm during a half-done login: the login is done. */
	@Transactional
	public User completeLogin(UUID userId) {
		User user = user(userId);
		user.recordLogin(now());
		this.auditLog.recordOwn(AuditAction.LOGIN_SUCCESS, user.getId(), null);
		return user;
	}

	/**
	 * New set of backup codes; the old ones stop working. Needs the current password and a
	 * good code from the app. Wrong ones count like wrong logins (5 in a row = 15 min lock).
	 * @return the 10 new codes (shown once)
	 * @throws ApiException 403 {@code invalid_password}, 401 {@code invalid_code}, 423
	 * {@code locked}, 409 {@code not_enabled}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public List<String> regenerateBackupCodes(UUID userId, String password, String code) {
		User user = lockedUser(userId);
		requireEnabled(user);
		if (password == null || user.getPasswordHash() == null
				|| !this.passwordEncoder.matches(password, user.getPasswordHash())) {
			throw wrongPassword(user);
		}
		if (!checkTotp(user, code)) {
			throw wrongCode(user);
		}
		user.clearFailedLogins(now());
		this.auditLog.recordOwn(AuditAction.BACKUP_CODES_REGENERATED, user.getId(),
				Map.of("confirmedWith", "password_and_code"));
		return this.backupCodes.regenerate(user.getId());
	}

	/**
	 * The OWNER turns off their own 2FA, with the current password and a code from the app
	 * (option B: other users can't, only the OWNER turns it on or off for them). Also turns
	 * "required" off for themself.
	 * @throws ApiException 403 {@code two_factor_managed_by_owner} (not the OWNER), 403
	 * {@code invalid_password}, 401 {@code invalid_code}, 423 {@code locked}, 409
	 * {@code not_enabled}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public void disable(UUID userId, String password, String code) {
		User user = lockedUser(userId);
		if (user.getRole() != Role.OWNER) {
			throw managedByOwner();
		}
		requireEnabled(user);
		if (password == null || user.getPasswordHash() == null
				|| !this.passwordEncoder.matches(password, user.getPasswordHash())) {
			throw wrongPassword(user);
		}
		if (!checkTotp(user, code)) {
			throw wrongCode(user);
		}
		if (user.isTwoFactorRequired()) {
			user.setTwoFactorRequired(false, now());
			this.auditLog.recordOwn(AuditAction.TWO_FACTOR_REQUIRED_CHANGED, user.getId(), Map.of("required", false));
		}
		user.clearTwoFactor(now());
		user.clearFailedLogins(now());
		this.backupCodes.deleteAll(user.getId());
		this.auditLog.recordOwn(AuditAction.TWO_FACTOR_DISABLED, user.getId(), null);
	}

	/**
	 * OWNER only (ACC-12): the OWNER decides two-factor ON or OFF for one user, themself
	 * included. ON: the user must set it up at the next login. OFF: their two-factor is also
	 * removed in the same transaction (app secret, pending setup, backup codes), so they log
	 * in with the password only. Logged as TWO_FACTOR_REQUIRED_CHANGED, then TWO_FACTOR_RESET
	 * ({@code reason: two_factor_turned_off}) when something was removed.
	 */
	@Transactional
	public UserResponse setRequired(UUID actorId, UUID id, boolean required) {
		User actor = user(actorId);
		User target = this.users.findById(id)
			.filter((user) -> UserAccess.canSee(actor, user))
			.orElseThrow(TwoFactorService::notFound);
		boolean before = target.isTwoFactorRequired();
		target.setTwoFactorRequired(required, now());
		// ON for another user: end all their sessions now; the next login asks for the setup only.
		if (required && !before && !target.getId().equals(actorId)) {
			this.sessions.invalidateAll(target.getId());
		}
		if (before != required) {
			this.auditLog.record(AuditAction.TWO_FACTOR_REQUIRED_CHANGED, actorId, AuditLog.TARGET_USER, target.getId(),
					Map.of("required", before), Map.of("required", required));
		}
		if (!required && (target.isTwoFactorEnabled() || target.getTotpPendingSecret() != null)) {
			target.clearTwoFactor(now());
			this.backupCodes.deleteAll(target.getId());
			this.auditLog.record(AuditAction.TWO_FACTOR_RESET, actorId, AuditLog.TARGET_USER, target.getId(), null,
					Map.of("reason", "two_factor_turned_off"));
		}
		return UserResponse.from(target, now());
	}

	/**
	 * OWNER only (ACC-14): removes another user's 2FA. They must set it up again at the
	 * next login (if required). Their sessions end.
	 */
	@Transactional
	public UserResponse reset(UUID actorId, UUID id) {
		User actor = user(actorId);
		User target = this.users.findById(id)
			.filter((user) -> UserAccess.canSee(actor, user))
			.orElseThrow(TwoFactorService::notFound);
		if (!UserAccess.canManage(actor, target)) {
			throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "You cannot do this");
		}
		target.clearTwoFactor(now());
		this.backupCodes.deleteAll(target.getId());
		this.sessions.invalidateAll(target.getId());
		this.auditLog.record(AuditAction.TWO_FACTOR_RESET, actorId, AuditLog.TARGET_USER, target.getId(), null, null);
		return UserResponse.from(target, now());
	}

	@Transactional(readOnly = true)
	public long backupCodesLeft(UUID userId) {
		return this.backupCodes.remaining(userId);
	}

	private boolean checkCodeOrBackup(User user, String code, String backupCode) {
		if (code != null && !code.isBlank()) {
			return checkTotp(user, code);
		}
		return backupCode != null && this.backupCodes.use(user.getId(), backupCode);
	}

	private boolean checkTotp(User user, String code) {
		OptionalLong step = this.totp.verify(this.cipher.decrypt(user.getTotpSecret()), code, user.getTotpLastStep());
		step.ifPresent(user::useTotpStep);
		return step.isPresent();
	}

	/** Counts the wrong password. @return the error to throw (403 with attemptsLeft, or 423 if this locked it) */
	private ApiException wrongPassword(User user) {
		Instant now = now();
		boolean lockedNow = user.recordFailedLogin(this.auth.maxFailedAttempts(), this.auth.lockTime(), now);
		this.auditLog.recordOwn(lockedNow ? AuditAction.ACCOUNT_LOCKED : AuditAction.LOGIN_FAILED, user.getId(),
				Map.of("reason", "wrong_password"));
		return lockedNow ? ApiException.locked(user.lockSecondsLeft(now))
				: new ApiException(HttpStatus.FORBIDDEN, "invalid_password", "Wrong password")
					.withAttemptsLeft(this.auth.maxFailedAttempts() - user.getFailedAttempts());
	}

	/** Counts the wrong code. @return the error to throw (401 with attemptsLeft, or 423 if this locked it) */
	private ApiException wrongCode(User user) {
		Instant now = now();
		boolean lockedNow = user.recordFailedLogin(this.auth.maxFailedAttempts(), this.auth.lockTime(), now);
		this.auditLog.recordOwn(lockedNow ? AuditAction.ACCOUNT_LOCKED : AuditAction.LOGIN_FAILED, user.getId(),
				Map.of("reason", "wrong_code"));
		return lockedNow ? ApiException.locked(user.lockSecondsLeft(now))
				: new ApiException(HttpStatus.UNAUTHORIZED, "invalid_code", "Wrong code")
					.withAttemptsLeft(this.auth.maxFailedAttempts() - user.getFailedAttempts());
	}

	/** Loads the user with a row lock. @throws ApiException 423 if locked */
	private User lockedUser(UUID userId) {
		User user = this.users.findByIdForUpdate(userId).orElseThrow(ApiException::unauthorized);
		if (user.isLocked(now())) {
			throw ApiException.locked(user.lockSecondsLeft(now()));
		}
		return user;
	}

	/**
	 * Option B: a user sets up 2FA only when the OWNER requires it (the forced setup at login).
	 * The OWNER may always set up their own.
	 */
	private static void requireSetUpAllowed(User user) {
		if (user.getRole() != Role.OWNER && !user.isTwoFactorRequired()) {
			throw managedByOwner();
		}
	}

	private static ApiException managedByOwner() {
		return new ApiException(HttpStatus.FORBIDDEN, "two_factor_managed_by_owner",
				"Only the owner turns two-factor on or off for your account");
	}

	private static void requireEnabled(User user) {
		if (!user.isTwoFactorEnabled()) {
			throw new ApiException(HttpStatus.CONFLICT, "not_enabled", "Two-factor is not set up");
		}
	}

	private User user(UUID userId) {
		return this.users.findById(userId).orElseThrow(ApiException::unauthorized);
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "User not found");
	}

	private Instant now() {
		return this.clock.instant();
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

	/**
	 * @param secret Base32 secret, to type in the app by hand
	 * @param otpauthUri the {@code otpauth://} link inside the QR code
	 * @param qrCode the QR code as an SVG data URL (use it as an img src)
	 */
	public record SetupResponse(String secret, String otpauthUri, String qrCode) {
	}

}
