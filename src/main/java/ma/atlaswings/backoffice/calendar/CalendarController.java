package ma.atlaswings.backoffice.calendar;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.PermissionService;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.calendar.CalendarResponse.CalendarRange;
import ma.atlaswings.backoffice.calendar.CalendarResponse.Rule;
import ma.atlaswings.backoffice.calendar.CalendarResponse.RuleInput;
import ma.atlaswings.backoffice.calendar.CalendarResponse.RulePreview;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Calendar", description = "Module 5. OWNER and MANAGER (CAL-01); FLEET gets 403 (CAL-02). Rules go to "
		+ "the action log, category OPERATIONS. Contract: design/calendar/api-contract.md.")
@RestController
@RequestMapping("/api/calendar")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class CalendarController {

	private final CalendarService calendar;

	private final PermissionService permissions;

	public CalendarController(CalendarService calendar, PermissionService permissions) {
		this.calendar = calendar;
		this.permissions = permissions;
	}

	/** STOP needs calendar.stop; a price rule (RAISE, raise or lower) needs calendar.price. */
	private void requireKind(AuthUser actor, RuleInput body) {
		String kind = (body != null && body.kind() != null) ? body.kind().strip().toUpperCase(java.util.Locale.ROOT)
				: "";
		if ("STOP".equals(kind) || "RAISE".equals(kind)) {
			this.permissions.require(actor.id(), actor.role(), "STOP".equals(kind) ? "calendar.stop" : "calendar.price");
		}
	}

	@Operation(summary = "The calendar", description = "from, to (at most 62 days). Filters: categoryId, brandId, "
			+ "productId, assignedTo (id or none), status (comma list; default NEW,CONFIRMED,ASSIGNED).")
	@RequiresPermission("calendar.view")
	@GetMapping
	public CalendarRange range(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
			@RequestParam(required = false) UUID categoryId, @RequestParam(required = false) UUID brandId,
			@RequestParam(required = false) UUID productId, @RequestParam(required = false) String assignedTo,
			@RequestParam(required = false) String status) {
		return this.calendar.range(
				new CalendarService.Filters(from, to, categoryId, brandId, productId, assignedTo, status));
	}

	@Operation(summary = "The stops and price rises", description = "include: active (default) or all.")
	@RequiresPermission("calendar.view")
	@GetMapping("/rules")
	public List<Rule> rules(@RequestParam(required = false) String include) {
		return this.calendar.rules(include);
	}

	@Operation(summary = "What a rule would do", description = "Bookings kept, products affected, a price example.")
	@RequiresPermission({ "calendar.stop", "calendar.price" })
	@PostMapping("/rules/preview")
	public RulePreview preview(@AuthenticationPrincipal AuthUser actor, @RequestBody(required = false) RuleInput body) {
		requireKind(actor, body);
		return this.calendar.preview(body);
	}

	@Operation(summary = "Stop reservations or raise the price", description = "400 invalid_rule.")
	@RequiresPermission({ "calendar.stop", "calendar.price" })
	@PostMapping("/rules")
	@ResponseStatus(HttpStatus.CREATED)
	public Rule create(@AuthenticationPrincipal AuthUser actor, @RequestBody(required = false) RuleInput body) {
		requireKind(actor, body);
		return this.calendar.create(actor.id(), body);
	}

	@Operation(summary = "Reopen or remove", description = "Deletes the rule. 404 calendar_rule_not_found.")
	@RequiresPermission("calendar.rules.remove")
	@DeleteMapping("/rules/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.calendar.delete(actor.id(), id);
	}

}
