package ma.atlaswings.backoffice.configuration;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.configuration.VehicleClassService.VehicleClassRequest;
import ma.atlaswings.backoffice.configuration.VehicleClassService.VehicleClassResponse;
import ma.atlaswings.backoffice.product.ProductImageService;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Configuration")
@RestController
@RequestMapping("/api/config/vehicle-classes")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class VehicleClassController {

	private final VehicleClassService service;

	private final VehicleClassImageService images;

	public VehicleClassController(VehicleClassService service, VehicleClassImageService images) {
		this.service = service;
		this.images = images;
	}

	@Operation(summary = "All vehicle classes, in order (PRD-21)",
			description = "Not linked to product prices for now. Each class has images (cover first).")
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
			@RequestBody tools.jackson.databind.JsonNode body) {
		// Raw JSON (owner, 2026-12-31): minCapacity left out = unchanged, null = cleared.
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

	@Operation(summary = "Delete a vehicle class",
			description = "Only when no booking uses it (else 409 vehicle_class_in_use: turn it off). Its image files "
					+ "are deleted too. 204. 404 vehicle_class_not_found.")
	@RequiresPermission("vehicle-classes.delete")
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.service.delete(actor.id(), id);
	}

	@Operation(summary = "Add images (last)",
			description = "Multipart parts \"files\" (one or more) or \"file\": JPG, PNG or WebP, 5 MB each, 10 per "
					+ "class. All or nothing. Returns the class's images. 400 invalid_image, 413 file_too_large, 409 "
					+ "too_many_images, 404 vehicle_class_not_found.")
	@RequiresPermission({ "vehicle-classes.create", "vehicle-classes.edit" })
	@PostMapping(path = "/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	public List<VehicleClassImageService.ImageResponse> addImages(@AuthenticationPrincipal AuthUser actor,
			@PathVariable UUID id, @RequestParam(name = "files", required = false) List<MultipartFile> files,
			@RequestParam(name = "file", required = false) MultipartFile file) throws IOException {
		List<MultipartFile> all = new ArrayList<>();
		if (files != null) {
			all.addAll(files);
		}
		if (file != null) {
			all.add(file);
		}
		List<byte[]> bytes = new ArrayList<>();
		for (MultipartFile part : all) {
			if (part.getSize() > ProductImageService.MAX_BYTES) {
				throw ProductImageService.tooLarge();
			}
			bytes.add(part.getBytes());
		}
		return this.images.add(actor.id(), id, bytes);
	}

	@Operation(summary = "One image (the bytes)")
	@RequiresPermission("vehicle-classes.view")
	@GetMapping("/{id}/images/{imageId}")
	public ResponseEntity<byte[]> image(@PathVariable UUID id, @PathVariable UUID imageId) {
		return bytes(this.images.read(id, imageId, false), CacheControl.maxAge(Duration.ofDays(30)).cachePrivate());
	}

	@Operation(summary = "New image order", description = "Body: {\"ids\": [every image id]}; the first one is the "
			+ "cover. 400 invalid_order.")
	@RequiresPermission({ "vehicle-classes.create", "vehicle-classes.edit" })
	@PutMapping("/{id}/images/order")
	public List<VehicleClassImageService.ImageResponse> reorderImages(@AuthenticationPrincipal AuthUser actor,
			@PathVariable UUID id, @RequestBody(required = false) ImageOrder body) {
		return this.images.reorder(actor.id(), id, (body != null) ? body.ids() : null);
	}

	@Operation(summary = "Remove an image", description = "204. 404 image_not_found.")
	@RequiresPermission({ "vehicle-classes.create", "vehicle-classes.edit" })
	@DeleteMapping("/{id}/images/{imageId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void removeImage(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@PathVariable UUID imageId) {
		this.images.remove(actor.id(), id, imageId);
	}

	/** The id never points to other bytes: safe to keep. */
	static ResponseEntity<byte[]> bytes(ProductImageService.Image image, CacheControl cache) {
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(image.contentType()))
			.cacheControl(cache.immutable())
			.header("X-Content-Type-Options", "nosniff")
			.header("Content-Security-Policy", "sandbox")
			.body(image.bytes());
	}

	public record ImageOrder(List<UUID> ids) {
	}

}
