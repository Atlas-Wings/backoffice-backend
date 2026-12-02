package ma.atlaswings.backoffice.configuration;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.configuration.logo.LogoFinder;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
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
@RequestMapping("/api/config/brands")
@PreAuthorize("hasRole('OWNER')")
public class BrandController {

	private final BrandService service;

	private final LogoFinder logoFinder;

	public BrandController(BrandService service, LogoFinder logoFinder) {
		this.service = service;
		this.logoFinder = logoFinder;
	}

	@Operation(summary = "All brands", description = "By name.")
	@GetMapping
	public List<BrandResponse> list() {
		return this.service.list();
	}

	@Operation(summary = "One brand")
	@GetMapping("/{id}")
	public BrandResponse get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "New brand", description = "The Brand ID (publicId) is made here and never changes. "
			+ "400 validation_error or invalid_website, 409 brand_name_taken or website_taken. Optional logoPreviewToken "
			+ "(from logo-preview) saves that logo; 400 logo_token_invalid when it has expired.")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public BrandResponse create(@AuthenticationPrincipal AuthUser actor, @RequestBody BrandRequest body) {
		return this.service.create(actor.id(), body);
	}

	@Operation(summary = "Fetch the logo from a website (preview)",
			description = "Body {\"websiteUrl\"}. Tries apple-touch-icon, then the largest icon, then og:image, then "
					+ "/favicon.ico. https only, public addresses only (also after redirects, 3 at most), 5 s, 512 KB. "
					+ "Returns a preview and a token: send it as logoPreviewToken when saving the brand. 400 invalid_website "
					+ "or website_not_allowed, 404 logo_not_found (ask for an upload).")
	@PostMapping("/logo-preview")
	public BrandService.LogoPreview logoPreview(@AuthenticationPrincipal AuthUser actor,
			@RequestBody LogoPreviewRequest body) {
		return this.service.preview(actor.id(), (body != null) ? body.websiteUrl() : null, this.logoFinder);
	}

	@Operation(summary = "Edit a brand", description = "name and websiteUrl required; active left out: unchanged.")
	@PutMapping("/{id}")
	public BrandResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody BrandRequest body) {
		return this.service.update(actor.id(), id, body);
	}

	@Operation(summary = "Activate a brand")
	@PostMapping("/{id}/activate")
	public BrandResponse activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Deactivate a brand", description = "Its website can't send new requests. Brands are never "
			+ "deleted (owner decision): DELETE answers 405.")
	@PostMapping("/{id}/deactivate")
	public BrandResponse deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, false);
	}

	@Operation(summary = "Upload or replace the logo",
			description = "multipart/form-data, part \"file\". PNG, WebP or SVG (plain, no scripts or links), "
					+ "512 KB at most. 400 invalid_logo, 413 file_too_large.")
	@PutMapping(path = "/{id}/logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public BrandResponse setLogo(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestParam("file") MultipartFile file) throws IOException {
		if (file.getSize() > LogoFiles.MAX_BYTES) {
			throw LogoFiles.tooLarge();
		}
		return this.service.setLogo(actor.id(), id, file.getBytes());
	}

	@Operation(summary = "Remove the logo")
	@DeleteMapping("/{id}/logo")
	public BrandResponse removeLogo(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.removeLogo(actor.id(), id);
	}

	public record LogoPreviewRequest(String websiteUrl) {
	}

	@Operation(summary = "The logo image", description = "404 logo_not_found when there is none.")
	@GetMapping("/{id}/logo")
	public ResponseEntity<byte[]> logo(@PathVariable UUID id) {
		BrandLogos.Logo logo = this.service.logo(id);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(logo.contentType()))
			.cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate())
			// An SVG is a document: never let it run anything, even when opened on its own.
			.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
			.header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"logo\"")
			.body(logo.bytes());
	}

}
