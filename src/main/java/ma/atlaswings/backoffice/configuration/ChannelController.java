package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Configuration")
@RestController
@RequestMapping("/api/config/channels")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class ChannelController {

	private final ChannelService service;

	private final ChannelStats stats;

	private final ma.atlaswings.backoffice.permission.PermissionService permissions;

	public ChannelController(ChannelService service, ChannelStats stats,
			ma.atlaswings.backoffice.permission.PermissionService permissions) {
		this.service = service;
		this.stats = stats;
		this.permissions = permissions;
	}

	@Operation(summary = "All channels", description = "Direct and SEO first, then by name.")
	@RequiresPermission("channels.view")
	@GetMapping
	public List<ChannelResponse> list() {
		return this.service.list();
	}

	@Operation(summary = "Visits and requests per channel",
			description = "from and to: days YYYY-MM-DD (Africa/Casablanca), both included, at most 366 days. "
					+ "Series: one point per day, or per week (Monday start) when the range is over 90 days. "
					+ "Optional brandId. 400 invalid_range.")
	@RequiresPermission("channels.view")
	@GetMapping("/stats")
	public ChannelStatsResponse stats(@RequestParam(required = false) String from,
			@RequestParam(required = false) String to, @RequestParam(required = false) UUID brandId) {
		return this.stats.of(from, to, brandId);
	}

	@Operation(summary = "One channel")
	@RequiresPermission("channels.view")
	@GetMapping("/{id}")
	public ChannelResponse get(@PathVariable UUID id) {
		return this.service.get(id);
	}

	@Operation(summary = "New channel", description = "400 validation_error or invalid_channel_code, "
			+ "409 channel_name_taken or channel_code_taken.")
	@RequiresPermission("channels.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public ChannelResponse create(@AuthenticationPrincipal AuthUser actor, @RequestBody ChannelRequest body) {
		return this.service.create(actor.id(), body);
	}

	@Operation(summary = "Edit a channel", description = "409 channel_built_in for Direct and SEO.")
	@RequiresPermission("channels.edit")
	@PutMapping("/{id}")
	public ChannelResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody ChannelRequest body) {
		// Turning on/off is "channels.delete" (shown as "Turn on/off"), also through this PUT.
		if (body != null && body.active() != null && body.active() != this.service.get(id).active()) {
			this.permissions.require(actor.id(), actor.role(), "channels.delete");
		}
		return this.service.update(actor.id(), id, body);
	}

	@Operation(summary = "Activate a channel", description = "409 channel_built_in for Direct and SEO.")
	@RequiresPermission("channels.delete")
	@PostMapping("/{id}/activate")
	public ChannelResponse activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Deactivate a channel", description = "No new links; old requests keep it. "
			+ "409 channel_built_in for Direct and SEO. Channels are never deleted (owner decision): "
			+ "DELETE answers 405.")
	@RequiresPermission("channels.delete")
	@PostMapping("/{id}/deactivate")
	public ChannelResponse deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.service.setActive(actor.id(), id, false);
	}

}
