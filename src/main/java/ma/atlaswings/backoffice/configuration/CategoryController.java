package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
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
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class CategoryController {

	private final CategoryService service;

	private final ma.atlaswings.backoffice.permission.PermissionService permissions;

	public CategoryController(CategoryService service,
			ma.atlaswings.backoffice.permission.PermissionService permissions) {
		this.service = service;
		this.permissions = permissions;
	}

	@Operation(summary = "All categories, with their sub-categories",
			description = "The top-level categories in order; each has children (its sub-categories, in order). "
					+ "visible: active, and every category above it is active too.")
	@RequiresPermission("categories.view")
	@GetMapping
	public List<CategoryResponse> list() {
		return this.service.list();
	}

	@Operation(summary = "One category")
	@RequiresPermission("categories.view")
	@GetMapping("/{id}")
	public CategoryResponse get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "New category or sub-category",
			description = "parentId (optional): any category, to make a sub-category (unlimited levels). "
					+ "400 validation_error or invalid_parent, 409 category_name_taken (unique inside a parent).")
	@RequiresPermission("categories.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public CategoryResponse create(@AuthenticationPrincipal AuthUser actor, @RequestBody CategoryRequest body) {
		return this.service.create(actor.id(), body);
	}

	@Operation(summary = "Edit a category or sub-category", description = "The full category; its parent does "
			+ "not change here (see /parent). displayOrder and active left out: unchanged. 400 validation_error, "
			+ "404 category_not_found, 409 category_name_taken.")
	@RequiresPermission("categories.edit")
	@PutMapping("/{id}")
	public CategoryResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody CategoryRequest body) {
		// Turning on/off is "categories.delete" (shown as "Turn on/off"), also through this PUT.
		if (body != null && body.active() != null && body.active() != this.service.get(id).active()) {
			this.permissions.require(actor.id(), actor.role(), "categories.delete");
		}
		return this.service.update(actor.id(), id, body);
	}

	@Operation(summary = "New order inside one parent",
			description = "Body: {\"parentId\": null or a top-level id, \"ids\": [every id of that list, first one "
					+ "first]}. parentId null (or left out): the top-level categories. Sets displayOrder 1, 2, 3... "
					+ "400 invalid_order.")
	@RequiresPermission("categories.edit")
	@PutMapping("/order")
	public List<CategoryResponse> reorder(@AuthenticationPrincipal AuthUser actor, @RequestBody OrderRequest body) {
		return this.service.reorder(actor.id(), (body != null) ? body.parentId() : null,
				(body != null) ? body.ids() : null);
	}

	@Operation(summary = "Move a category (drag and drop)",
			description = "Body: {\"parentId\": any category id, or null for the top level, \"index\": the place "
					+ "in that list, 0 = first (left out or too big: last)}. Any level (unlimited levels). Both the "
					+ "old and the new list are numbered again. 400 invalid_parent (unknown, itself or one of its "
					+ "own sub-categories), 409 category_name_taken. Logged as CATEGORY_MOVED.")
	@RequiresPermission("categories.edit")
	@PutMapping("/{id}/move")
	public CategoryResponse move(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody MoveRequest body) {
		return this.service.move(actor.id(), id, (body != null) ? body.parentId() : null,
				(body != null) ? body.index() : null);
	}

	@Operation(summary = "Move under another parent (last in the list)",
			description = "Body: {\"parentId\": any category id, or null for the top level}. Same as /move "
					+ "without index.")
	@RequiresPermission("categories.edit")
	@PutMapping("/{id}/parent")
	public CategoryResponse moveToParent(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody ParentRequest body) {
		return this.service.moveToParent(actor.id(), id, (body != null) ? body.parentId() : null);
	}

	@Operation(summary = "Turn a category on (the status switch)")
	@RequiresPermission("categories.delete")
	@PostMapping("/{id}/activate")
	public CategoryResponse activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Turn a category off (the status switch)", description = "Hidden from the booking forms, no "
			+ "new products; turning a category off hides everything below it (visible false, their own "
			+ "active stays). Categories are never deleted (owner decision): DELETE answers 405.")
	@RequiresPermission("categories.delete")
	@PostMapping("/{id}/deactivate")
	public CategoryResponse deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, false);
	}

	public record OrderRequest(UUID parentId, List<UUID> ids) {
	}

	public record ParentRequest(UUID parentId) {
	}

	/** @param index the place in the new list, 0 = first; null = last */
	public record MoveRequest(UUID parentId, Integer index) {
	}

}
