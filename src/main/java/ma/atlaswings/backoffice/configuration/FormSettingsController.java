package ma.atlaswings.backoffice.configuration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import tools.jackson.databind.JsonNode;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Configuration")
@RestController
@PreAuthorize("hasRole('OWNER')")
public class FormSettingsController {

	private final FormSettingsService service;

	public FormSettingsController(FormSettingsService service) {
		this.service = service;
	}

	@Operation(summary = "Booking form settings", description = "One set for every form (CFG-20).")
	@GetMapping("/api/config/form-settings")
	public FormSettingsResponse get() {
		return this.service.get();
	}

	@Operation(summary = "Save the booking form settings",
			description = "The full settings: {\"version\":1,\"whatsappNote\":{\"text\":\"...\"}} (enabled may be "
					+ "sent, it must be true). Text 1 to 300 characters. No other keys. 400 invalid_form_settings.")
	@PutMapping("/api/config/form-settings")
	public FormSettingsResponse update(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) @Schema(implementation = FormSettingsService.FormSettings.class)
			JsonNode body) {
		return this.service.update(actor.id(), body);
	}

}
