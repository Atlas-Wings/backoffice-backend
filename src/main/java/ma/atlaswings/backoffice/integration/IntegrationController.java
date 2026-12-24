package ma.atlaswings.backoffice.integration;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Settings › Integrations (batch 24: design/batch-24/integrations-v2-contract.md). OWNER only. One card per service;
 * every service but Google Maps has a Test and a Live slot and a Test | Live switch. Google Maps keeps its list of keys
 * (/api/integrations/keys, batch 15). Writes need {password}: 403 invalid_password (attemptsLeft), 423 locked. 400
 * invalid_key {reasons}, 404 key_not_found. A key's value is never returned: only last4.
 */
@Tag(name = "Integrations")
@RestController
@PreAuthorize("hasRole('OWNER')")
public class IntegrationController {

	private final IntegrationKeyService service;

	private final IntegrationSlotService slots;

	private final ResendUsage resendUsage;

	public IntegrationController(IntegrationKeyService service, IntegrationSlotService slots, ResendUsage resendUsage) {
		this.service = service;
		this.slots = slots;
		this.resendUsage = resendUsage;
	}

	// ---------------------------------------------------------------- batch 24: one page, Test/Live slots

	@Operation(summary = "Every service's card (OWNER only)",
			description = "In the user's order (default: stripe, resend, turnstile, maps, whatsapp; services they never "
					+ "placed come last). Slotted: activeSlot + slots {test, live}; Google Maps: keys; Resend: usage.")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/integrations")
	public List<IntegrationSlotService.Card> cards(@AuthenticationPrincipal AuthUser actor) {
		return this.slots.cards(actor.id());
	}

	@Operation(summary = "Save my order of the cards (OWNER only)",
			description = "{services: [codes]}: known codes, no repeats; codes left out follow in the default order. No "
					+ "password, not audited. → {services: the full order}. 400 invalid_order.")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/api/integrations/order")
	public IntegrationSlotService.Order order(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) IntegrationSlotService.OrderRequest body) {
		return this.slots.saveOrder(actor.id(), body);
	}

	@Operation(summary = "Set Resend's plan limits (OWNER only)",
			description = "{dailyLimit: number|null (null = no daily limit, paid plans), monthlyLimit: number}. No "
					+ "password; audited. → the Resend card. 400 invalid_limits.")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/api/integrations/resend/limits")
	public IntegrationSlotService.Card resendLimits(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) ResendUsage.LimitsRequest body) {
		this.resendUsage.setLimits(actor.id(), body);
		return this.slots.card("resend");
	}

	@Operation(summary = "One service's card (OWNER only)", description = "400 invalid_key (service).")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/integrations/{service}")
	public IntegrationSlotService.Card card(@PathVariable String service) {
		return this.slots.card(service);
	}

	@Operation(summary = "Set or replace a slot's value (OWNER only)",
			description = "{value, password}. Tested right away. Stripe: a Test slot takes sk_test_/rk_test_/pk_test_, a "
					+ "Live slot sk_live_/rk_live_/pk_live_. The answer is the service's card.")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/api/integrations/{service}/slots/{slot}/{kind}")
	public IntegrationSlotService.Card saveSlot(@AuthenticationPrincipal AuthUser actor, @PathVariable String service,
			@PathVariable String slot, @PathVariable String kind,
			@RequestBody(required = false) IntegrationSlotService.ValueRequest body) {
		this.slots.save(actor.id(), service, slot, kind, body);
		this.slots.test(actor.id(), service, slot, kind);
		return this.slots.card(service);
	}

	@Operation(summary = "Remove a slot's value (OWNER only)",
			description = "{password}. Not from the active slot: 409 slot_active. The answer is the service's card.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/{service}/slots/{slot}/{kind}/remove")
	public IntegrationSlotService.Card removeSlot(@AuthenticationPrincipal AuthUser actor, @PathVariable String service,
			@PathVariable String slot, @PathVariable String kind,
			@RequestBody(required = false) IntegrationKeyService.PasswordRequest body) {
		this.slots.remove(actor.id(), service, slot, kind, body);
		return this.slots.card(service);
	}

	@Operation(summary = "Test a slot's value now (OWNER only)", description = "The answer is the service's card.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/{service}/slots/{slot}/{kind}/test")
	public IntegrationSlotService.Card testSlot(@AuthenticationPrincipal AuthUser actor, @PathVariable String service,
			@PathVariable String slot, @PathVariable String kind) {
		this.slots.test(actor.id(), service, slot, kind);
		return this.slots.card(service);
	}

	@Operation(summary = "Switch a service to Test or Live (OWNER only)",
			description = "{slot: test|live, password}. 409 slot_incomplete {reasons: [\"publishable_key: missing\"]}. "
					+ "The app uses the new slot right away. The answer is the service's card.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/{service}/mode")
	public IntegrationSlotService.Card mode(@AuthenticationPrincipal AuthUser actor, @PathVariable String service,
			@RequestBody(required = false) IntegrationSlotService.ModeRequest body) {
		this.slots.switchTo(actor.id(), service, body);
		return this.slots.card(service);
	}

	// ---------------------------------------------------------------- batch 15 (Google Maps' list of keys)

	@Operation(summary = "The services and their kinds of keys (OWNER only)")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/integrations/services")
	public List<IntegrationKeyService.ServiceView> services() {
		return this.service.services();
	}

	@Operation(summary = "A service's logo (OWNER only)",
			description = "From the service's website, fetched live and kept in memory 12 h like a brand's website logo "
					+ "(nothing stored). 404 logo_not_found: show the name.")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/integrations/services/{service}/logo")
	public ResponseEntity<byte[]> logo(@PathVariable String service) {
		return ma.atlaswings.backoffice.configuration.BrandController.image(this.service.logo(service), false);
	}

	@Operation(summary = "Google Maps' keys (OWNER only)",
			description = "?service=maps. Sorted by name. 400 invalid_key (other services have slots).")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/integrations/keys")
	public List<IntegrationKeyService.Key> keys(@RequestParam(required = false) String service) {
		return this.service.list(service);
	}

	@Operation(summary = "Add a key (OWNER only)",
			description = "{service, kind, name, value, active?, password}. The first key of a kind is on; it is tested "
					+ "right away (lastTest).")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/keys")
	public ResponseEntity<IntegrationKeyService.Key> add(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) IntegrationKeyService.AddRequest body) {
		UUID id = this.service.add(actor.id(), body);
		return ResponseEntity.status(HttpStatus.CREATED).body(this.service.test(actor.id(), id));
	}

	@Operation(summary = "Replace a key's value (OWNER only)", description = "{value, password}. Tested right away.")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/api/integrations/keys/{id}/value")
	public IntegrationKeyService.Key replace(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) IntegrationKeyService.ValueRequest body) {
		this.service.replace(actor.id(), id, body);
		return this.service.test(actor.id(), id);
	}

	@Operation(summary = "Rename a key (OWNER only)", description = "{name}. No password.")
	@RequiresPermission(ownerOnly = true)
	@PatchMapping("/api/integrations/keys/{id}")
	public IntegrationKeyService.Key rename(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) IntegrationKeyService.RenameRequest body) {
		this.service.rename(actor.id(), id, body);
		return this.service.get(id);
	}

	@Operation(summary = "Turn a key on (OWNER only)", description = "{password}. The other keys of its kind go off.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/keys/{id}/activate")
	public IntegrationKeyService.Key activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) IntegrationKeyService.PasswordRequest body) {
		this.service.activate(actor.id(), id, body);
		return this.service.get(id);
	}

	@Operation(summary = "Turn a key off (OWNER only)",
			description = "{password}. With no key on, the server uses its env value.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/keys/{id}/deactivate")
	public IntegrationKeyService.Key deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) IntegrationKeyService.PasswordRequest body) {
		this.service.deactivate(actor.id(), id, body);
		return this.service.get(id);
	}

	@Operation(summary = "Remove a key (OWNER only)", description = "{password}. 204.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/keys/{id}/remove")
	public ResponseEntity<Void> remove(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) IntegrationKeyService.PasswordRequest body) {
		this.service.remove(actor.id(), id, body);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Test a key now (OWNER only)", description = "The answer has the new lastTest.")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/integrations/keys/{id}/test")
	public IntegrationKeyService.Key test(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.test(actor.id(), id);
	}

}
