package ma.atlaswings.backoffice.legal;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import tools.jackson.databind.JsonNode;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Legal pages (design/legal-pages/api-contract.md): the back office API and the public read API. */
@Tag(name = "Legal pages")
@RestController
public class LegalPageController {

	/** The websites may keep a page this long. */
	static final Duration PUBLIC_CACHE = Duration.ofSeconds(60);

	private final LegalPageService pages;

	public LegalPageController(LegalPageService pages) {
		this.pages = pages;
	}

	@Operation(summary = "Every legal page", description = "A to Z by title. No body (see GET /{id}).")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission("legal.view")
	@GetMapping("/api/legal-pages")
	public List<LegalPageService.Row> list() {
		return this.pages.list();
	}

	@Operation(summary = "Is this URL free?",
			description = "slug: any text (cleaned first). brandId: id or publicId, empty = All brands. exceptId: the "
					+ "page being edited. {available, normalized, reason: invalid | taken | null}. Saves nothing.")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission({ "legal.create", "legal.edit" })
	@GetMapping("/api/legal-pages/slug-available")
	public LegalPageService.SlugCheck slugAvailable(@RequestParam(required = false) String slug,
			@RequestParam(required = false) String brandId, @RequestParam(required = false) UUID exceptId) {
		return this.pages.slugAvailable(slug, brandId, exceptId);
	}

	@Operation(summary = "One legal page", description = "With content (Tiptap JSON) and html. 404 legal_page_not_found.")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission("legal.view")
	@GetMapping("/api/legal-pages/{id}")
	public LegalPageService.Page get(@PathVariable UUID id) {
		return this.pages.get(id);
	}

	@Operation(summary = "New legal page",
			description = "{title, kind, slug?, brandId?, active?, content}. kind (required): TERMS, PRIVACY, "
					+ "CANCELLATION, REFUND, COOKIES, LEGAL_NOTICE or OTHER. Slug left out: made from the title. "
					+ "400 invalid_legal_page, 409 legal_slug_taken.")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission("legal.create")
	@PostMapping("/api/legal-pages")
	@ResponseStatus(HttpStatus.CREATED)
	public LegalPageService.Page create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) JsonNode body) {
		return this.pages.create(actor.id(), body);
	}

	@Operation(summary = "Save a legal page (live at once)",
			description = "{title, content, kind?, slug?, brandId?, active?}: left out = unchanged. 400, 404, 409.")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission("legal.edit")
	@PutMapping("/api/legal-pages/{id}")
	public LegalPageService.Page update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.pages.update(actor.id(), id, body);
	}

	@Operation(summary = "Turn a legal page on or off (the list switch)",
			description = "{active} and nothing else. Logged (LEGAL_PAGE_ACTIVATED / DEACTIVATED). 400, 404.")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission("legal.edit")
	@PatchMapping("/api/legal-pages/{id}/active")
	public LegalPageService.Page setActive(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.pages.setActive(actor.id(), id, body);
	}

	@Operation(summary = "Delete a legal page", description = "204. 404 legal_page_not_found.")
	@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
	@RequiresPermission("legal.delete")
	@DeleteMapping("/api/legal-pages/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.pages.delete(actor.id(), id);
	}

	@Operation(summary = "Public: one page for a website",
			description = "brand: the brand publicId. Its own active page, else the All-brands one. 404 not_found.")
	@GetMapping("/api/public/legal/{slug}")
	public ResponseEntity<LegalPageService.PublicPage> publicPage(@PathVariable String slug,
			@RequestParam(required = false) String brand) {
		return ResponseEntity.ok()
			.cacheControl(CacheControl.maxAge(PUBLIC_CACHE).cachePublic())
			.body(this.pages.publicPage(slug, brand));
	}

	@Operation(summary = "Public: the pages a website shows", description = "brand: the brand publicId. {title, slug, kind, updatedAt}.")
	@GetMapping("/api/public/legal")
	public ResponseEntity<List<LegalPageService.PublicRow>> publicList(@RequestParam(required = false) String brand) {
		return ResponseEntity.ok()
			.cacheControl(CacheControl.maxAge(PUBLIC_CACHE).cachePublic())
			.body(this.pages.publicList(brand));
	}

}
