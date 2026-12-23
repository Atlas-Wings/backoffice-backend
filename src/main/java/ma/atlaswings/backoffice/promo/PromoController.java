package ma.atlaswings.backoffice.promo;

import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Products › Promo codes (batch 17). Read: products.view; create, edit, turn on/off, delete: products.edit. 400
 * invalid_promo {reasons: ["field: …"]}, 404 promo_not_found, 409 promo_used (delete).
 */
@Tag(name = "Promo codes")
@RestController
@RequestMapping("/api/promo-codes")
public class PromoController {

	private final PromoService service;

	public PromoController(PromoService service) {
		this.service = service;
	}

	@Operation(summary = "The promo codes",
			description = "search (code), status=active,scheduled,expired,off, appliesTo=all,products,categories,none,"
					+ "transfers, page, size (20), sort code|-code|uses|-uses|validUntil|-validUntil|createdAt|-createdAt. "
					+ "counts per status (filters other than status applied).")
	@RequiresPermission("products.view")
	@GetMapping
	public PromoService.Page list(@RequestParam(required = false) String search,
			@RequestParam(required = false) String status, @RequestParam(required = false) String appliesTo,
			@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
			@RequestParam(required = false) String sort) {
		return this.service.list(search, status, appliesTo, page, size, sort);
	}

	@Operation(summary = "A free code to use (not saved)")
	@RequiresPermission("products.edit")
	@GetMapping("/generate")
	public Map<String, String> generate() {
		return Map.of("code", this.service.generate());
	}

	@Operation(summary = "One promo code")
	@RequiresPermission("products.view")
	@GetMapping("/{id}")
	public PromoService.PromoCode get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "Create a promo code")
	@RequiresPermission("products.edit")
	@PostMapping
	public ResponseEntity<PromoService.PromoCode> create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) PromoService.Body body) {
		return ResponseEntity.status(HttpStatus.CREATED).body(this.service.create(actor.id(), body));
	}

	@Operation(summary = "Change a promo code")
	@RequiresPermission("products.edit")
	@PutMapping("/{id}")
	public PromoService.PromoCode update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) PromoService.Body body) {
		return this.service.update(actor.id(), id, body);
	}

	public record ActiveRequest(Boolean active) {
	}

	@Operation(summary = "Turn a promo code on or off", description = "{active}")
	@RequiresPermission("products.edit")
	@PatchMapping("/{id}/active")
	public PromoService.PromoCode active(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) ActiveRequest body) {
		return this.service.setActive(actor.id(), id, (body != null) ? body.active() : null);
	}

	@Operation(summary = "Delete a promo code", description = "204. 409 promo_used: it is on bookings, turn it off.")
	@RequiresPermission("products.edit")
	@DeleteMapping("/{id}")
	public ResponseEntity<Void> delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.service.delete(actor.id(), id);
		return ResponseEntity.noContent().build();
	}

}
