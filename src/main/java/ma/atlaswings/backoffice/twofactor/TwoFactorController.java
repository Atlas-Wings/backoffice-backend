package ma.atlaswings.backoffice.twofactor;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import ma.atlaswings.backoffice.auth.AuthController.MeResponse;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.auth.SessionLogin;
import ma.atlaswings.backoffice.auth.TwoFactorStage;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.User;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Two-factor login (ACC-11..14). Works for a half-done login (after the password) and for
 * a logged-in user who turns 2FA on by themself.
 */
@Tag(name = "Two-factor", description = "Authenticator app (TOTP, 6 digits, 30 s) and backup codes. "
		+ "verify: half-done login only. setup + confirm: half-done login (2fa_setup_required) or logged in. "
		+ "backup-codes + disable: logged in. Wrong codes count toward the 5-tries lock.")
@RestController
@RequestMapping("/api/auth/2fa")
public class TwoFactorController {

	private final TwoFactorService service;

	private final SessionLogin sessionLogin;

	private final ma.atlaswings.backoffice.permission.PermissionService permissions;

	private final ma.atlaswings.backoffice.workspace.AppearanceService appearance;

	public TwoFactorController(TwoFactorService service, SessionLogin sessionLogin,
			ma.atlaswings.backoffice.permission.PermissionService permissions,
			ma.atlaswings.backoffice.workspace.AppearanceService appearance) {
		this.appearance = appearance;
		this.permissions = permissions;
		this.service = service;
		this.sessionLogin = sessionLogin;
	}

	@Operation(summary = "Second login step", description = "Send {code} from the app, or {backupCode}. "
			+ "Completes the login (new SESSION and XSRF-TOKEN cookies).")
	@ApiResponse(responseCode = "200", description = "Logged in (me)")
	@ApiResponse(responseCode = "401", description = "invalid_code",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "423", description = "locked",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/verify")
	public MeResponse verify(@AuthenticationPrincipal AuthUser principal, @Valid @RequestBody VerifyRequest body,
			HttpServletRequest request, HttpServletResponse response) {
		requireStage(request, TwoFactorStage.VERIFY);
		User user = this.service.verifyLogin(principal.id(), body.code(), body.backupCode());
		this.sessionLogin.start(user, request, response);
		return MeResponse.from(user, this.permissions.keysOf(user.getId(), user.getRole()), this.appearance.current());
	}

	@Operation(summary = "Start setting up the authenticator app",
			description = "Returns the secret, the otpauth:// link and a QR code (SVG data URL). Nothing is on "
					+ "until /confirm. Only when the OWNER requires 2FA for you (the forced setup at login), or for "
					+ "the OWNER: else 403 two_factor_managed_by_owner.")
	@ApiResponse(responseCode = "409", description = "already_enabled",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/setup")
	public TwoFactorService.SetupResponse setup(@AuthenticationPrincipal AuthUser principal,
			HttpServletRequest request) {
		requireSetupAllowed(request);
		return this.service.setup(principal.id());
	}

	@Operation(summary = "Turn 2FA on with the first code",
			description = "Returns the 10 backup codes ONCE. During a half-done login it also completes the login.")
	@ApiResponse(responseCode = "200", description = "On: {backupCodes, user}")
	@ApiResponse(responseCode = "401", description = "invalid_code",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "409", description = "setup_missing",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/confirm")
	public ConfirmResponse confirm(@AuthenticationPrincipal AuthUser principal, @Valid @RequestBody CodeRequest body,
			HttpServletRequest request, HttpServletResponse response) {
		TwoFactorStage stage = requireSetupAllowed(request);
		List<String> codes = this.service.confirm(principal.id(), body.code());
		if (stage == TwoFactorStage.SETUP) {
			User user = this.service.completeLogin(principal.id());
			this.sessionLogin.start(user, request, response);
			return new ConfirmResponse(codes, MeResponse.from(user, this.permissions.keysOf(user.getId(), user.getRole()), this.appearance.current()));
		}
		return new ConfirmResponse(codes, null);
	}

	@Operation(summary = "New backup codes", description = "Needs the current password and a code from the app. "
			+ "The old codes stop working. Returns the 10 new codes ONCE. Wrong password or code counts like a "
			+ "wrong login (5 in a row = 15 min lock).")
	@ApiResponse(responseCode = "403", description = "invalid_password",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "401", description = "invalid_code",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "423", description = "locked, with retryAfterSeconds",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/backup-codes")
	public BackupCodesResponse backupCodes(@AuthenticationPrincipal AuthUser principal,
			@Valid @RequestBody BackupCodesRequest body, HttpServletRequest request) {
		requireFullLogin(request);
		return new BackupCodesResponse(
				this.service.regenerateBackupCodes(principal.id(), body.password(), body.code()));
	}

	@Operation(summary = "Turn my 2FA off (OWNER only)",
			description = "Needs the current password and a code from the app. Other users can't: only the OWNER "
					+ "turns 2FA on or off for them (403 two_factor_managed_by_owner).")
	@ApiResponse(responseCode = "204", description = "Off")
	@ApiResponse(responseCode = "403", description = "two_factor_managed_by_owner or invalid_password",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "401", description = "invalid_code",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/disable")
	public ResponseEntity<Void> disable(@AuthenticationPrincipal AuthUser principal,
			@Valid @RequestBody BackupCodesRequest body, HttpServletRequest request) {
		requireFullLogin(request);
		this.service.disable(principal.id(), body.password(), body.code());
		return ResponseEntity.noContent().build();
	}

	private static void requireStage(HttpServletRequest request, TwoFactorStage expected) {
		if (SessionLogin.stage(request) != expected) {
			throw wrongStep();
		}
	}

	/** Setup is for a half-done login in stage SETUP, or for a logged-in user. */
	private static TwoFactorStage requireSetupAllowed(HttpServletRequest request) {
		TwoFactorStage stage = SessionLogin.stage(request);
		if (stage == TwoFactorStage.VERIFY) {
			throw wrongStep();
		}
		return stage;
	}

	private static void requireFullLogin(HttpServletRequest request) {
		if (SessionLogin.stage(request) != null) {
			throw wrongStep();
		}
	}

	private static ApiException wrongStep() {
		return new ApiException(HttpStatus.CONFLICT, "wrong_step", "This is not the right step of the login");
	}

	/** {@code code} from the app, or {@code backupCode}. */
	public record VerifyRequest(@Size(max = 20) String code, @Size(max = 20) String backupCode) {
	}

	public record CodeRequest(@NotBlank @Size(max = 20) String code) {
	}

	public record BackupCodesRequest(@NotNull @Size(max = 1000) String password,
			@NotBlank @Size(max = 20) String code) {
	}

	/** @param user me when this completed a login, else null */
	public record ConfirmResponse(List<String> backupCodes, MeResponse user) {
	}

	public record BackupCodesResponse(List<String> backupCodes) {
	}

}
