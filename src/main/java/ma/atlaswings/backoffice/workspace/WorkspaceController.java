package ma.atlaswings.backoffice.workspace;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.user.AppearancePreferences;
import tools.jackson.databind.JsonNode;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The workspace look: the same for every user (login page included); the OWNER changes it. */
@Tag(name = "Workspace")
@RestController
public class WorkspaceController {

	private final FaviconService favicon;

	private final AppearanceService appearance;

	private final String companyName;

	private final ma.atlaswings.backoffice.configuration.FormSettingsService formSettings;

	public WorkspaceController(FaviconService favicon, AppearanceService appearance,
			@org.springframework.beans.factory.annotation.Value("${app.company-name:Atlas Wings}") String companyName,
			ma.atlaswings.backoffice.configuration.FormSettingsService formSettings) {
		this.favicon = favicon;
		this.appearance = appearance;
		this.companyName = companyName;
		this.formSettings = formSettings;
	}

	@Operation(summary = "The workspace look (public)",
			description = "{faviconUrl, appearance, companyName, formAppearance}: no login, so the login page looks "
					+ "like the app. formAppearance: the public forms' look (Form settings > Appearance: accent, size, "
					+ "font, header, corners, background, carPanel, accentText), the same object the booking and transfer forms get, so their "
					+ "loader has the colour on a first visit. Cached 60 s. "
					+ "companyName: the provider's name for the forms (\"by Atlas Wings\"). faviconUrl: "
					+ "\"/api/public/favicon?v=…\" or null (default icon). appearance: the same fields as "
					+ "/api/me/preferences, the same for every user.")
	@GetMapping("/api/public/workspace")
	public org.springframework.http.ResponseEntity<Workspace> workspace() {
		return org.springframework.http.ResponseEntity.ok()
			.cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofSeconds(60)).cachePublic())
			.body(new Workspace(this.favicon.url(), this.appearance.current(), this.companyName,
					this.formSettings.current().appearance()));
	}

	@Operation(summary = "Change the workspace appearance (OWNER only)",
			description = "Settings > General. The full object, same rules as PUT /api/me/preferences. Applied to "
					+ "every user. 400 invalid_preferences, 403 owner_only.")
	@PreAuthorize("hasRole('OWNER')")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/api/settings/appearance")
	public AppearancePreferences update(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) @Schema(implementation = AppearancePreferences.class) JsonNode body) {
		return this.appearance.update(actor.id(), body);
	}

	/**
	 * @param faviconUrl with its version, or null (the default icon)
	 * @param appearance the workspace appearance
	 * @param companyName the provider's name (app.company-name, default "Atlas Wings"), e.g. "by Atlas Wings"
	 * @param formAppearance the forms' look (one for both forms; Form settings > Appearance), not the back office's
	 */
	public record Workspace(String faviconUrl, AppearancePreferences appearance, String companyName,
			ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings.Appearance formAppearance) {
	}

}
