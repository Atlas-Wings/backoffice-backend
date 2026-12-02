package ma.atlaswings.backoffice.configuration;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Channels (CFG-13..18). Every change goes to the action log (CFG-02). */
@Service
public class ChannelService {

	static final String TARGET = "CHANNEL";

	static final Pattern CODE = Pattern.compile("[a-z0-9-]{1,24}");

	private final ChannelRepository channels;

	private final UserRepository users;

	private final ConfigUsage usage;

	private final AuditLog auditLog;

	private final Clock clock;

	public ChannelService(ChannelRepository channels, UserRepository users, ConfigUsage usage, AuditLog auditLog,
			Clock clock) {
		this.channels = channels;
		this.users = users;
		this.usage = usage;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<ChannelResponse> list() {
		return this.channels.findAllOrdered().stream().map(this::response).toList();
	}

	@Transactional(readOnly = true)
	public ChannelResponse get(UUID id) {
		return response(find(id));
	}

	/** @throws ApiException 400 validation_error / invalid_channel_code, 409 channel_name_taken / channel_code_taken */
	@Transactional
	public ChannelResponse create(UUID actorId, ChannelRequest body) {
		String name = name(body);
		String code = code(body);
		if (this.channels.existsByNameIgnoreCase(name)) {
			throw nameTaken();
		}
		if (this.channels.existsByCode(code)) {
			throw codeTaken();
		}
		Channel channel = new Channel(name, code, (body.active() == null) || body.active(), actor(actorId), now());
		this.channels.saveAndFlush(channel);
		this.auditLog.record(AuditAction.CHANNEL_CREATED, actorId, TARGET, channel.getId(), null, channel.values());
		return response(channel);
	}

	/** @throws ApiException 409 channel_built_in for Direct and SEO */
	@Transactional
	public ChannelResponse update(UUID actorId, UUID id, ChannelRequest body) {
		Channel channel = editable(id);
		String name = name(body);
		String code = code(body);
		if (this.channels.existsByNameIgnoreCaseAndIdNot(name, id)) {
			throw nameTaken();
		}
		if (this.channels.existsByCodeAndIdNot(code, id)) {
			throw codeTaken();
		}
		Map<String, Object> before = channel.values();
		channel.update(name, code, (body.active() != null) ? body.active() : channel.isActive(), actor(actorId), now());
		this.channels.flush();
		if (!before.equals(channel.values())) {
			this.auditLog.record(AuditAction.CHANNEL_UPDATED, actorId, TARGET, id, before, channel.values());
		}
		return response(channel);
	}

	@Transactional
	public ChannelResponse setActive(UUID actorId, UUID id, boolean active) {
		Channel channel = editable(id);
		if (channel.isActive() != active) {
			channel.setActive(active, actor(actorId), now());
			this.auditLog.record(active ? AuditAction.CHANNEL_ACTIVATED : AuditAction.CHANNEL_DEACTIVATED, actorId,
					TARGET, id, Map.of("active", !active), Map.of("active", active));
		}
		return response(channel);
	}

	@Transactional(readOnly = true)
	public Channel find(UUID id) {
		return this.channels.findById(id)
			.orElseThrow(() -> ConfigRules.notFound("channel_not_found", "Channel not found"));
	}

	private Channel editable(UUID id) {
		Channel channel = find(id);
		if (channel.isBuiltIn()) {
			throw ConfigRules.conflict("channel_built_in",
					channel.getName() + " is built in: it can't be edited or deactivated");
		}
		return channel;
	}

	private ChannelResponse response(Channel channel) {
		return new ChannelResponse(channel.getId(), channel.getName(), channel.getCode(), channel.isActive(),
				channel.isBuiltIn(), this.usage.requestCount30d(channel.getId()), channel.getCreatedAt(),
				channel.getUpdatedAt(), ConfigRules.person(channel.getUpdatedBy()));
	}

	private User actor(UUID actorId) {
		return this.users.findById(actorId).orElseThrow(ApiException::unauthorized);
	}

	private static String name(ChannelRequest body) {
		return ConfigRules.required(body.name(), "name", ConfigRules.NAME_MIN, ConfigRules.NAME_MAX);
	}

	private static String code(ChannelRequest body) {
		String code = (body.code() != null) ? body.code().trim() : "";
		if (!CODE.matcher(code).matches()) {
			throw ApiException.badRequest("invalid_channel_code", "The channel code is not valid",
					List.of("code: 1 to 24 small letters, digits or -"));
		}
		return code;
	}

	private static ApiException nameTaken() {
		return ConfigRules.conflict("channel_name_taken", "A channel with this name already exists");
	}

	private static ApiException codeTaken() {
		return ConfigRules.conflict("channel_code_taken", "Another channel already uses this code");
	}

	private Instant now() {
		return this.clock.instant();
	}

}
