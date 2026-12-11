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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Product labels (design/labels/api-contract.md). */
@Tag(name = "Products")
@RestController
@RequestMapping("/api/labels")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class LabelController {

	private final LabelService labels;

	public LabelController(LabelService labels) {
		this.labels = labels;
	}

	@Operation(summary = "The labels, A to Z, with productCount", description = "active=true|false, or all.")
	@RequiresPermission({ "labels.view", "products.view" })
	@GetMapping
	public List<LabelService.Label> list(@RequestParam(required = false) Boolean active) {
		return this.labels.list(active);
	}

	@Operation(summary = "One label", description = "404 label_not_found.")
	@RequiresPermission({ "labels.view", "products.view" })
	@GetMapping("/{id}")
	public LabelService.Label get(@PathVariable UUID id) {
		return this.labels.get(id);
	}

	@Operation(summary = "New label", description = "{name, colour?}. 400 invalid_label, 409 label_name_taken.")
	@RequiresPermission("labels.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public LabelService.Label create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) JsonNode body) {
		return this.labels.create(actor.id(), body);
	}

	@Operation(summary = "Rename or recolour", description = "{name?, colour?}. 400, 404, 409 label_name_taken.")
	@RequiresPermission("labels.edit")
	@PatchMapping("/{id}")
	public LabelService.Label update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.labels.update(actor.id(), id, body);
	}

	@Operation(summary = "Turn on or off", description = "{active}. Off: stays on its products, can't be added again.")
	@RequiresPermission("labels.edit")
	@PatchMapping("/{id}/active")
	public LabelService.Label setActive(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.labels.setActive(actor.id(), id, body);
	}

	@Operation(summary = "Delete", description = "Also when used: removed from its products. {removedFromProducts}.")
	@RequiresPermission("labels.delete")
	@DeleteMapping("/{id}")
	public LabelService.Removed delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.labels.delete(actor.id(), id);
	}

}
