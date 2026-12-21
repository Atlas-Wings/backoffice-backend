package ma.atlaswings.backoffice.product;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Destinations (design/batch-5/api-contract.md, section 4): the same API as labels. */
@Tag(name = "Products")
@RestController
@RequestMapping("/api/destinations")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class DestinationController {

	private final DestinationService destinations;

	public DestinationController(DestinationService destinations) {
		this.destinations = destinations;
	}

	@Operation(summary = "The destinations, A to Z, with productCount", description = "active=true|false, or all.")
	@RequiresPermission({ "destinations.view", "products.view" })
	@GetMapping
	public List<DestinationService.Destination> list(@RequestParam(required = false) Boolean active) {
		return this.destinations.list(active);
	}

	@Operation(summary = "One destination", description = "404 destination_not_found.")
	@RequiresPermission({ "destinations.view", "products.view" })
	@GetMapping("/{id}")
	public DestinationService.Destination get(@PathVariable UUID id) {
		return this.destinations.get(id);
	}

	@Operation(summary = "New destination", description = "{name (1-60), colour? (named or #rrggbb)}. 400 invalid_destination, 409 destination_name_taken.")
	@RequiresPermission("destinations.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public DestinationService.Destination create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) JsonNode body) {
		return this.destinations.create(actor.id(), body);
	}

	@Operation(summary = "Rename or recolour", description = "{name? (1-60), colour? (named or #rrggbb)}: only what is sent "
			+ "changes; products keep it (by id). 400 invalid_destination, 404, 409 destination_name_taken.")
	@RequiresPermission("destinations.edit")
	@PatchMapping("/{id}")
	public DestinationService.Destination patch(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.destinations.update(actor.id(), id, body);
	}

	@Operation(summary = "Same as PATCH", description = "{name?, colour?}. 400, 404, 409 destination_name_taken.")
	@RequiresPermission("destinations.edit")
	@PutMapping("/{id}")
	public DestinationService.Destination update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.destinations.update(actor.id(), id, body);
	}

	@Operation(summary = "Turn on or off", description = "{active}. Off: stays on its products, can't be added again.")
	@RequiresPermission("destinations.edit")
	@PatchMapping("/{id}/active")
	public DestinationService.Destination setActive(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.destinations.setActive(actor.id(), id, body);
	}

	@Operation(summary = "Delete", description = "Also when used: removed from its products. {removedFromProducts}.")
	@RequiresPermission("destinations.delete")
	@DeleteMapping("/{id}")
	public DestinationService.Removed delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.destinations.delete(actor.id(), id);
	}

}
