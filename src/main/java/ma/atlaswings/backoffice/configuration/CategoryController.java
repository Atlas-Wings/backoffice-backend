package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;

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

@Tag(name = "Configuration", description = "Categories, brands, channels, tracking links, form settings. "
		+ "OWNER only (CFG-01); every change is in the action log, category CONFIG (CFG-02).")
@RestController
@RequestMapping("/api/config/categories")
@PreAuthorize("hasRole('OWNER')")
public class CategoryController {

	private final CategoryService service;

	public CategoryController(CategoryService service) {
		this.service = service;
	}

	@Operation(summary = "All categories", description = "By display order, then name.")
	@GetMapping
	public List<CategoryResponse> list() {
		return this.service.list();
	}

	@Operation(summary = "One category")
	@GetMapping("/{id}")
	public CategoryResponse get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "New category", description = "400 validation_error, 409 category_name_taken.")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public CategoryResponse create(@AuthenticationPrincipal AuthUser actor, @RequestBody CategoryRequest body) {
		return this.service.create(actor.id(), body);
	}

	@Operation(summary = "Edit a category", description = "The full category. displayOrder and active left out: "
			+ "unchanged. 400 validation_error, 404 category_not_found, 409 category_name_taken.")
	@PutMapping("/{id}")
	public CategoryResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody CategoryRequest body) {
		return this.service.update(actor.id(), id, body);
	}

	@Operation(summary = "New order", description = "Body: {\"ids\": [every category id, first one first]}. "
			+ "Sets displayOrder 1, 2, 3... 400 invalid_order.")
	@PutMapping("/order")
	public List<CategoryResponse> reorder(@AuthenticationPrincipal AuthUser actor, @RequestBody OrderRequest body) {
		return this.service.reorder(actor.id(), (body != null) ? body.ids() : null);
	}

	@Operation(summary = "Activate a category")
	@PostMapping("/{id}/activate")
	public CategoryResponse activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Deactivate a category", description = "Hidden from the booking forms, no new products. "
			+ "Categories are never deleted (owner decision): DELETE answers 405.")
	@PostMapping("/{id}/deactivate")
	public CategoryResponse deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, false);
	}

	public record OrderRequest(List<UUID> ids) {
	}

}
