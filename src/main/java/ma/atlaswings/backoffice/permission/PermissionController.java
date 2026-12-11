package ma.atlaswings.backoffice.permission;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The permissions page (OWNER only): the catalogue, and a manager's keys. */
@Tag(name = "Permissions")
@RestController
@PreAuthorize("hasRole('OWNER')")
@RequiresPermission(ownerOnly = true)
public class PermissionController {

	private final PermissionService service;

	public PermissionController(PermissionService service) {
		this.service = service;
	}

	@Operation(summary = "Every permission key, grouped by page in sidebar order, with labels",
			description = "Also the default set of a new manager (the invite form).")
	@GetMapping("/api/permissions/catalogue")
	public Catalogue catalogue() {
		return new Catalogue(PermissionCatalog.GROUPS, PermissionCatalog.KEYS.size(),
				PermissionCatalog.MANAGER_DEFAULTS);
	}

	@Operation(summary = "A manager's keys", description = "404 user_not_found, 409 not_a_manager.")
	@GetMapping("/api/users/{id}/permissions")
	public Keys get(@PathVariable UUID id) {
		return new Keys(this.service.ofManager(id));
	}

	@Operation(summary = "Replace a manager's keys",
			description = "Body {permissions: [keys]} (may be empty). Any key of a page adds its view key. "
					+ "Works on the manager's next request. Action log PERMISSIONS_CHANGED. 400 "
					+ "invalid_permissions, 404 user_not_found, 409 not_a_manager.")
	@PutMapping("/api/users/{id}/permissions")
	public Keys put(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id, @RequestBody(required = false) Keys body) {
		return new Keys(this.service.replace(actor.id(), id, (body != null) ? body.permissions() : null));
	}

	/**
	 * @param total how many keys there are (47 today)
	 * @param managerDefaults the keys a new manager gets unless the invite says otherwise
	 */
	public record Catalogue(List<PermissionCatalog.Group> groups, int total, List<String> managerDefaults) {
	}

	public record Keys(List<String> permissions) {
	}

}
