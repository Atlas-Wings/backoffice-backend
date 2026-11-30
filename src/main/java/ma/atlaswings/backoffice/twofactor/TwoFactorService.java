package ma.atlaswings.backoffice.twofactor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import ma.atlaswings.backoffice.auth.LoginEvent;
import ma.atlaswings.backoffice.auth.LoginEvents;
import ma.atlaswings.backoffice.auth.UserSessions;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserAccess;
import ma.atlaswings.backoffice.user.UserRepository;
import ma.atlaswings.backoffice.user.UserResponse;

import org.springframework.http.HttpStatus;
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

	private final LoginEvents loginEvents;

	private final AppProperties.Auth auth;

	private final String issuer;

	private final Clock clock;

	public TwoFactorService(UserRepository users, Totp totp, SecretCipher cipher, BackupCodes backupCodes,
			UserSessions sessions, LoginEvents loginEvents, AppProperties properties, Clock clock) {
		this.users = users;
		this.totp = totp;
		this.cipher = cipher;
		this.backupCodes = backupCodes;
		this.sessions = sessions;
		this.loginEvents = loginEvents;
		this.auth = properties.auth();
		this.issuer = properties.twoFactor().issuer();
		this.clock = clock;
	}

	/**
	 * Makes a new secret (kept until {@link #confirm}). Calling it again replaces it.
	 * @throws ApiException 409 {@code already_enabled}
	 */
	@Transactional
	public SetupResponse setup(UUID userId) {
		User user = user(userId);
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
	 * @throws ApiException 409 {@code setup_missing}, 401 {@code invalid_code}, 423
	 * {@code locked}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public List<String> confirm(UUID userId, String code, String ip, String userAgent) {
		User user = lockedUser(userId);
		if (user.getTotpPendingSecret() == null) {
			throw new ApiException(HttpStatus.CONFLICT, "setup_missing", "Call POST /api/auth/2fa/setup first");
		}
		OptionalLong step = this.totp.verify(this.cipher.decrypt(user.getTotpPendingSecret()), code, null);
		if (step.isEmpty()) {
			throw wrongCode(user, ip, userAgent);
		}
		user.enableTwoFactor(step.getAsLong(), now());
		user.clearFailedLogins(now());
		return this.backupCodes.regenerate(user.getId());
	}

	/**
	 * The second step of a login: a code from the app, or one backup code.
	 * @throws ApiException 401 {@code invalid_code}, 423 {@code locked}, 409
	 * {@code not_enabled}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public User verifyLogin(UUID userId, String code, String backupCode, String ip, String userAgent) {
		User user = lockedUser(userId);
		if (!user.isTwoFactorEnabled()) {
			throw new ApiException(HttpStatus.CONFLICT, "not_enabled", "Two-factor is not set up");
		}
		if (!checkCodeOrBackup(user, code, backupCode)) {
			throw wrongCode(user, ip, userAgent);
		}
		user.recordLogin(now());
		this.loginEvents.record(user.getId(), LoginEvent.LOGIN_SUCCESS, ip, userAgent);
		return user;
	}

	/** After a confirm during a half-done login: the login is done. */
	@Transactional
	public User completeLogin(UUID userId, String ip, String userAgent) {
		User user = user(userId);
		user.recordLogin(now());
		this.loginEvents.record(user.getId(), LoginEvent.LOGIN_SUCCESS, ip, userAgent);
		return user;
	}

	/**
	 * New set of backup codes; the old ones stop working. Needs a good code from the app.
	 * @return the 10 new codes (shown once)
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public List<String> regenerateBackupCodes(UUID userId, String code, String ip, String userAgent) {
		User user = lockedUser(userId);
		requireEnabled(user);
		if (!checkTotp(user, code)) {
			throw wrongCode(user, ip, userAgent);
		}
		user.clearFailedLogins(now());
		return this.backupCodes.regenerate(user.getId());
	}

	/**
	 * Turns off the user's own 2FA. Not allowed while the OWNER requires it.
	 * @throws ApiException 409 {@code two_factor_required}
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public void disable(UUID userId, String code, String ip, String userAgent) {
		User user = lockedUser(userId);
		requireEnabled(user);
		if (user.isTwoFactorRequired()) {
			throw new ApiException(HttpStatus.CONFLICT, "two_factor_required",
					"Two-factor is required for your account");
		}
		if (!checkCodeOrBackup(user, code, null)) {
			throw wrongCode(user, ip, userAgent);
		}
		user.clearTwoFactor(now());
		user.clearFailedLogins(now());
		this.backupCodes.deleteAll(user.getId());
	}

	/** OWNER only (ACC-12): 2FA required on/off for one user, themself included. */
	@Transactional
	public UserResponse setRequired(UUID actorId, UUID id, boolean required) {
		User actor = user(actorId);
		User target = this.users.findById(id)
			.filter((user) -> UserAccess.canSee(actor, user))
			.orElseThrow(TwoFactorService::notFound);
		target.setTwoFactorRequired(required, now());
		return UserResponse.from(target);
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
		return UserResponse.from(target);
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

	/** Counts the wrong code. @return the error to throw (401, or 423 if this locked it) */
	private ApiException wrongCode(User user, String ip, String userAgent) {
		Instant now = now();
		boolean lockedNow = user.recordFailedLogin(this.auth.maxFailedAttempts(), this.auth.lockTime(), now);
		this.loginEvents.record(user.getId(), lockedNow ? LoginEvent.ACCOUNT_LOCKED : LoginEvent.LOGIN_FAILED, ip,
				userAgent);
		return lockedNow ? ApiException.locked(user.lockSecondsLeft(now))
				: new ApiException(HttpStatus.UNAUTHORIZED, "invalid_code", "Wrong code");
	}

	/** Loads the user with a row lock. @throws ApiException 423 if locked */
	private User lockedUser(UUID userId) {
		User user = this.users.findByIdForUpdate(userId).orElseThrow(ApiException::unauthorized);
		if (user.isLocked(now())) {
			throw ApiException.locked(user.lockSecondsLeft(now()));
		}
		return user;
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
