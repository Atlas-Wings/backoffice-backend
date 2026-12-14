package ma.atlaswings.backoffice.configuration;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import tools.jackson.databind.JsonNode;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The booking form types (design/batch-5/api-contract.md, section 5). */
@Tag(name = "Configuration")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class BookingFormController {

	private final BookingFormService forms;

	public BookingFormController(BookingFormService forms) {
		this.forms = forms;
	}

	@Operation(summary = "The booking form types",
			description = "In order: {key, name, description, url, active, categoryCount, updatedAt}. Readable with "
					+ "form-settings.view or categories.view (the category sheet picks a form).")
	@RequiresPermission({ "form-settings.view", "categories.view" })
	@GetMapping("/api/config/booking-forms")
	public List<BookingFormService.BookingForm> list() {
		return this.forms.list();
	}

	@Operation(summary = "New booking form",
			description = "{key (a-z 0-9 -, 2-30, fixed), name 1-40, description 0-160, url https, active?}. 201. "
					+ "400 invalid_booking_form, 409 booking_form_key_taken.")
	@RequiresPermission("form-settings.edit")
	@PostMapping("/api/config/booking-forms")
	@ResponseStatus(HttpStatus.CREATED)
	public BookingFormService.BookingForm create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) JsonNode body) {
		return this.forms.create(actor.id(), body);
	}

	@Operation(summary = "Turn a booking form on or off", description = "{active}. Off: its categories are hidden.")
	@RequiresPermission("form-settings.edit")
	@PatchMapping("/api/config/booking-forms/{key}/active")
	public BookingFormService.BookingForm setActive(@AuthenticationPrincipal AuthUser actor, @PathVariable String key,
			@RequestBody(required = false) JsonNode body) {
		return this.forms.setActive(actor.id(), key, body);
	}

	@Operation(summary = "Delete a booking form", description = "Only when no category uses it: 409 booking_form_in_use.")
	@RequiresPermission("form-settings.edit")
	@DeleteMapping("/api/config/booking-forms/{key}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthUser actor, @PathVariable String key) {
		this.forms.delete(actor.id(), key);
	}

	@Operation(summary = "Edit a booking form",
			description = "{name 1-40, description 0-160, url? (left out = unchanged), active}. Off: its categories "
					+ "are hidden from the public form. 400 invalid_booking_form, 404 booking_form_not_found.")
	@RequiresPermission("form-settings.edit")
	@PutMapping("/api/config/booking-forms/{key}")
	public BookingFormService.BookingForm update(@AuthenticationPrincipal AuthUser actor, @PathVariable String key,
			@RequestBody(required = false) JsonNode body) {
		return this.forms.update(actor.id(), key, body);
	}

}
