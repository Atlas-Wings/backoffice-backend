package ma.atlaswings.backoffice.transfer;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import tools.jackson.databind.JsonNode;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The transfer form settings (design/transfer-form/api-contract.md, section a). */
@Tag(name = "Configuration")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class TransferSettingsController {

	private final TransferSettingsService settings;

	public TransferSettingsController(TransferSettingsService settings) {
		this.settings = settings;
	}

	@Operation(summary = "The transfer form settings")
	@RequiresPermission("form-settings.view")
	@GetMapping("/api/config/transfer-settings")
	public TransferSettings get() {
		return this.settings.current();
	}

	@Operation(summary = "Save the transfer form settings",
			description = "The full object, version 1 (see the contract). 400 invalid_transfer_settings with one reason "
					+ "per field. Logged as TRANSFER_SETTINGS_CHANGED.")
	@RequiresPermission("form-settings.edit")
	@PutMapping("/api/config/transfer-settings")
	public TransferSettings update(@AuthenticationPrincipal AuthUser actor, @RequestBody(required = false) JsonNode body) {
		return this.settings.update(actor.id(), body);
	}

}
