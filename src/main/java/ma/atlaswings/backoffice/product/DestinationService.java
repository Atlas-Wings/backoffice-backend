package ma.atlaswings.backoffice.product;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import tools.jackson.databind.JsonNode;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Destinations (batch 5): coloured place tags on products, many-to-many, managed like labels. A
 * turned-off destination stays on the products that have it but can't be added again. Deleting one
 * removes it from its products.
 */
@Service
public class DestinationService {

	static final String TARGET = "DESTINATION";

	/** The named colours (a custom #rrggbb is allowed too, see TagColours). */
	public static final List<String> COLOURS = TagColours.NAMED;

	static final int NAME_MAX = 60;

	private static final String SELECT = """
			SELECT l.id, l.name, l.colour, l.active, l.created_at, l.updated_at,
			       (SELECT count(*) FROM product_destinations pd WHERE pd.destination_id = l.id) AS product_count
			FROM destinations l""";

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	public DestinationService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/** @param active null = all */
	@Transactional(readOnly = true)
	public List<Destination> list(Boolean active) {
		return (active == null) ? this.jdbc.query(SELECT + " ORDER BY lower(l.name), l.id", this::destination)
				: this.jdbc.query(SELECT + " WHERE l.active = ? ORDER BY lower(l.name), l.id", this::destination, active);
	}

	/** @throws ApiException 404 destination_not_found */
	@Transactional(readOnly = true)
	public Destination get(UUID id) {
		return this.jdbc.query(SELECT + " WHERE l.id = ?", this::destination, id)
			.stream()
			.findFirst()
			.orElseThrow(DestinationService::notFound);
	}

	/** @throws ApiException 400 invalid_destination, 409 destination_name_taken */
	@Transactional
	public Destination create(UUID actorId, JsonNode body) {
		Map<String, Object> values = check(body, true);
		UUID id = UUID.randomUUID();
		Timestamp now = Timestamp.from(this.clock.instant());
		try {
			this.jdbc.update("""
					INSERT INTO destinations (id, name, colour, active, created_at, updated_at, updated_by)
					VALUES (?, ?, ?, TRUE, ?, ?, ?)""", id, values.get("name"),
					values.getOrDefault("colour", COLOURS.get(0)), now, now, actorId);
		}
		catch (DuplicateKeyException ex) {
			throw nameTaken();
		}
		Destination created = get(id);
		this.auditLog.record(AuditAction.DESTINATION_CREATED, actorId, TARGET, id, null,
				Map.of("name", created.name(), "colour", created.colour()));
		return created;
	}

	/**
	 * Name and/or colour, like labels (owner, 2026-12-21: the batch-10 lock is undone); only what is sent
	 * changes. Products keep the destination by id, so a new name shows everywhere.
	 * @throws ApiException 400 invalid_destination, 404, 409 destination_name_taken
	 */
	@Transactional
	public Destination update(UUID actorId, UUID id, JsonNode body) {
		Destination before = lock(id);
		Map<String, Object> values = check(body, false);
		String name = (String) values.getOrDefault("name", before.name());
		String colour = (String) values.getOrDefault("colour", before.colour());
		if (name.equals(before.name()) && colour.equals(before.colour())) {
			return before;
		}
		try {
			this.jdbc.update("UPDATE destinations SET name = ?, colour = ?, updated_at = ?, updated_by = ? WHERE id = ?",
					name, colour, Timestamp.from(this.clock.instant()), actorId, id);
		}
		catch (DuplicateKeyException ex) {
			throw nameTaken();
		}
		this.auditLog.record(AuditAction.DESTINATION_UPDATED, actorId, TARGET, id,
				Map.of("name", before.name(), "colour", before.colour()), Map.of("name", name, "colour", colour));
		return get(id);
	}

	/** @throws ApiException 400 invalid_destination, 404 destination_not_found */
	@Transactional
	public Destination setActive(UUID actorId, UUID id, JsonNode body) {
		JsonNode active = (body != null && body.isObject()) ? body.get("active") : null;
		if (active == null || !active.isBoolean() || body.size() != 1) {
			throw invalid(List.of("active: true or false (and nothing else)"));
		}
		Destination before = lock(id);
		if (before.active() != active.booleanValue()) {
			this.jdbc.update("UPDATE destinations SET active = ?, updated_at = ?, updated_by = ? WHERE id = ?",
					active.booleanValue(), Timestamp.from(this.clock.instant()), actorId, id);
			this.auditLog.record(active.booleanValue() ? AuditAction.DESTINATION_ACTIVATED : AuditAction.DESTINATION_DEACTIVATED,
					actorId, TARGET, id, Map.of("active", before.active()), Map.of("active", active.booleanValue()));
		}
		return get(id);
	}

	/** Also when used: it is removed from its products first. @throws ApiException 404 */
	@Transactional
	public Removed delete(UUID actorId, UUID id) {
		Destination before = lock(id);
		int removed = this.jdbc.update("DELETE FROM product_destinations WHERE destination_id = ?", id);
		this.jdbc.update("DELETE FROM destinations WHERE id = ?", id);
		this.auditLog.record(AuditAction.DESTINATION_DELETED, actorId, TARGET, id,
				Map.of("name", before.name(), "colour", before.colour(), "productCount", removed), null);
		return new Removed(removed);
	}

	// ---------------------------------------------------------------- products

	/** A product's destinations, by name. */
	@Transactional(readOnly = true)
	public List<DestinationRef> ofProduct(UUID productId) {
		return this.jdbc.query("""
				SELECT l.id, l.name, l.colour, l.active FROM product_destinations pd JOIN destinations l ON l.id = pd.destination_id
				WHERE pd.product_id = ? ORDER BY lower(l.name), l.id""", (rs, n) -> new DestinationRef(
				rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("colour"), rs.getBoolean("active")),
				productId);
	}

	/** The destinations of many products at once (the list). */
	@Transactional(readOnly = true)
	public Map<UUID, List<DestinationRef>> ofProducts(Collection<UUID> productIds) {
		Map<UUID, List<DestinationRef>> found = new LinkedHashMap<>();
		if (productIds.isEmpty()) {
			return found;
		}
		this.jdbc.query("""
				SELECT pd.product_id, l.id, l.name, l.colour, l.active FROM product_destinations pd
				JOIN destinations l ON l.id = pd.destination_id WHERE pd.product_id = ANY (?)
				ORDER BY lower(l.name), l.id""", (rs) -> {
			found.computeIfAbsent(rs.getObject("product_id", UUID.class), (k) -> new ArrayList<>())
				.add(new DestinationRef(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("colour"),
						rs.getBoolean("active")));
		}, (Object) productIds.toArray(new UUID[0]));
		return found;
	}

	/**
	 * Checks the destinationIds of a product create or update (repeats ignored). Unknown ids, and
	 * turned-off destinations the product doesn't have yet, are refused.
	 * @param current the product's destinations now (empty for a new product)
	 * @return the reasons (empty = fine), each "destinationIds[i]: ..."
	 */
	public List<String> problems(List<UUID> destinationIds, Set<UUID> current) {
		List<String> reasons = new ArrayList<>();
		if (destinationIds == null) {
			return reasons;
		}
		Map<UUID, Boolean> active = new LinkedHashMap<>();
		List<UUID> ids = destinationIds.stream().filter((id) -> id != null).distinct().toList();
		if (!ids.isEmpty()) {
			this.jdbc.query("SELECT id, active FROM destinations WHERE id = ANY (?)",
					(rs) -> {
						active.put(rs.getObject("id", UUID.class), rs.getBoolean("active"));
					}, (Object) ids.toArray(new UUID[0]));
		}
		for (int i = 0; i < destinationIds.size(); i++) {
			UUID id = destinationIds.get(i);
			if (id == null || !active.containsKey(id)) {
				reasons.add("destinationIds[" + i + "]: unknown destination");
			}
			else if (!active.get(id) && !current.contains(id)) {
				reasons.add("destinationIds[" + i + "]: this destination is turned off");
			}
		}
		return reasons;
	}

	/**
	 * Sets a product's destinations (checked before with {@link #problems}). Writes
	 * PRODUCT_DESTINATIONS_CHANGED when they change.
	 */
	@Transactional
	public void setForProduct(UUID actorId, UUID productId, List<UUID> destinationIds) {
		List<DestinationRef> before = ofProduct(productId);
		Set<UUID> next = new LinkedHashSet<>(destinationIds.stream().filter((id) -> id != null).toList());
		Set<UUID> old = new LinkedHashSet<>(before.stream().map(DestinationRef::id).toList());
		if (next.equals(old)) {
			return;
		}
		this.jdbc.update("DELETE FROM product_destinations WHERE product_id = ?", productId);
		for (UUID id : next) {
			this.jdbc.update("INSERT INTO product_destinations (product_id, destination_id) VALUES (?, ?)", productId, id);
		}
		List<DestinationRef> after = ofProduct(productId);
		this.auditLog.record(AuditAction.PRODUCT_DESTINATIONS_CHANGED, actorId, ProductService.TARGET, productId, null,
				Map.of("added", after.stream().filter((l) -> !old.contains(l.id())).map(DestinationRef::name).toList(),
						"removed", before.stream().filter((l) -> !next.contains(l.id())).map(DestinationRef::name).toList()));
	}

	// ---------------------------------------------------------------- helpers

	private Destination lock(UUID id) {
		if (this.jdbc.queryForList("SELECT id FROM destinations WHERE id = ? FOR UPDATE", UUID.class, id).isEmpty()) {
			throw notFound();
		}
		return get(id);
	}

	/** name (required on create) and colour; no other keys. */
	private static Map<String, Object> check(JsonNode body, boolean create) {
		List<String> reasons = new ArrayList<>();
		Map<String, Object> values = new LinkedHashMap<>();
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		for (String key : body.propertyNames()) {
			if (!"name".equals(key) && !"colour".equals(key)) {
				reasons.add(key + ": unknown field");
			}
		}
		JsonNode name = body.get("name");
		if (name != null || create) {
			String text = (name != null && name.isString()) ? name.stringValue().strip().replaceAll("\\s+", " ") : "";
			if (text.isEmpty() || text.length() > NAME_MAX) {
				reasons.add("name: 1 to " + NAME_MAX + " characters");
			}
			else {
				values.put("name", text);
			}
		}
		JsonNode colour = body.get("colour");
		if (colour != null) {
			String text = colour.isString() ? TagColours.normalize(colour.stringValue()) : null;
			if (text == null) {
				reasons.add("colour: " + TagColours.RULE);
			}
			else {
				values.put("colour", text);
			}
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return values;
	}

	private Destination destination(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
		return new Destination(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("colour"),
				rs.getBoolean("active"), rs.getLong("product_count"), instant(rs, "created_at"),
				instant(rs, "updated_at"));
	}

	private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
		return rs.getTimestamp(column).toInstant();
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_destination", "The destination is not valid", reasons);
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "destination_not_found", "Destination not found");
	}

	private static ApiException nameTaken() {
		return new ApiException(HttpStatus.CONFLICT, "destination_name_taken", "A destination with this name already exists");
	}

	/** @param productCount products that have it (on or off) */
	public record Destination(UUID id, String name, String colour, boolean active, long productCount, Instant createdAt,
			Instant updatedAt) {
	}

	/** A destination on a product. */
	public record DestinationRef(UUID id, String name, String colour, boolean active) {
	}

	public record Removed(int removedFromProducts) {
	}

}
