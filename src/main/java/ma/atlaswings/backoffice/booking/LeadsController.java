package ma.atlaswings.backoffice.booking;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.publicform.BookingLeads;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Unfinished bookings", description = "Batch 21: booking form visits that stopped after step 2 or 3. "
		+ "Contract: design/batch-21/unfinished-bookings-contract.md.")
@RestController
@RequestMapping("/api/bookings/leads")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class LeadsController {

	private final BookingLeads leads;

	public LeadsController(BookingLeads leads) {
		this.leads = leads;
	}

	@Operation(summary = "The unfinished bookings", description = "Newest change first. status (NEW, CONTACTED, "
			+ "NOT_CONTACTING, CONVERTED; left out = all but CONVERTED), hasContact (email or phone), search (name, "
			+ "email, phone, product), page, size (25). counts: NEW, CONTACTED, NOT_CONTACTING (status filter left out).")
	@RequiresPermission("bookings.view")
	@GetMapping
	public BookingLeads.Page list(@RequestParam(required = false) String status,
			@RequestParam(required = false) Boolean hasContact, @RequestParam(required = false) String search,
			@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
		return this.leads.list(status, hasContact, search, page, size);
	}

	/** @param status NEW, CONTACTED or NOT_CONTACTING */
	public record StatusChange(String status) {
	}

	@Operation(summary = "Mark an unfinished booking", description = "{status: NEW | CONTACTED | NOT_CONTACTING}. "
			+ "400 invalid_lead, 404 lead_not_found.")
	@RequiresPermission("bookings.edit")
	@PatchMapping("/{id}")
	public BookingLeads.Row setStatus(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) StatusChange body) {
		return this.leads.setStatus(actor.id(), id, (body != null) ? body.status() : null);
	}

	@Operation(summary = "Delete an unfinished booking", description = "204. 404 lead_not_found.")
	@RequiresPermission("bookings.edit")
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.leads.delete(actor.id(), id);
	}

	public record Ids(List<UUID> ids) {
	}

	@Operation(summary = "Delete many unfinished bookings", description = "{ids: 1 to 200} → {deleted}. Unknown ids "
			+ "are skipped. 400 invalid_lead.")
	@RequiresPermission("bookings.edit")
	@PostMapping("/delete")
	public Map<String, Integer> deleteMany(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) Ids body) {
		return Map.of("deleted", this.leads.deleteMany(actor.id(), (body != null) ? body.ids() : null));
	}

}
