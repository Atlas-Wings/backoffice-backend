package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.configuration.VehicleClassService.VehicleClassRequest;
import ma.atlaswings.backoffice.configuration.VehicleClassService.VehicleClassResponse;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Configuration")
@RestController
@RequestMapping("/api/config/vehicle-classes")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class VehicleClassController {

	private final VehicleClassService service;

	public VehicleClassController(VehicleClassService service) {
		this.service = service;
	}

	@Operation(summary = "All vehicle classes, in order (PRD-21)",
			description = "Not linked to product prices for now. Never deleted, only turned off.")
	@RequiresPermission("vehicle-classes.view")
	@GetMapping
	public List<VehicleClassResponse> list() {
		return this.service.list();
	}

	@Operation(summary = "One vehicle class")
	@RequiresPermission("vehicle-classes.view")
	@GetMapping("/{id}")
	public VehicleClassResponse get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "New vehicle class", description = "Added last. 400 validation_error, "
			+ "409 vehicle_class_name_taken.")
	@RequiresPermission("vehicle-classes.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public VehicleClassResponse create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody VehicleClassRequest body) {
		return this.service.create(actor.id(), body);
	}

	@Operation(summary = "Edit a vehicle class", description = "active left out: unchanged. 404 "
			+ "vehicle_class_not_found, 400 validation_error, 409 vehicle_class_name_taken.")
	@RequiresPermission("vehicle-classes.edit")
	@PutMapping("/{id}")
	public VehicleClassResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody VehicleClassRequest body) {
		return this.service.update(actor.id(), id, body);
	}

	@Operation(summary = "New order", description = "Body: {\"ids\": [every id, first first]}. 400 invalid_order.")
	@RequiresPermission("vehicle-classes.edit")
	@PutMapping("/order")
	public List<VehicleClassResponse> reorder(@AuthenticationPrincipal AuthUser actor,
			@RequestBody CategoryController.OrderRequest body) {
		return this.service.reorder(actor.id(), (body != null) ? body.ids() : null);
	}

	@Operation(summary = "Turn a vehicle class on")
	@RequiresPermission("vehicle-classes.edit")
	@PostMapping("/{id}/activate")
	public VehicleClassResponse activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Turn a vehicle class off",
			description = "Hidden from the booking forms.")
	@RequiresPermission("vehicle-classes.edit")
	@PostMapping("/{id}/deactivate")
	public VehicleClassResponse deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, false);
	}

}
