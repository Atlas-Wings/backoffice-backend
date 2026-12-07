package ma.atlaswings.backoffice.configuration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The brand logo for the public booking form (no login). */
@Tag(name = "Public")
@RestController
@RequestMapping("/api/public/brands")
public class PublicBrandLogoController {

	private final BrandService service;

	public PublicBrandLogoController(BrandService service) {
		this.service = service;
	}

	@Operation(summary = "A brand's logo, for the booking form",
			description = "By the Brand ID (publicId). Active brands only. The uploaded logo, else the website's (live, "
					+ "kept in memory 12 h). Cache-Control public. 404 logo_not_found for an unknown or inactive brand "
					+ "too, or when there is no logo (show initials).")
	@GetMapping("/{publicId}/logo")
	public ResponseEntity<byte[]> logo(@PathVariable String publicId) {
		return BrandController.image(this.service.publicLogo(publicId), true);
	}

}
