package ma.atlaswings.backoffice.user;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.twofactor.TwoFactorService;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * User management (the Users page of the Workspace). OWNER only (owner decision): MANAGER
 * and FLEET get 403. {@link UserAccess} still checks each target user as a second line.
 */
@Tag(name = "Users", description = "Invite, list, disable, enable, change role, two-factor, details. "
		+ "OWNER, and MANAGERs with the users.* keys (they see and manage FLEET users only). Role, two-factor "
		+ "and password-reset settings: OWNER only.")
@RestController
@RequestMapping("/api/users")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class UserController {

	private final UserAdminService service;

	private final TwoFactorService twoFactor;

	private final UserRowDetails details;

	public UserController(UserAdminService service, TwoFactorService twoFactor, UserRowDetails details) {
		this.service = service;
		this.twoFactor = twoFactor;
		this.details = details;
	}

	@Operation(summary = "List users and invites (the Users table)",
			description = "Paged (page is 0-based, size 1 to 100, default 20). Filters: q (part of the name or "
					+ "email), role, status (any of ACTIVE, DISABLED, INVITED, INVITE_EXPIRED; repeat the "
					+ "param or use commas). sort: name (default), role, status, lastLogin, joined; dir: asc "
					+ "(default) or desc. counts: per status, for the same q and role (not the status filter).")
	@ApiResponse(responseCode = "400", description = "bad_request (unknown status, role or sort)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.view")
	@GetMapping
	public UserListResponse list(@AuthenticationPrincipal AuthUser actor,
			@RequestParam(required = false) Role role, @RequestParam(required = false) List<UserStatus> status,
			@RequestParam(required = false) String q, @RequestParam(defaultValue = "name") String sort,
			@RequestParam(defaultValue = "asc") String dir, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		UserSort order = UserSort.fromApiName(sort);
		if (order == null || !(dir.equals("asc") || dir.equals("desc"))) {
			throw new ApiException(HttpStatus.BAD_REQUEST, "bad_request",
					"sort must be name, role, status, lastLogin or joined; dir asc or desc");
		}
		return this.service.list(actor.id(), role, status, q, order, dir.equals("desc"), page, size);
	}

	@Operation(summary = "One row of the Users table, opened",
			description = "The user, two-factor, last login, the pending invite (if any) and the last 3 action log "
					+ "entries by or to this user. Last login IP and browser and backup codes left: OWNER only.")
	@ApiResponse(responseCode = "404", description = "user_not_found",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.view")
	@GetMapping("/{id}/details")
	public UserDetailsResponse details(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.details.details(actor.id(), id);
	}

	@Operation(summary = "One user")
	@ApiResponse(responseCode = "404", description = "user_not_found",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.view")
	@GetMapping("/{id}")
	public UserResponse get(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.get(actor.id(), id);
	}

	@Operation(summary = "Invite a user by email",
			description = "OWNER invites MANAGER or FLEET; MANAGER invites FLEET. Nobody invites OWNER. "
					+ "fleetType (DRIVER or CAR) is required for FLEET only. The email link "
					+ "<APP_BASE_URL>/accept-invite?token=... works once, for 7 days (app.auth.invite-token-ttl). "
					+ "Optional, OWNER only: twoFactorRequired (default false; the user sets up 2FA at the first "
					+ "login) and passwordResetAllowed (default true). A MANAGER may leave them out or send the "
					+ "defaults; any other value is 403. Optional phone: an optional + then 8 to 15 digits (spaces, "
					+ "dashes, dots and brackets are removed), else 400 invalid_phone.")
	@ApiResponse(responseCode = "201", description = "Invited (status INVITED)")
	@ApiResponse(responseCode = "400", description = "validation_error, invalid_fleet_type or invalid_phone",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "403", description = "forbidden (this role cannot be invited by you, or a MANAGER changed an OWNER-only setting)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "409", description = "email_taken",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.invite")
	@PostMapping("/invitations")
	public ResponseEntity<UserResponse> invite(@AuthenticationPrincipal AuthUser actor,
			@Valid @RequestBody InviteRequest body) {
		return ResponseEntity.status(HttpStatus.CREATED)
			.body(this.service.invite(actor.id(), body.email(), body.displayName(), body.role(), body.fleetType(),
					body.twoFactorRequired(), body.passwordResetAllowed(), body.phone(), body.permissions()));
	}

	@Operation(summary = "Send the invite again",
			description = "Also for an expired invite: same user row, new link, new expiry, one more send. "
					+ "The old link stops working.")
	@ApiResponse(responseCode = "204", description = "Sent")
	@ApiResponse(responseCode = "409", description = "not_pending (already accepted)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.invite")
	@PostMapping("/{id}/invitation/resend")
	public ResponseEntity<Void> resendInvite(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.service.resendInvite(actor.id(), id);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Cancel a pending invite",
			description = "The link stops working and the pending user is removed (the email can be invited again).")
	@ApiResponse(responseCode = "204", description = "Cancelled")
	@ApiResponse(responseCode = "409", description = "not_pending (already accepted: disable instead)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.invite")
	@DeleteMapping("/{id}/invitation")
	public ResponseEntity<Void> cancelInvite(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.service.cancelInvite(actor.id(), id);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Disable a user", description = "Never deletes. Ends all their sessions at once. "
			+ "The OWNER can never be disabled; nobody disables themself.")
	@ApiResponse(responseCode = "403", description = "forbidden",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission("users.toggle")
	@PostMapping("/{id}/disable")
	public UserResponse disable(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.disable(actor.id(), id);
	}

	@Operation(summary = "Enable a user again")
	@RequiresPermission("users.toggle")
	@PostMapping("/{id}/enable")
	public UserResponse enable(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.enable(actor.id(), id);
	}

	@Operation(summary = "Change a user's role (OWNER only)",
			description = "Not on the OWNER, never to OWNER. fleetType required for FLEET only. Ends the user's sessions.")
	@ApiResponse(responseCode = "403", description = "forbidden",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/{id}/role")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse changeRole(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@Valid @RequestBody ChangeRoleRequest body) {
		return this.service.changeRole(actor.id(), id, body.role(), body.fleetType());
	}

	@Operation(summary = "Require 2FA for a user (OWNER only)",
			description = "On: the user must set up 2FA at the next login. Off: their 2FA is removed too (app, "
					+ "backup codes), so they log in with the password only. Works for the OWNER too.")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/{id}/two-factor")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse twoFactorRequired(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@Valid @RequestBody TwoFactorRequiredRequest body) {
		return this.twoFactor.setRequired(actor.id(), id, body.required());
	}

	@Operation(summary = "Reset a user's 2FA (OWNER only)",
			description = "Removes their app and backup codes; they set it up again at the next login (if required). "
					+ "Their sessions end. Not on the OWNER.")
	@ApiResponse(responseCode = "403", description = "forbidden",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/{id}/two-factor/reset")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse resetTwoFactor(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.twoFactor.reset(actor.id(), id);
	}

	@Operation(summary = "Allow or block \"forgot password\" for a user (OWNER only)",
			description = "allowed false: the forgot-password flow sends this user no reset email; the public "
					+ "answer stays the same. Logged in the action log. Not on your own account.")
	@ApiResponse(responseCode = "403", description = "forbidden (not OWNER, or your own account)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/{id}/password-reset")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse passwordResetAllowed(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@Valid @RequestBody PasswordResetAllowedRequest body) {
		return this.service.setPasswordResetAllowed(actor.id(), id, body.allowed());
	}

	@Operation(summary = "Change a user's name and/or email (OWNER only)",
			description = "{displayName? 1-80, email?}. A new email signs the user out, ends their invite and "
					+ "reset links, and sends a notice to the old and new address (best effort). 400 invalid_profile, "
					+ "403 forbidden, 404, 409 email_taken. Action log USER_PROFILE_CHANGED.")
	@ApiResponse(responseCode = "403", description = "forbidden (not OWNER)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/{id}/profile")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse updateProfile(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) ProfileRequest body) {
		return this.service.updateProfile(actor.id(), id, (body != null) ? body.displayName() : null,
				(body != null) ? body.email() : null);
	}

	/** @param displayName left out = unchanged; @param email left out = unchanged */
	public record ProfileRequest(String displayName, String email) {
	}

	public record TwoFactorRequiredRequest(@NotNull Boolean required) {
	}

	public record PasswordResetAllowedRequest(@NotNull Boolean allowed) {
	}

	public record InviteRequest(@NotBlank @Email @Size(max = 320) String email,
			@NotBlank @Size(max = 100) String displayName, @NotNull Role role, FleetType fleetType,
			Boolean twoFactorRequired, Boolean passwordResetAllowed, String phone, List<String> permissions) {
	}

	public record ChangeRoleRequest(@NotNull Role role, FleetType fleetType) {
	}

}
