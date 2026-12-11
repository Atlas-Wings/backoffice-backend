package ma.atlaswings.backoffice.configuration;

import java.time.Duration;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** A vehicle class image for the websites and the booking form: no login, only classes that are on. */
@Tag(name = "Public")
@RestController
public class PublicVehicleClassImageController {

	private final VehicleClassImageService images;

	public PublicVehicleClassImageController(VehicleClassImageService images) {
		this.images = images;
	}

	@Operation(summary = "One vehicle class image", description = "Cacheable (1 day, public). 404 image_not_found "
			+ "(unknown, or the class is off).")
	@GetMapping("/api/public/vehicle-classes/{id}/images/{imageId}")
	public ResponseEntity<byte[]> image(@PathVariable UUID id, @PathVariable UUID imageId) {
		return VehicleClassController.bytes(this.images.read(id, imageId, true),
				CacheControl.maxAge(Duration.ofDays(1)).cachePublic());
	}

}
