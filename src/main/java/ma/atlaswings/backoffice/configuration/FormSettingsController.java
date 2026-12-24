package ma.atlaswings.backoffice.configuration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Configuration")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class FormSettingsController {

	private final FormSettingsService service;

	public FormSettingsController(FormSettingsService service) {
		this.service = service;
	}

	@Operation(summary = "Booking form settings", description = "One set for every form (CFG-20).")
	@RequiresPermission("form-settings.view")
	@GetMapping("/api/config/form-settings")
	public FormSettingsResponse get() {
		return this.service.get();
	}

	@Operation(summary = "Save the booking form settings",
			description = "The full settings, version 2: {version:2, dates{minNoticeHours 0-720, maxMonthsAhead 1-24, "
					+ "firstSlot/lastSlot \"HH:mm\" (first < last), slotStepMinutes 15|30|60}, tickets{maxPerBooking "
					+ "1-50, infantsCountTowardMax}, contact{languages (1+ of en fr ar es de it pt nl), "
					+ "allowPasteConfirmEmail}, help{whatsappNumber: null, \"\" or a valid number with its country code "
					+ "(checked with libphonenumber, saved as E.164)}}. No other keys, no repeats. 400 invalid_form_settings with "
					+ "reasons [\"dates.lastSlot: must be after dates.firstSlot\", ...]. A new firstSlot/lastSlot/"
					+ "slotStepMinutes that leaves out a start time or open-hours window of any product option (on or off): "
					+ "409 {error: time_slots_conflict, message, conflicts:[{productId, productName, optionId, optionName, "
					+ "times:[\"21:30\"]}]}, nothing saved. Logged as FORM_SETTINGS_CHANGED.")
	@RequiresPermission("form-settings.edit")
	@PutMapping("/api/config/form-settings")
	public FormSettingsResponse update(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) @Schema(implementation = FormSettingsService.FormSettings.class)
			JsonNode body) {
		return this.service.update(actor.id(), body);
	}

	@ExceptionHandler(FormSettingsService.TimeSlotsConflict.class)
	ResponseEntity<Map<String, Object>> conflict(FormSettingsService.TimeSlotsConflict ex) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("error", "time_slots_conflict");
		body.put("message", ex.getMessage());
		body.put("conflicts", ex.conflicts());
		return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
	}

}
