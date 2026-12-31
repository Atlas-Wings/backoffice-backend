package ma.atlaswings.backoffice.configuration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.UserResponse;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The vehicle classes (PRD-21): a shared list in Configuration (Comfort, Luxury...). Not linked
 * to product prices for now (owner, model v2: prices are per people type, per option). Never
 * deleted, only turned off (like the rest of Configuration).
 */
@Service
public class VehicleClassService {

	static final String TARGET = "VEHICLE_CLASS";

	static final int DESCRIPTION_MAX = 200;

	/** Max passengers of a class (batch 6); a by-vehicle row's maxPeople is at most it. */
	static final int CAPACITY_MAX = 60;

	private static final String SELECT = """
			SELECT v.id, v.name, v.description, v.display_order, v.active, v.capacity, v.max_bags, v.min_passengers,
			       v.created_at,
			       v.updated_at,
			       u.id AS by_id, u.display_name AS by_name
			FROM vehicle_classes v LEFT JOIN users u ON u.id = v.updated_by""";

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	private final VehicleClassImageService images;

	private final tools.jackson.databind.json.JsonMapper json;

	public VehicleClassService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock, VehicleClassImageService images,
			tools.jackson.databind.json.JsonMapper json) {
		this.json = json;
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
		this.images = images;
	}

	/** Every class with its images (cover first). */
	@Transactional(readOnly = true)
	public List<VehicleClassResponse> list() {
		return withImages(
				this.jdbc.query(SELECT + " ORDER BY v.display_order, lower(v.name)", VehicleClassService::row));
	}

	@Transactional(readOnly = true)
	public VehicleClassResponse get(UUID id) {
		return withImages(this.jdbc.query(SELECT + " WHERE v.id = ?", VehicleClassService::row, id))
			.stream()
			.findFirst()
			.orElseThrow(VehicleClassService::notFound);
	}

	/**
	 * Deletes a class no booking uses, with its images (the files go after the commit).
	 * @throws ApiException 404 vehicle_class_not_found, 409 vehicle_class_in_use
	 */
	@Transactional
	public void delete(UUID actorId, UUID id) {
		if (this.jdbc.queryForList("SELECT id FROM vehicle_classes WHERE id = ? FOR UPDATE", UUID.class, id).isEmpty()) {
			throw notFound();
		}
		VehicleClassResponse before = get(id);
		Integer used = this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE vehicle_class_id = ?",
				Integer.class, id);
		if (used != null && used > 0) {
			throw ConfigRules.conflict("vehicle_class_in_use",
					"Bookings use this vehicle class (" + used + "). Turn it off instead.");
		}
		List<String> keys = this.images.keys(id);
		this.jdbc.update("DELETE FROM vehicle_classes WHERE id = ?", id);
		Map<String, Object> old = values(before);
		old.put("images", keys.size());
		this.auditLog.record(AuditAction.VEHICLE_CLASS_DELETED, actorId, TARGET, id, old, null);
		this.images.deleteAfterCommit(keys);
	}

	private List<VehicleClassResponse> withImages(List<VehicleClassResponse> classes) {
		Map<UUID, List<VehicleClassImageService.ImageResponse>> found = this.images
			.images(classes.stream().map(VehicleClassResponse::id).toList());
		return classes.stream()
			.map((c) -> new VehicleClassResponse(c.id(), c.name(), c.description(), c.displayOrder(), c.active(),
					c.capacity(), c.maxBags(), c.minCapacity(), c.createdAt(), c.updatedAt(), c.updatedBy(),
					found.getOrDefault(c.id(), List.of())))
			.toList();
	}

	static ApiException notFound() {
		return ConfigRules.notFound("vehicle_class_not_found", "Vehicle class not found");
	}

	/** @throws ApiException 400 validation_error, 409 vehicle_class_name_taken */
	@Transactional
	public VehicleClassResponse create(UUID actorId, VehicleClassRequest body) {
		String name = name(body);
		String description = description(body);
		Integer capacity = capacity(body, true);
		Integer maxBags = maxBags(body);
		Integer minCapacity = minCapacity(body.minCapacity(), capacity, true);
		requireFreeName(name, null);
		UUID id = UUID.randomUUID();
		Integer last = this.jdbc.queryForObject("SELECT coalesce(max(display_order), 0) FROM vehicle_classes",
				Integer.class);
		boolean active = (body.active() == null) || body.active();
		Instant now = this.clock.instant();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, description, display_order, active, capacity, max_bags,
				                             min_passengers, created_at, updated_at, updated_by)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, name, description, last + 1, active, capacity, maxBags,
				minCapacity, Timestamp.from(now), Timestamp.from(now), actorId);
		VehicleClassResponse created = get(id);
		this.auditLog.record(AuditAction.VEHICLE_CLASS_CREATED, actorId, TARGET, id, null, values(created));
		return created;
	}

	/**
	 * The raw PUT body (owner, 2026-12-31): minCapacity left out = unchanged (an old hub tab), null = cleared.
	 * @throws ApiException 404, 400, 409
	 */
	@Transactional
	public VehicleClassResponse update(UUID actorId, UUID id, tools.jackson.databind.JsonNode raw) {
		if (raw == null || !raw.isObject()) {
			throw ConfigRules.invalid("body: required");
		}
		VehicleClassRequest body;
		try {
			body = this.json.treeToValue(raw, VehicleClassRequest.class);
		}
		catch (RuntimeException ex) {
			throw ConfigRules.invalid("body: not valid");
		}
		return update(actorId, id, body, raw.has("minCapacity"));
	}

	/** Name and description; active, capacity and maxBags left out = unchanged. @throws ApiException 404, 400, 409 */
	@Transactional
	public VehicleClassResponse update(UUID actorId, UUID id, VehicleClassRequest body) {
		return update(actorId, id, body, body != null && body.minCapacity() != null);
	}

	private VehicleClassResponse update(UUID actorId, UUID id, VehicleClassRequest body, boolean minGiven) {
		VehicleClassResponse before = get(id);
		String name = name(body);
		String description = description(body);
		requireFreeName(name, id);
		boolean active = (body.active() != null) ? body.active() : before.active();
		Integer given = capacity(body, false);
		Integer capacity = (given != null) ? given : before.capacity();
		Integer bags = maxBags(body);
		Integer maxBags = (bags != null) ? bags : before.maxBags();
		Integer minCapacity = minGiven ? minCapacity(body.minCapacity(), capacity, true) : before.minCapacity();
		if (!minGiven && minCapacity != null && capacity != null && capacity < minCapacity) {
			throw ConfigRules.invalid("capacity: not under the min passengers (" + minCapacity + ")");
		}
		VehicleClassResponse probe = new VehicleClassResponse(id, name, description, before.displayOrder(), active,
				capacity, maxBags, minCapacity, null, null, null, List.of());
		if (!values(before).equals(values(probe))) {
			this.jdbc.update("""
					UPDATE vehicle_classes SET name = ?, description = ?, active = ?, capacity = ?, max_bags = ?,
					       min_passengers = ?, updated_at = ?, updated_by = ?
					WHERE id = ?""", name, description, active, capacity, maxBags, minCapacity,
					Timestamp.from(this.clock.instant()), actorId, id);
			this.auditLog.record(AuditAction.VEHICLE_CLASS_UPDATED, actorId, TARGET, id, values(before),
					values(probe));
		}
		return get(id);
	}

	@Transactional
	public VehicleClassResponse setActive(UUID actorId, UUID id, boolean active) {
		VehicleClassResponse before = get(id);
		if (before.active() != active) {
			this.jdbc.update("UPDATE vehicle_classes SET active = ?, updated_at = ?, updated_by = ? WHERE id = ?",
					active, Timestamp.from(this.clock.instant()), actorId, id);
			this.auditLog.record(active ? AuditAction.VEHICLE_CLASS_ACTIVATED : AuditAction.VEHICLE_CLASS_DEACTIVATED,
					actorId, TARGET, id, Map.of("active", !active), Map.of("active", active));
		}
		return get(id);
	}

	/** Every id once, first = 1. @throws ApiException 400 invalid_order */
	@Transactional
	public List<VehicleClassResponse> reorder(UUID actorId, List<UUID> ids) {
		List<UUID> before = list().stream().map(VehicleClassResponse::id).toList();
		if (ids == null || ids.size() != before.size() || !new HashSet<>(before).equals(new HashSet<>(ids))) {
			throw ApiException.badRequest("invalid_order", "The order is not valid",
					List.of("ids: every vehicle class id, each once"));
		}
		if (!before.equals(ids)) {
			Timestamp now = Timestamp.from(this.clock.instant());
			for (int i = 0; i < ids.size(); i++) {
				this.jdbc.update("""
						UPDATE vehicle_classes SET display_order = ?, updated_at = ?, updated_by = ?
						WHERE id = ? AND display_order <> ?""", i + 1, now, actorId, ids.get(i), i + 1);
			}
			this.auditLog.record(AuditAction.VEHICLE_CLASSES_REORDERED, actorId, TARGET, null, Map.of("ids", before),
					Map.of("ids", ids));
		}
		return list();
	}

	private void requireFreeName(String name, UUID self) {
		List<UUID> same = this.jdbc.queryForList("SELECT id FROM vehicle_classes WHERE lower(name) = ?", UUID.class,
				name.toLowerCase(Locale.ROOT));
		if (same.stream().anyMatch((other) -> !other.equals(self))) {
			throw ConfigRules.conflict("vehicle_class_name_taken", "This name is already used");
		}
	}

	private static String name(VehicleClassRequest body) {
		return ConfigRules.required((body != null) ? body.name() : null, "name", ConfigRules.NAME_MIN,
				ConfigRules.NAME_MAX);
	}

	/** Max passengers, 1 to 60 (batch 6): required on create; on edit left out = unchanged. */
	private static Integer capacity(VehicleClassRequest body, boolean required) {
		Integer value = body.capacity();
		if (value == null && !required) {
			return null;
		}
		if (value == null || value < 1 || value > CAPACITY_MAX) {
			throw ConfigRules.invalid("capacity: 1 to " + CAPACITY_MAX);
		}
		return value;
	}

	/** Max bags 0..60 (transfer form): optional; left out = none (create) or unchanged (edit). */
	private static Integer maxBags(VehicleClassRequest body) {
		Integer value = body.maxBags();
		if (value != null && (value < 0 || value > CAPACITY_MAX)) {
			throw ConfigRules.invalid("maxBags: 0 to " + CAPACITY_MAX);
		}
		return value;
	}

	/** Min passengers (owner, 2026-12-31): optional, 1 to the class's max passengers; null = no rule. */
	private static Integer minCapacity(Integer value, Integer capacity, boolean check) {
		if (value == null || !check) {
			return value;
		}
		int max = (capacity != null) ? capacity : CAPACITY_MAX;
		if (value < 1 || value > max) {
			throw ConfigRules.invalid("minCapacity: 1 to the max passengers (" + max + ")");
		}
		return value;
	}

	private static String description(VehicleClassRequest body) {
		return ConfigRules.optional(body.description(), "description", DESCRIPTION_MAX);
	}

	private static Map<String, Object> values(VehicleClassResponse item) {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("name", item.name());
		values.put("description", item.description());
		values.put("active", item.active());
		values.put("capacity", item.capacity());
		values.put("maxBags", item.maxBags());
		values.put("minCapacity", item.minCapacity());
		return values;
	}

	private static VehicleClassResponse row(ResultSet rs, int n) throws SQLException {
		UUID byId = rs.getObject("by_id", UUID.class);
		return new VehicleClassResponse(rs.getObject("id", UUID.class), rs.getString("name"),
				rs.getString("description"), rs.getInt("display_order"), rs.getBoolean("active"),
				rs.getObject("capacity", Integer.class), rs.getObject("max_bags", Integer.class),
				rs.getObject("min_passengers", Integer.class), rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant(),
				(byId != null) ? new UserResponse.Inviter(byId, rs.getString("by_name")) : null, List.of());
	}

	/**
	 * @param name 2 to 60 characters, unique (case does not matter)
	 * @param description the short line, optional, 200 characters at most
	 * @param active left out: true (create) or unchanged (edit)
	 * @param capacity max passengers 1..60 (batch 6): required on create; left out on edit = unchanged
	 */
	public record VehicleClassRequest(String name, String description, Boolean active, Integer capacity,
			Integer maxBags, Integer minCapacity) {

		public VehicleClassRequest(String name, String description, Boolean active) {
			this(name, description, active, null, null, null);
		}

		public VehicleClassRequest(String name, String description, Boolean active, Integer capacity,
				Integer maxBags) {
			this(name, description, active, capacity, maxBags, null);
		}

	}

	/**
	 * @param capacity max passengers; null for classes made before batch 6 (fill it before a by-vehicle option)
	 * @param maxBags max bags (transfer form); null = no bag limit
	 * @param minCapacity min passengers (owner, 2026-12-31): under it the car is not offered; null = no rule
	 * @param images cover first (design/vehicle-class-images)
	 */
	public record VehicleClassResponse(UUID id, String name, String description, int displayOrder, boolean active,
			Integer capacity, Integer maxBags, Integer minCapacity, Instant createdAt, Instant updatedAt, UserResponse.Inviter updatedBy,
			List<VehicleClassImageService.ImageResponse> images) {
	}

}
