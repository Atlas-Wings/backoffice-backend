package ma.atlaswings.backoffice.configuration;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.configuration.logo.LiveLogos;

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
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class BrandController {

	private final BrandService service;

	public BrandController(BrandService service) {
		this.service = service;
	}

	@Operation(summary = "All brands", description = "By name.")
	@RequiresPermission("brands.view")
	@GetMapping
	public List<BrandResponse> list() {
		return this.service.list();
	}

	@Operation(summary = "Booking requests per brand and quarter",
			description = "?year=2026 (left out: this year). Same series shape as the channel stats: requests (the "
					+ "total) and 4 points (start, quarter, requests). Zeros until the booking forms exist (Module 4). "
					+ "400 invalid_range.")
	@RequiresPermission("brands.view")
	@GetMapping("/stats")
	public BrandStatsResponse stats(@RequestParam(required = false) Integer year) {
		return this.service.quarters(year);
	}

	@Operation(summary = "One brand")
	@RequiresPermission("brands.view")
	@GetMapping("/{id}")
	public BrandResponse get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "New brand", description = "websiteUrl required; name optional: left empty, it is read "
			+ "from the site (og:site_name, the title, else the domain). The Brand ID (publicId) is made here and "
			+ "never changes. The logo is fetched live from the website (GET /{id}/logo), never stored. 400 "
			+ "validation_error or invalid_website, 409 brand_name_taken or website_taken.")
	@RequiresPermission("brands.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public BrandResponse create(@AuthenticationPrincipal AuthUser actor, @RequestBody BrandRequest body) {
		return this.service.create(actor.id(), body);
	}

	@Operation(summary = "Fetch the logo from a website (preview, for the brand sheet)",
			description = "Body {\"websiteUrl\"}. Tries the web app manifest icons, apple-touch-icon, the largest "
					+ "icon, og:image, then /favicon.ico; a plain background is removed. https only, public addresses "
					+ "only (also after redirects, 5 at most), 5 s, 512 KB. Returns {contentType, bytes, dataUrl, "
					+ "sourceUrl, detectedName}. Nothing is kept. 400 invalid_website or website_not_allowed, 404 "
					+ "logo_not_found (ask for an upload), 502 website_unreachable.")
	@RequiresPermission({ "brands.create", "brands.edit" })
	@PostMapping("/logo-preview")
	public BrandService.LogoPreview logoPreview(@RequestBody LogoPreviewRequest body) {
		return this.service.preview((body != null) ? body.websiteUrl() : null);
	}

	@Operation(summary = "Fetch again: the logo (and an empty name) from the website, now",
			description = "No body. Forgets the cached live logo and fetches it again (the brand's logoUrl gets a new "
					+ "?v=). Fills the name only when it is empty (or still the bare domain). Returns {brand, "
					+ "logoUpdated, nameUpdated, sourceUrl}. An uploaded logo still wins over the website's: remove it to "
					+ "show the website's. Logged as BRAND_REFETCHED. 404 brand_not_found or logo_not_found, 502 "
					+ "website_unreachable, 400 website_not_allowed.")
	@RequiresPermission("brands.edit")
	@PostMapping("/{id}/refetch")
	public BrandService.RefetchResult refetch(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.refetch(actor.id(), id);
	}

	@Operation(summary = "Edit a brand", description = "websiteUrl required; name left empty: unchanged; active left "
			+ "out: unchanged. A new website: its logo is fetched live next time.")
	@RequiresPermission("brands.edit")
	@PutMapping("/{id}")
	public BrandResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody BrandRequest body) {
		return this.service.update(actor.id(), id, body);
	}

	@Operation(summary = "Activate a brand")
	@RequiresPermission("brands.disable")
	@PostMapping("/{id}/activate")
	public BrandResponse activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Deactivate a brand", description = "Its website can't send new requests. Brands are never "
			+ "deleted (owner decision): DELETE answers 405.")
	@RequiresPermission("brands.disable")
	@PostMapping("/{id}/deactivate")
	public BrandResponse deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, false);
	}

	@Operation(summary = "Upload or replace the logo (the fallback when the website has none)",
			description = "multipart/form-data, part \"file\". PNG, JPEG, WebP, ICO or SVG (plain, no scripts or "
					+ "links), 512 KB at most. Stored, kept as it is, and shown instead of the website's logo. 400 "
					+ "invalid_logo, 413 file_too_large.")
	@RequiresPermission({ "brands.create", "brands.edit" })
	@PutMapping(path = "/{id}/logo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public BrandResponse setLogo(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestParam("file") MultipartFile file) throws IOException {
		if (file.getSize() > LogoFiles.MAX_BYTES) {
			throw LogoFiles.tooLarge();
		}
		return this.service.setLogo(actor.id(), id, file.getBytes());
	}

	@Operation(summary = "Remove the uploaded logo", description = "The website's logo (live) is shown again.")
	@RequiresPermission("brands.edit")
	@DeleteMapping("/{id}/logo")
	public BrandResponse removeLogo(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.removeLogo(actor.id(), id);
	}

	public record LogoPreviewRequest(String websiteUrl) {
	}

	@Operation(summary = "The logo image",
			description = "The uploaded logo, else the one fetched live from the website (plain background removed; "
					+ "kept in memory 12 h, never stored). Header X-Logo-Source: upload or website. 404 logo_not_found "
					+ "when there is none (a failed fetch is remembered 5 min, so it answers fast).")
	@RequiresPermission("brands.view")
	@GetMapping("/{id}/logo")
	public ResponseEntity<byte[]> logo(@PathVariable UUID id) {
		return image(this.service.logo(id), false);
	}

	/** The image answer, for this controller and the public one. */
	public static ResponseEntity<byte[]> image(BrandService.ShownLogo logo, boolean shared) {
		CacheControl cache = CacheControl.maxAge(BrandService.LOGO_UPLOAD.equals(logo.source()) ? Duration.ofDays(1)
				: LiveLogos.TTL);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(logo.contentType()))
			.cacheControl(shared ? cache.cachePublic() : cache.cachePrivate())
			// An SVG is a document: never let it run anything, even when opened on its own.
			.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
			.header("X-Content-Type-Options", "nosniff")
			.header("X-Logo-Source", logo.source())
			.header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"logo\"")
			.body(logo.bytes());
	}

}
