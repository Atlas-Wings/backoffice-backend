package ma.atlaswings.backoffice.user;

import java.time.Clock;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.ApiError;
import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.databind.JsonNode;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The logged-in user's own appearance settings (every role). Always the session user:
 * no user id in the path, so nobody can read or change someone else's. Cosmetic, so
 * not in the action log.
 */
@Tag(name = "Me", description = "The logged-in user's own profile (every role).")
@RestController
public class PreferencesController {

	private final UserRepository users;

	private final Clock clock;

	public PreferencesController(UserRepository users, Clock clock) {
		this.users = users;
		this.clock = clock;
	}

	@Operation(summary = "My appearance settings (DEPRECATED)", deprecated = true,
			description = "Use the workspace appearance (GET /api/public/workspace or appearance in /api/auth/me). "
					+ "Saved values merged over the defaults.")
	@GetMapping("/api/me/preferences")
	@Transactional(readOnly = true)
	public AppearancePreferences get(@AuthenticationPrincipal AuthUser principal) {
		return currentUser(principal).getPreferences();
	}

	@Operation(summary = "Save my appearance settings (DEPRECATED)", deprecated = true,
			description = "Full object with an allowed value for every field and version 4 (3 still accepted), "
					+ "no other keys. iconSet, iconStyle, menuOpenOnHover, subMenuOpenOnHover, productTabs, optionsAccordion, "
					+ "stickyHeaders, "
					+ "showTooltips and showNavCounts may be left out (a missing switch keeps its saved value).")
	@ApiResponse(responseCode = "200", description = "Saved; returns the saved settings")
	@ApiResponse(responseCode = "400", description = "invalid_preferences, with one reason per problem",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@PutMapping("/api/me/preferences")
	@Transactional
	public AppearancePreferences put(@AuthenticationPrincipal AuthUser principal,
			@RequestBody(required = false) @Schema(implementation = AppearancePreferences.class) JsonNode body) {
		User user = currentUser(principal);
		AppearancePreferences preferences = AppearancePreferences.fromRequest(body, user.getPreferences());
		user.changePreferences(preferences, this.clock.instant());
		return preferences;
	}

	private User currentUser(AuthUser principal) {
		return this.users.findById(principal.id()).filter(User::canLogIn).orElseThrow(ApiException::unauthorized);
	}

}
