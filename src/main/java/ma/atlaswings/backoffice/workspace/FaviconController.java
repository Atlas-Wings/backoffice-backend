package ma.atlaswings.backoffice.workspace;

import java.io.IOException;
import java.time.Duration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.configuration.LogoFiles;
import ma.atlaswings.backoffice.permission.RequiresPermission;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The workspace favicon: the OWNER sets or removes it; everyone (even logged out) reads it. */
@Tag(name = "Workspace")
@RestController
public class FaviconController {

	private final FaviconService service;

	public FaviconController(FaviconService service) {
		this.service = service;
	}

	@Operation(summary = "Set the workspace favicon (OWNER only)",
			description = "Multipart, one part \"file\": PNG, SVG (no scripts or links), ICO or WebP, 512 KB at most. "
					+ "A PNG is made 256 x 256 (centre crop). 400 invalid_favicon, 413 file_too_large.")
	@PreAuthorize("hasRole('OWNER')")
	@RequiresPermission(ownerOnly = true)
	@PostMapping(path = "/api/settings/favicon", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public FaviconService.Favicon set(@AuthenticationPrincipal AuthUser actor, @RequestParam("file") MultipartFile file)
			throws IOException {
		if (file.getSize() > LogoFiles.MAX_BYTES) {
			throw LogoFiles.tooLarge();
		}
		return this.service.set(actor.id(), file.getBytes());
	}

	@Operation(summary = "Remove the workspace favicon (OWNER only)", description = "204, also when none is set.")
	@PreAuthorize("hasRole('OWNER')")
	@RequiresPermission(ownerOnly = true)
	@DeleteMapping("/api/settings/favicon")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void remove(@AuthenticationPrincipal AuthUser actor) {
		this.service.remove(actor.id());
	}

	@Operation(summary = "The workspace favicon (public)",
			description = "404 favicon_not_found when none is set. With the current ?v=: cached 1 year; else 5 minutes.")
	@GetMapping("/api/public/favicon")
	public ResponseEntity<byte[]> favicon(@RequestParam(name = "v", required = false) String version) {
		FaviconService.Image image = this.service.image()
			.orElseThrow(() -> new ma.atlaswings.backoffice.common.ApiException(HttpStatus.NOT_FOUND, "favicon_not_found",
					"No favicon is set"));
		CacheControl cache = image.version().equals(version) ? CacheControl.maxAge(Duration.ofDays(365)).immutable()
				: CacheControl.maxAge(Duration.ofMinutes(5));
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(image.contentType()))
			.cacheControl(cache.cachePublic())
			// An SVG is a document: never let it run anything, even when opened on its own.
			.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
			.header("X-Content-Type-Options", "nosniff")
			.body(image.bytes());
	}

}
