package ma.atlaswings.backoffice.audit;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Sign-in activity (Account page heatmap): my own, or any user's for the OWNER. */
@Tag(name = "Me", description = "The logged-in user's own profile (every role).")
@RestController
public class SignInActivityController {

	private static final String RANGE = "from and to: days YYYY-MM-DD in Africa/Casablanca time, both included, at "
			+ "most 366 days. Days: only days with something. ok = sign-ins; failed = wrong password or code, "
			+ "the try that locked the account, and tries while locked. last = the latest sign-in ever.";

	private final SignInActivity activity;

	private final UserRepository users;

	public SignInActivityController(SignInActivity activity, UserRepository users) {
		this.activity = activity;
		this.users = users;
	}

	@Operation(summary = "My sign-in activity", description = RANGE)
	@ApiResponse(responseCode = "400", description = "invalid_range",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@GetMapping("/api/me/sign-ins")
	public SignInActivityResponse mine(@AuthenticationPrincipal AuthUser principal,
			@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
		User user = this.users.findById(principal.id()).filter(User::canLogIn).orElseThrow(ApiException::unauthorized);
		return this.activity.of(user, from, to);
	}

	@Operation(summary = "A user's sign-in activity (OWNER only)", description = RANGE)
	@ApiResponse(responseCode = "400", description = "invalid_range",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "404", description = "user_not_found",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/users/{id}/sign-ins")
	@PreAuthorize("hasRole('OWNER')")
	public SignInActivityResponse ofUser(@PathVariable UUID id, @RequestParam(required = false) String from,
			@RequestParam(required = false) String to) {
		User user = this.users.findById(id)
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "User not found"));
		return this.activity.of(user, from, to);
	}

}
