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
 * Settings › Integrations (design/batch-15/integrations-contract.md). OWNER only. Add, replace, activate, deactivate
 * and remove need {password}: 403 invalid_password (attemptsLeft), 423 locked. 400 invalid_key {reasons}, 404
 * key_not_found. A key's value is never returned: only last4.
 */
@Tag(name = "Integrations")
@RestController
@PreAuthorize("hasRole('OWNER')")
public class IntegrationController {

	private final IntegrationKeyService service;

	public IntegrationController(IntegrationKeyService service) {
		this.service = service;
	}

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

	@Operation(summary = "A service's keys (OWNER only)", description = "Sorted by name. 400 invalid_key (service).")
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
