package ma.atlaswings.backoffice.audit;

import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.PageResponse;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The action log, read only. There is no endpoint to change or delete it (ACC-20). */
@Tag(name = "Action log", description = "Read only. OWNER only (owner decision): MANAGER and FLEET get 403.")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class AuditController {

	private final AuditQueryService service;

	public AuditController(AuditQueryService service) {
		this.service = service;
	}

	@Operation(summary = "Search the action log",
			description = "Newest first, paged (page 0-based, size 1 to 100). Filters: userId (actor or target user), "
					+ "action, category, from (inclusive) and to (exclusive) as ISO-8601 instants "
					+ "(e.g. 2026-12-01T00:00:00Z), targetType, targetId.")
	@RequiresPermission("action-log.view")
	@GetMapping("/api/audit")
	public PageResponse<AuditEntryResponse> search(@AuthenticationPrincipal AuthUser actor,
			@RequestParam(required = false) UUID userId, @RequestParam(required = false) String action,
			@RequestParam(required = false) AuditCategory category, @RequestParam(required = false) Instant from,
			@RequestParam(required = false) Instant to, @RequestParam(required = false) String targetType,
			@RequestParam(required = false) String targetId, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "50") int size) {
		return this.service.search(actor.id(), userId, action, category, from, to, targetType, targetId, page, size);
	}

}
