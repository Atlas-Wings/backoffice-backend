package ma.atlaswings.backoffice.user;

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

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.PageResponse;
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
 * User management. OWNER and MANAGER only (a Manager sees and manages FLEET users only,
 * see {@link UserAccess}). A user you may not see answers 404.
 */
@Tag(name = "Users", description = "Invite, list, disable, enable, change role. OWNER and MANAGER only; "
		+ "a MANAGER only sees and manages FLEET users. A user you may not see answers 404.")
@RestController
@RequestMapping("/api/users")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class UserController {

	private final UserAdminService service;

	private final TwoFactorService twoFactor;

	public UserController(UserAdminService service, TwoFactorService twoFactor) {
		this.service = service;
		this.twoFactor = twoFactor;
	}

	@Operation(summary = "List users", description = "Paged (page is 0-based, size 1 to 100), sorted by name. "
			+ "Filters: role, status (INVITED, ACTIVE, DISABLED), q (part of the name or email).")
	@GetMapping
	public PageResponse<UserResponse> list(@AuthenticationPrincipal AuthUser actor,
			@RequestParam(required = false) Role role, @RequestParam(required = false) UserStatus status,
			@RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		return this.service.list(actor.id(), role, status, q, page, size);
	}

	@Operation(summary = "One user")
	@ApiResponse(responseCode = "404", description = "user_not_found",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@GetMapping("/{id}")
	public UserResponse get(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.get(actor.id(), id);
	}

	@Operation(summary = "Invite a user by email",
			description = "OWNER invites MANAGER or FLEET; MANAGER invites FLEET. Nobody invites OWNER. "
					+ "fleetType (DRIVER or CAR) is required for FLEET only. The email link "
					+ "<APP_BASE_URL>/accept-invite?token=... works once, for 7 days.")
	@ApiResponse(responseCode = "201", description = "Invited (status INVITED)")
	@ApiResponse(responseCode = "400", description = "validation_error or invalid_fleet_type",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "403", description = "forbidden (this role cannot be invited by you)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "409", description = "email_taken",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/invitations")
	public ResponseEntity<UserResponse> invite(@AuthenticationPrincipal AuthUser actor,
			@Valid @RequestBody InviteRequest body) {
		return ResponseEntity.status(HttpStatus.CREATED)
			.body(this.service.invite(actor.id(), body.email(), body.displayName(), body.role(), body.fleetType()));
	}

	@Operation(summary = "Send the invite again", description = "New link; the old link stops working.")
	@ApiResponse(responseCode = "204", description = "Sent")
	@ApiResponse(responseCode = "409", description = "not_pending (already accepted)",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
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
	@DeleteMapping("/{id}/invitation")
	public ResponseEntity<Void> cancelInvite(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.service.cancelInvite(actor.id(), id);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Disable a user", description = "Never deletes. Ends all their sessions at once. "
			+ "The OWNER can never be disabled; nobody disables themself.")
	@ApiResponse(responseCode = "403", description = "forbidden",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PostMapping("/{id}/disable")
	public UserResponse disable(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.disable(actor.id(), id);
	}

	@Operation(summary = "Enable a user again")
	@PostMapping("/{id}/enable")
	public UserResponse enable(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.enable(actor.id(), id);
	}

	@Operation(summary = "Change a user's role (OWNER only)",
			description = "Not on the OWNER, never to OWNER. fleetType required for FLEET only. Ends the user's sessions.")
	@ApiResponse(responseCode = "403", description = "forbidden",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PutMapping("/{id}/role")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse changeRole(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@Valid @RequestBody ChangeRoleRequest body) {
		return this.service.changeRole(actor.id(), id, body.role(), body.fleetType());
	}

	@Operation(summary = "Require 2FA for a user (OWNER only)",
			description = "On: the user must set up 2FA at the next login. Works for the OWNER too.")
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
	@PostMapping("/{id}/two-factor/reset")
	@PreAuthorize("hasRole('OWNER')")
	public UserResponse resetTwoFactor(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.twoFactor.reset(actor.id(), id);
	}

	public record TwoFactorRequiredRequest(@NotNull Boolean required) {
	}

	public record InviteRequest(@NotBlank @Email @Size(max = 320) String email,
			@NotBlank @Size(max = 100) String displayName, @NotNull Role role, FleetType fleetType) {
	}

	public record ChangeRoleRequest(@NotNull Role role, FleetType fleetType) {
	}

}
