package ma.atlaswings.backoffice.auth;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.AppearancePreferences;
import ma.atlaswings.backoffice.user.FleetType;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Auth", description = "Login, logout, current user, forgot and reset password, accept an invite. "
		+ "Every POST needs the X-XSRF-TOKEN header: the value of the XSRF-TOKEN cookie (from GET /api/auth/csrf).")
@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private final AuthService authService;

	private final SessionLogin sessionLogin;

	private final UserSessions userSessions;

	private final AuditLog auditLog;

	private final CsrfTokenRepository csrfTokenRepository;

	private final SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder
		.getContextHolderStrategy();

	private final ma.atlaswings.backoffice.permission.PermissionService permissions;

	private final ma.atlaswings.backoffice.turnstile.TurnstileService turnstile;

	private final ma.atlaswings.backoffice.workspace.AppearanceService appearance;

	public AuthController(AuthService authService, SessionLogin sessionLogin, UserSessions userSessions,
			AuditLog auditLog, CsrfTokenRepository csrfTokenRepository,
			ma.atlaswings.backoffice.permission.PermissionService permissions,
			ma.atlaswings.backoffice.turnstile.TurnstileService turnstile,
			ma.atlaswings.backoffice.workspace.AppearanceService appearance) {
		this.appearance = appearance;
		this.permissions = permissions;
		this.turnstile = turnstile;
		this.authService = authService;
		this.sessionLogin = sessionLogin;
		this.userSessions = userSessions;
		this.auditLog = auditLog;
		this.csrfTokenRepository = csrfTokenRepository;
	}

	@Operation(summary = "Get a CSRF token", description = "Sets the XSRF-TOKEN cookie. Call it once before the first POST.")
	@ApiResponse(responseCode = "204", description = "Cookie set")
	@GetMapping("/csrf")
	public ResponseEntity<Void> csrf(CsrfToken csrfToken) {
		// Reading the token makes Spring Security write the XSRF-TOKEN cookie.
		csrfToken.getToken();
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Log in", description = "Starts a session (SESSION cookie) and sends a new XSRF-TOKEN cookie. "
			+ "Answer: me, or {status: 2fa_required | 2fa_setup_required} with a half-done session that can only "
			+ "call the 2FA endpoints (10 minutes). "
			+ "5 wrong passwords in a row lock the account for 15 minutes (the 5th already answers 423).")
	@ApiResponse(responseCode = "200", description = "Logged in")
	@ApiResponse(responseCode = "400", description = "captcha_failed (missing or bad turnstileToken, or Cloudflare "
			+ "unreachable); validation_error",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "401", description = "invalid_credentials (unknown email or wrong password)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "423", description = "locked, with retryAfterSeconds (also in the Retry-After header)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/login")
	public Object login(@Valid @RequestBody LoginRequest body, HttpServletRequest request,
			HttpServletResponse response) {
		// The bot check first: a refusal says nothing about the account and counts no wrong password.
		this.turnstile.check(body.turnstileToken(), ma.atlaswings.backoffice.audit.ClientIp.of(request).client());
		User loggedIn = this.authService.login(body.email(), body.password());
		return afterPassword(loggedIn, request, response);
	}

	@Operation(summary = "Log out", description = "Ends this session. Works even if not logged in.")
	@ApiResponse(responseCode = "204", description = "Logged out")
	@PostMapping("/logout")
	public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
		AuthUser user = currentUser();
		if (user != null) {
			this.auditLog.recordOwn(AuditAction.LOGOUT, user.id(), null);
		}
		endThisSession(request, response);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Log out from all devices", description = "Ends this session and every other session of the user.")
	@ApiResponse(responseCode = "204", description = "Logged out everywhere")
	@ApiResponse(responseCode = "401", description = "unauthorized",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/logout-all")
	public ResponseEntity<Void> logoutAll(@AuthenticationPrincipal AuthUser principal, HttpServletRequest request,
			HttpServletResponse response) {
		this.auditLog.recordOwn(AuditAction.LOGOUT_ALL, principal.id(), null);
		endThisSession(request, response);
		this.userSessions.invalidateAll(principal.id());
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Current user")
	@ApiResponse(responseCode = "200", description = "Logged in")
	@ApiResponse(responseCode = "401", description = "unauthorized",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@GetMapping("/me")
	public MeResponse me(@AuthenticationPrincipal AuthUser principal, HttpServletRequest request) {
		return this.authService.current(principal).map(this::me).orElseThrow(() -> {
			HttpSession session = request.getSession(false);
			if (session != null) {
				session.invalidate();
			}
			return new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "Please log in");
		});
	}

	@Operation(summary = "Ask for a password reset link",
			description = "202 whether the email exists or not. Enabled users get an email with a link "
					+ "that works once and expires in 1 hour. Only exception (owner decision): 403 "
					+ "password_reset_disabled when the OWNER turned forgot password off for that account.")
	@ApiResponse(responseCode = "202", description = "Accepted")
	@ApiResponse(responseCode = "403", description = "password_reset_disabled",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/forgot-password")
	@ResponseStatus(HttpStatus.ACCEPTED)
	public void forgotPassword(@Valid @RequestBody ForgotPasswordRequest body, HttpServletRequest request) {
		this.authService.forgotPassword(body.email(), ClientIp.of(request).client());
	}

	@Operation(summary = "Set a new password with a reset link",
			description = "Uses up the token, unlocks the account and logs the user out of every session. Does not log in. "
					+ "Rules: 10 to 128 characters, not a common password, not the email.")
	@ApiResponse(responseCode = "204", description = "Password changed")
	@ApiResponse(responseCode = "400", description = "invalid_or_expired_token",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "422",
			description = "weak_password, reasons: too_short, too_long, too_common, same_as_email",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/reset-password")
	public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest body,
			HttpServletRequest request) {
		this.authService.resetPassword(body.token(), body.newPassword());
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Who an invite is for", description = "Used by the accept-invite page.")
	@ApiResponse(responseCode = "200", description = "Invite is valid")
	@ApiResponse(responseCode = "400", description = "invalid_or_expired_token",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@GetMapping("/invitation")
	public AuthService.InvitationInfo invitation(@RequestParam String token) {
		return this.authService.invitation(token);
	}

	@Operation(summary = "Accept an invite",
			description = "Sets the password (10 to 128 characters, not common, not the email), marks the email "
					+ "verified, uses up the invite and logs in (SESSION cookie, new XSRF-TOKEN cookie).")
	@ApiResponse(responseCode = "200", description = "Account active, logged in")
	@ApiResponse(responseCode = "400", description = "invalid_or_expired_token",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "422", description = "weak_password",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/accept-invite")
	public Object acceptInvite(@Valid @RequestBody AcceptInviteRequest body, HttpServletRequest request,
			HttpServletResponse response) {
		User user = this.authService.acceptInvite(body.token(), body.password());
		return afterPassword(user, request, response);
	}

	private MeResponse me(User user) {
		return MeResponse.from(user, this.permissions.keysOf(user.getId(), user.getRole()), this.appearance.current());
	}

	/**
	 * Right password: fully logged in (me), or a half-done login waiting for the 2FA step
	 * ({@code {"status":"2fa_required"}} or {@code {"status":"2fa_setup_required"}}).
	 */
	private Object afterPassword(User user, HttpServletRequest request, HttpServletResponse response) {
		TwoFactorStage stage = TwoFactorStage.after(user);
		if (stage == null) {
			this.sessionLogin.start(user, request, response);
			return me(user);
		}
		this.sessionLogin.startPartial(user, stage, request, response);
		return new LoginStep(stage.status());
	}

	private AuthUser currentUser() {
		Authentication authentication = this.securityContextHolderStrategy.getContext().getAuthentication();
		return (authentication != null && authentication.getPrincipal() instanceof AuthUser user) ? user : null;
	}

	private void endThisSession(HttpServletRequest request, HttpServletResponse response) {
		HttpSession session = request.getSession(false);
		if (session != null) {
			session.invalidate();
		}
		this.securityContextHolderStrategy.clearContext();
		this.csrfTokenRepository.saveToken(null, request, response);
	}

	/** @param turnstileToken the Cloudflare Turnstile widget's token (required while the check is on) */
	public record LoginRequest(@NotBlank @Size(max = 320) String email, @NotNull String password,
			String turnstileToken) {
	}

	public record ForgotPasswordRequest(@NotBlank @Size(max = 320) String email) {
	}

	public record AcceptInviteRequest(@NotBlank String token, @NotNull String password) {
	}

	public record ResetPasswordRequest(@NotBlank String token, @NotNull String newPassword) {
	}

	/** @param fleetType null unless the role is FLEET */
	/**
	 * @param status {@code 2fa_required} or {@code 2fa_setup_required}
	 */
	public record LoginStep(String status) {
	}

	/**
	 * @param preferences DEPRECATED: the user's own old settings; use appearance
	 * @param permissions the user's permission keys (OWNER: all, FLEET: none): the frontend hides
	 * menu items and buttons with them; the server checks every call anyway
	 * @param appearance the workspace appearance, the same for every user (Settings › General, OWNER)
	 */
	public record MeResponse(UUID id, String email, String displayName, Role role, FleetType fleetType,
			boolean twoFactorRequired, boolean twoFactorEnabled, AppearancePreferences preferences, String phone,
			java.util.List<String> permissions, AppearancePreferences appearance) {

		public static MeResponse from(User user, java.util.List<String> permissions, AppearancePreferences appearance) {
			return new MeResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole(),
					user.getFleetType(), user.isTwoFactorRequired(), user.isTwoFactorEnabled(), user.getPreferences(),
					user.getPhone(), permissions, appearance);
		}

	}

}
