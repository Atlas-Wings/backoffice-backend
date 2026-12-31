package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.transfer.TransferSettings;
import ma.atlaswings.backoffice.transfer.TransferSettingsService;
import ma.atlaswings.backoffice.user.UserResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Transfer products (design/transfer-product/backend-contract.md, batch 25). Stored in {@code products} with type
 * TRANSFER: name, category, slug, active (= Published), images, labels and destinations are shared with day trips;
 * the rest is the {@code transfer} JSON ({@link Data}). Prices are fixed per car class; deposit, night extra values
 * and extras come from Transfer settings. Nothing here changes the transfer form yet.
 * Zones and GOLF: design/transfer-product/zones-contract.md.
 */
@Service
public class TransferProductService {

	/**
	 * GOLF (owner, 2026-12-25): a special product to go and play golf: a pickup in its radius zone, its own golf
	 * course and back, for ONE fixed price (fixedPrice; prices per car class are not used yet).
	 */
	public static final List<String> KINDS = List.of("AIRPORT", "CITY_TO_CITY", "IN_CITY", "GOLF");

	public static final List<String> DIRECTIONS = List.of("BOTH", "FROM_AIRPORT", "TO_AIRPORT");

	static final String DRAFT = "DRAFT";

	static final String PUBLISHED = "PUBLISHED";

	static final int NAME_MAX = 80;

	static final int SHORT_DESCRIPTION_MAX = 300;

	/** The same limit as Transfer settings texts.infoBox. */
	static final int INFO_BOX_MAX = 1000;

	static final BigDecimal PRICE_MAX = new BigDecimal("100000");

	private static final Pattern HH_MM = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

	/** Day-trip columns a transfer does not use (NOT NULL in the table). */
	private static final String NEED_TO_KNOW = "{\"whatToBring\":[],\"notAllowed\":[],\"accessibility\":[],\"additionalInfo\":[]}";

	private static final String PICKUP = "{\"available\":false,\"note\":null}";

	private static final String PAYMENT = "{\"depositType\":\"none\",\"depositValue\":null,\"allowFullPayment\":true}";

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final ProductService products;

	private final TransferSettingsService settings;

	private final LabelService labels;

	private final DestinationService destinations;

	private final AuditLog auditLog;

	private final Clock clock;

	public TransferProductService(JdbcTemplate jdbc, JsonMapper json, ProductService products,
			TransferSettingsService settings, LabelService labels, DestinationService destinations, AuditLog auditLog,
			Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.products = products;
		this.settings = settings;
		this.labels = labels;
		this.destinations = destinations;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	// ---------------------------------------------------------------- shapes

	/**
	 * Create / update body. status left out: DRAFT (create) or unchanged (update). labelIds / destinationIds left
	 * out: none (create) or unchanged (update); optional for transfers. zones null or left out = none. infoBox
	 * (owner, 2026-12-26: per product, was Transfer settings texts.infoBox): 1000 characters at most, blank = null.
	 * showPhotoOnForm (owner, 2026-12-30): the cover photo on the transfer form; left out = kept (create: true). The
	 * website catalog and the hub always get the photos.
	 */
	public record Request(String status, String name, String kind, UUID categoryId, String shortDescription,
			String slug, List<UUID> labelIds, List<UUID> destinationIds, Route route, List<Price> prices,
			Boolean roundTripOn, Boolean nightExtraOn, Rules rules, TransferZones.Zones zones, BigDecimal fixedPrice,
			String infoBox, Boolean showPhotoOnForm) {

		public Request(String status, String name, String kind, UUID categoryId, String shortDescription,
				String slug, List<UUID> labelIds, List<UUID> destinationIds, Route route, List<Price> prices,
				Boolean roundTripOn, Boolean nightExtraOn, Rules rules, TransferZones.Zones zones,
				BigDecimal fixedPrice, String infoBox) {
			this(status, name, kind, categoryId, shortDescription, slug, labelIds, destinationIds, route, prices,
					roundTripOn, nightExtraOn, rules, zones, fixedPrice, infoBox, null);
		}

		public Request(String status, String name, String kind, UUID categoryId, String shortDescription,
				String slug, List<UUID> labelIds, List<UUID> destinationIds, Route route, List<Price> prices,
				Boolean roundTripOn, Boolean nightExtraOn, Rules rules, TransferZones.Zones zones,
				BigDecimal fixedPrice) {
			this(status, name, kind, categoryId, shortDescription, slug, labelIds, destinationIds, route, prices,
					roundTripOn, nightExtraOn, rules, zones, fixedPrice, null);
		}

		public Request(String status, String name, String kind, UUID categoryId, String shortDescription,
				String slug, List<UUID> labelIds, List<UUID> destinationIds, Route route, List<Price> prices,
				Boolean roundTripOn, Boolean nightExtraOn, Rules rules) {
			this(status, name, kind, categoryId, shortDescription, slug, labelIds, destinationIds, route, prices,
					roundTripOn, nightExtraOn, rules, null, null, null);
		}

	}

	/**
	 * Only the fields of the kind are kept. AIRPORT: airportId, direction (BOTH default), areaIds (cities served).
	 * CITY_TO_CITY: fromAreaId, toAreaId, bothWays (true default). IN_CITY: areaId. GOLF: fromAreaId (the hotel's
	 * city), golfCourseId, bothWays (true default).
	 */
	public record Route(UUID airportId, String direction, List<UUID> areaIds, UUID fromAreaId, UUID toAreaId,
			Boolean bothWays, UUID areaId, UUID golfCourseId) {

		public Route(UUID airportId, String direction, List<UUID> areaIds, UUID fromAreaId, UUID toAreaId,
				Boolean bothWays, UUID areaId) {
			this(airportId, direction, areaIds, fromAreaId, toAreaId, bothWays, areaId, null);
		}

	}

	/** EUR. roundTrip null = one way × 2 − the settings discount (the form computes it). */
	public record Price(UUID vehicleClassId, Boolean active, BigDecimal oneWay, BigDecimal roundTrip) {
	}

	/** null = same as Transfer settings. */
	public record Rules(Hours serviceHours, Integer minNoticeHours, FreeCancellation freeCancellation,
			Boolean flightRequired) {
	}

	public record Hours(String from, String to) {
	}

	/** hours null = no free cancellation. */
	public record FreeCancellation(Integer hours) {
	}

	/**
	 * The products.transfer JSON. showPhotoOnForm (owner, 2026-12-30): missing (stored before) = true.
	 */
	public record Data(String kind, String shortDescription, Route route, List<Price> prices, boolean roundTripOn,
			boolean nightExtraOn, Rules rules, TransferZones.Zones zones, BigDecimal fixedPrice, String infoBox,
			Boolean showPhotoOnForm) {

		public Data {
			showPhotoOnForm = !Boolean.FALSE.equals(showPhotoOnForm);
		}

		public Data(String kind, String shortDescription, Route route, List<Price> prices, boolean roundTripOn,
				boolean nightExtraOn, Rules rules, TransferZones.Zones zones, BigDecimal fixedPrice, String infoBox) {
			this(kind, shortDescription, route, prices, roundTripOn, nightExtraOn, rules, zones, fixedPrice, infoBox,
					true);
		}

		/** The cover photo shows on the transfer form. */
		public boolean showsPhoto() {
			return !Boolean.FALSE.equals(this.showPhotoOnForm);
		}

	}

	public record Image(UUID id, String url, int position) {
	}

	public record Ref(UUID id, String name) {
	}

	/**
	 * A transfer product. missing: fields whose settings place or car class was removed (or the class is off), e.g.
	 * "route.airportId", "route.areaIds[1]", "prices[0].vehicleClassId". warnings: transfer_form_off.
	 */
	public record View(UUID id, String type, String status, String name, String kind, UUID categoryId,
			String shortDescription, String slug, List<LabelService.LabelRef> labels,
			List<DestinationService.DestinationRef> destinations, Route route, List<Price> prices, boolean roundTripOn,
			boolean nightExtraOn, Rules rules, TransferZones.Zones zones, BigDecimal fixedPrice, String infoBox,
			boolean showPhotoOnForm, List<Image> images,
			List<String> missing,
			List<String> warnings, Instant createdAt, Instant updatedAt, UserResponse.Inviter updatedBy) {
	}

	/** What the editor reads (no form-settings permission needed). */
	public record Options(List<String> kinds, List<String> directions, boolean formActive, List<Airport> airports,
			List<Ref> areas, List<Ref> golfCourses, List<VehicleClass> vehicleClasses, Defaults defaults,
			List<ProductService.CategoryOption> categories) {
	}

	/** The answer of a zone check. served false = the point is in no zone; zone null when served = no zones. */
	public record ZoneCheck(boolean served, TransferZones.Match zone) {
	}

	/** The zone check body. */
	public record ZonePoint(Double lat, Double lng) {
	}

	public record Airport(UUID id, String code, String name, BigDecimal fee) {
	}

	/** @param minCapacity owner, 2026-12-31: min passengers, null = no rule (information in the editor) */
	public record VehicleClass(UUID id, String name, boolean active, Integer maxPeople, Integer maxBags,
			String imageUrl, Integer minCapacity) {
	}

	public record Defaults(Hours serviceHours, int minNoticeHours, Integer freeCancellationHours,
			boolean flightRequired, boolean roundTrip, int roundTripDiscountPercent, BigDecimal roundingStep,
			TransferSettings.Night night, List<TransferSettings.Extra> extras) {
	}

	// ---------------------------------------------------------------- reading

	@Transactional(readOnly = true)
	public Options options() {
		TransferSettings s = this.settings.current();
		List<Airport> airports = s.places().airports().stream()
			.filter(TransferSettings.Airport::active)
			.map((a) -> new Airport(a.id(), a.code(), a.name(), a.fee()))
			.toList();
		List<Ref> areas = s.places().serviceArea().stream().filter(TransferSettings.Area::active)
			.map((a) -> new Ref(a.id(), a.name())).toList();
		List<Ref> golf = s.places().golfCourses().stream().filter(TransferSettings.GolfCourse::active)
			.map((g) -> new Ref(g.id(), g.name())).toList();
		return new Options(KINDS, DIRECTIONS, s.general().active(), airports, areas, golf, vehicleClasses(),
				new Defaults(new Hours(s.window().serviceHours().from(), s.window().serviceHours().to()),
						s.window().minNoticeHours(), s.rules().freeCancellationHours(),
						s.rules().flightRequiredForAirportPickup(), s.general().roundTrip(),
						s.general().roundTripDiscountPercent(), s.general().roundingStep(), s.night(),
						s.extras().stream().filter(TransferSettings.Extra::active).toList()),
				this.products.options().categories());
	}

	private List<VehicleClass> vehicleClasses() {
		return this.jdbc.query("""
				SELECT c.id, c.name, c.active, c.capacity, c.max_bags, c.min_passengers,
				       (SELECT i.id FROM vehicle_class_images i WHERE i.vehicle_class_id = c.id
				        ORDER BY i.position LIMIT 1) AS image_id
				FROM vehicle_classes c ORDER BY c.display_order, lower(c.name)""", (rs, n) -> {
			UUID id = rs.getObject("id", UUID.class);
			UUID image = rs.getObject("image_id", UUID.class);
			return new VehicleClass(id, rs.getString("name"), rs.getBoolean("active"),
					rs.getObject("capacity", Integer.class), rs.getObject("max_bags", Integer.class),
					(image != null) ? "/api/config/vehicle-classes/" + id + "/images/" + image : null,
					rs.getObject("min_passengers", Integer.class));
		});
	}

	/** @throws ApiException 404 product_not_found, 409 wrong_product_type */
	@Transactional(readOnly = true)
	public View get(UUID id) {
		ProductService.requireType(this.jdbc, id, ProductService.TRANSFER);
		return view(id);
	}

	private record Row(UUID id, String name, UUID categoryId, String slug, boolean active, Data data,
			Instant createdAt, Instant updatedAt, UserResponse.Inviter updatedBy) {
	}

	private Row row(UUID id) {
		return this.jdbc.queryForObject("""
				SELECT p.id, p.name, p.category_id, p.slug, p.active, p.transfer::text AS transfer, p.created_at,
				       p.updated_at, u.id AS by_id, u.display_name AS by_name
				FROM products p LEFT JOIN users u ON u.id = p.updated_by WHERE p.id = ?""", (rs, n) -> {
			UUID by = rs.getObject("by_id", UUID.class);
			return new Row(rs.getObject("id", UUID.class), rs.getString("name"), rs.getObject("category_id", UUID.class),
					rs.getString("slug"), rs.getBoolean("active"),
					this.json.readValue(rs.getString("transfer"), Data.class), rs.getTimestamp("created_at").toInstant(),
					rs.getTimestamp("updated_at").toInstant(),
					(by != null) ? new UserResponse.Inviter(by, rs.getString("by_name")) : null);
		}, id);
	}

	private View view(UUID id) {
		Row r = row(id);
		TransferSettings s = this.settings.current();
		List<Image> images = this.jdbc.query(
				"SELECT id, position FROM product_images WHERE product_id = ? ORDER BY position",
				(rs, n) -> new Image(rs.getObject("id", UUID.class),
						ProductService.imageUrl(id, rs.getObject("id", UUID.class)), rs.getInt("position")),
				id);
		return new View(r.id(), ProductService.TRANSFER, r.active() ? PUBLISHED : DRAFT, r.name(), r.data().kind(),
				r.categoryId(), r.data().shortDescription(), r.slug(), this.labels.ofProduct(id),
				this.destinations.ofProduct(id), r.data().route(), r.data().prices(), r.data().roundTripOn(),
				r.data().nightExtraOn(), r.data().rules(), r.data().zones(),
				r.data().fixedPrice(), r.data().infoBox(), r.data().showsPhoto(), images, missing(r.data(), s, activeClasses()),
				s.general().active() ? List.of() : List.of("transfer_form_off"), r.createdAt(), r.updatedAt(),
				r.updatedBy());
	}

	/** Car class id → active. */
	private Map<UUID, Boolean> activeClasses() {
		Map<UUID, Boolean> out = new HashMap<>();
		this.jdbc.query("SELECT id, active FROM vehicle_classes",
				(rs) -> { out.put(rs.getObject("id", UUID.class), rs.getBoolean("active")); });
		return out;
	}

	/** Route ids no longer in settings or turned off there; price rows whose class is gone or off. */
	public static List<String> missing(Data d, TransferSettings s, Map<UUID, Boolean> classes) {
		Set<UUID> airports = new HashSet<>();
		s.places().airports().stream().filter(TransferSettings.Airport::active).forEach((a) -> airports.add(a.id()));
		Set<UUID> areas = new HashSet<>();
		s.places().serviceArea().stream().filter(TransferSettings.Area::active).forEach((a) -> areas.add(a.id()));
		Set<UUID> golf = new HashSet<>();
		s.places().golfCourses().stream().filter(TransferSettings.GolfCourse::active).forEach((g) -> golf.add(g.id()));
		List<String> out = new ArrayList<>();
		Route r = d.route();
		if (r != null) {
			if (r.airportId() != null && !airports.contains(r.airportId())) {
				out.add("route.airportId");
			}
			if (r.areaIds() != null) {
				for (int i = 0; i < r.areaIds().size(); i++) {
					if (!areas.contains(r.areaIds().get(i))) {
						out.add("route.areaIds[" + i + "]");
					}
				}
			}
			if (r.fromAreaId() != null && !areas.contains(r.fromAreaId())) {
				out.add("route.fromAreaId");
			}
			if (r.toAreaId() != null && !areas.contains(r.toAreaId())) {
				out.add("route.toAreaId");
			}
			if (r.areaId() != null && !areas.contains(r.areaId())) {
				out.add("route.areaId");
			}
			if (r.golfCourseId() != null && !golf.contains(r.golfCourseId())) {
				out.add("route.golfCourseId");
			}
		}
		for (int i = 0; i < d.prices().size(); i++) {
			if (!Boolean.TRUE.equals(classes.get(d.prices().get(i).vehicleClassId()))) {
				out.add("prices[" + i + "].vehicleClassId");
			}
		}
		return out;
	}

	// ---------------------------------------------------------------- zones

	/** The back-office "Test a point". @throws ApiException 404, 409 wrong_product_type, 400 invalid_request */
	@Transactional(readOnly = true)
	public ZoneCheck zone(UUID id, ZonePoint point) {
		ProductService.requireType(this.jdbc, id, ProductService.TRANSFER);
		return check(row(id).data().zones(), point);
	}

	/** The public form: published transfer products only. @throws ApiException 404, 400 invalid_request */
	@Transactional(readOnly = true)
	public ZoneCheck publicZone(String slug, ZonePoint point) {
		List<UUID> ids = (slug == null) ? List.of() : this.jdbc.queryForList(
				"SELECT id FROM products WHERE slug = ? AND type = 'TRANSFER' AND active", UUID.class, slug);
		if (ids.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "product_not_found", "Product not found");
		}
		return check(row(ids.get(0)).data().zones(), point);
	}

	private static ZoneCheck check(TransferZones.Zones zones, ZonePoint point) {
		List<String> reasons = new ArrayList<>();
		if (point == null) {
			reasons.add("body: required");
		}
		else {
			TransferZones.point(point.lat(), point.lng(), "", reasons);
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_request", "The point is not valid",
					reasons.stream().map((r) -> r.startsWith(".") ? r.substring(1) : r).toList());
		}
		if (zones == null) {
			return new ZoneCheck(true, null);
		}
		TransferZones.Match match = TransferZones.find(zones, point.lat(), point.lng());
		return new ZoneCheck(match != null, match);
	}

	// ---------------------------------------------------------------- writing

	/** @throws ApiException 400 invalid_product, 400 cannot_publish */
	@Transactional
	public View create(UUID actorId, Request body) {
		if (body == null) {
			throw ProductRules.invalid(List.of("body: required"));
		}
		TransferSettings s = this.settings.current();
		List<String> reasons = new ArrayList<>();
		String status = status(body.status(), DRAFT, reasons);
		reasons.addAll(this.labels.problems(body.labelIds(), Set.of()));
		reasons.addAll(this.destinations.problems(body.destinationIds(), Set.of()));
		Checked c = check(body, null, s, null, reasons);
		if (c.slug() != null && this.products.slugTaken(c.slug(), null)) {
			reasons.add("slug: already taken");
		}
		if (!reasons.isEmpty()) {
			throw ProductRules.invalid(reasons);
		}
		String slug = (c.slug() != null) ? c.slug()
				: Slugs.fromName(c.name(), (candidate) -> this.products.slugTaken(candidate, null));
		UUID id = UUID.randomUUID();
		if (PUBLISHED.equals(status)) {
			publishProblems(id, c.data(), s);
		}
		Instant now = this.clock.instant();
		this.jdbc.update("""
				INSERT INTO products (id, name, category_id, overview, description, need_to_know, people_types, options,
				                      free_cancellation_hours, pickup, min_people, max_people, seats_per_day,
				                      price_from, payment, active, created_at, updated_at, updated_by, slug, type,
				                      transfer)
				VALUES (?, ?, ?, NULL, NULL, ?::jsonb, '[]', '[]', NULL, ?::jsonb, 1, 60, 1, ?, ?::jsonb, ?, ?, ?, ?, ?,
				        'TRANSFER', ?::jsonb)""", id, c.name(), c.categoryId(), NEED_TO_KNOW, PICKUP,
				priceFrom(c.data()), PAYMENT, PUBLISHED.equals(status), Timestamp.from(now), Timestamp.from(now),
				actorId, slug, this.json.writeValueAsString(c.data()));
		this.auditLog.record(AuditAction.PRODUCT_CREATED, actorId, ProductService.TARGET, id, null,
				audit(c.name(), c.categoryId(), slug, PUBLISHED.equals(status), c.data()));
		if (body.labelIds() != null) {
			this.labels.setForProduct(actorId, id, body.labelIds());
		}
		if (body.destinationIds() != null) {
			this.destinations.setForProduct(actorId, id, body.destinationIds());
		}
		return view(id);
	}

	/** The full product. @throws ApiException 404, 409 wrong_product_type, 400 invalid_product / cannot_publish */
	@Transactional
	public View update(UUID actorId, UUID id, Request body) {
		ProductService.requireType(this.jdbc, id, ProductService.TRANSFER);
		if (body == null) {
			throw ProductRules.invalid(List.of("body: required"));
		}
		this.jdbc.queryForList("SELECT id FROM products WHERE id = ? FOR UPDATE", UUID.class, id);
		Row before = row(id);
		TransferSettings s = this.settings.current();
		List<String> reasons = new ArrayList<>();
		String status = status(body.status(), before.active() ? PUBLISHED : DRAFT, reasons);
		Set<UUID> currentLabels = new HashSet<>(this.labels.ofProduct(id).stream().map(LabelService.LabelRef::id).toList());
		reasons.addAll(this.labels.problems(body.labelIds(), currentLabels));
		Set<UUID> currentPlaces = new HashSet<>(
				this.destinations.ofProduct(id).stream().map(DestinationService.DestinationRef::id).toList());
		reasons.addAll(this.destinations.problems(body.destinationIds(), currentPlaces));
		Checked c = check(body, before.categoryId(), s, before.data(), reasons);
		if (c.slug() != null && this.products.slugTaken(c.slug(), id)) {
			reasons.add("slug: already taken");
		}
		if (!reasons.isEmpty()) {
			throw ProductRules.invalid(reasons);
		}
		if (PUBLISHED.equals(status)) {
			publishProblems(id, c.data(), s);
		}
		String slug = (c.slug() != null) ? c.slug() : before.slug();
		boolean active = PUBLISHED.equals(status);
		Map<String, Object> old = audit(before.name(), before.categoryId(), before.slug(), before.active(), before.data());
		Map<String, Object> next = audit(c.name(), c.categoryId(), slug, active, c.data());
		if (!old.equals(next)) {
			this.jdbc.update("""
					UPDATE products SET name = ?, category_id = ?, slug = ?, active = ?, price_from = ?, transfer = ?::jsonb,
					       updated_at = ?, updated_by = ? WHERE id = ?""", c.name(), c.categoryId(), slug, active,
					priceFrom(c.data()), this.json.writeValueAsString(c.data()), Timestamp.from(this.clock.instant()),
					actorId, id);
			this.auditLog.record(AuditAction.PRODUCT_UPDATED, actorId, ProductService.TARGET, id, old, next);
		}
		if (body.labelIds() != null) {
			this.labels.setForProduct(actorId, id, body.labelIds());
		}
		if (body.destinationIds() != null) {
			this.destinations.setForProduct(actorId, id, body.destinationIds());
		}
		return view(id);
	}

	/**
	 * Publish (on) or back to draft (off), from POST /api/products/{id}/activate | deactivate.
	 * @throws ApiException 400 cannot_publish
	 */
	@Transactional
	public View setPublished(UUID actorId, UUID id, boolean published) {
		this.jdbc.queryForList("SELECT id FROM products WHERE id = ? FOR UPDATE", UUID.class, id);
		Row r = row(id);
		if (r.active() != published) {
			if (published) {
				publishProblems(id, r.data(), this.settings.current());
			}
			this.jdbc.update("UPDATE products SET active = ?, updated_at = ?, updated_by = ? WHERE id = ?", published,
					Timestamp.from(this.clock.instant()), actorId, id);
			this.auditLog.record(published ? AuditAction.PRODUCT_ACTIVATED : AuditAction.PRODUCT_DEACTIVATED, actorId,
					ProductService.TARGET, id, Map.of("active", !published), Map.of("active", published));
		}
		return view(id);
	}

	private Map<String, Object> audit(String name, UUID categoryId, String slug, boolean published, Data data) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("type", ProductService.TRANSFER);
		m.put("name", name);
		m.put("categoryId", categoryId);
		m.put("slug", slug);
		m.put("status", published ? PUBLISHED : DRAFT);
		m.put("transfer", data);
		return m;
	}

	/** The cheapest active one-way price (the list's "from"). */
	private static BigDecimal priceFrom(Data d) {
		if ("GOLF".equals(d.kind())) {
			return d.fixedPrice();
		}
		return d.prices().stream()
			.filter((p) -> Boolean.TRUE.equals(p.active()) && p.oneWay() != null)
			.map(Price::oneWay)
			.min(BigDecimal::compareTo)
			.orElse(null);
	}

	private static String status(String value, String fallback, List<String> reasons) {
		if (value == null) {
			return fallback;
		}
		if (!DRAFT.equals(value) && !PUBLISHED.equals(value)) {
			reasons.add("status: DRAFT or PUBLISHED");
			return fallback;
		}
		return value;
	}

	private record Checked(String name, UUID categoryId, String slug, Data data) {
	}

	/** Every save (draft too): what is filled must be valid. */
	private Checked check(Request body, UUID keepCategory, TransferSettings s, Data before, List<String> reasons) {
		String name = (body.name() != null) ? body.name().strip() : "";
		if (name.isEmpty() || name.length() > NAME_MAX) {
			reasons.add("name: 1 to " + NAME_MAX + " characters");
		}
		String kind = body.kind();
		if (kind == null || !KINDS.contains(kind)) {
			reasons.add("kind: AIRPORT, CITY_TO_CITY, IN_CITY or GOLF");
			kind = null;
		}
		if (body.categoryId() == null) {
			reasons.add("categoryId: required");
		}
		else {
			String problem = this.products.categoryProblem(body.categoryId(), keepCategory);
			if (problem != null) {
				reasons.add("categoryId: " + problem);
			}
		}
		String description = (body.shortDescription() != null && !body.shortDescription().isBlank())
				? body.shortDescription().strip() : null;
		if (description != null && description.length() > SHORT_DESCRIPTION_MAX) {
			reasons.add("shortDescription: " + SHORT_DESCRIPTION_MAX + " characters at most");
		}
		String slug = ProductRules.slug(body.slug(), reasons);
		// The info box (was Transfer settings texts.infoBox, same limit): trimmed, blank = null.
		String infoBox = (body.infoBox() != null && !body.infoBox().isBlank()) ? body.infoBox().strip() : null;
		if (infoBox != null && infoBox.length() > INFO_BOX_MAX) {
			reasons.add("infoBox: " + INFO_BOX_MAX + " characters at most");
		}
		Route route = route(kind, body.route(), s, reasons);
		boolean golf = "GOLF".equals(kind);
		List<Price> prices = golf ? new ArrayList<>() : prices(body.prices(), reasons);
		BigDecimal fixedPrice = null;
		if (golf && body.fixedPrice() != null) {
			BigDecimal p = body.fixedPrice();
			if (p.signum() <= 0 || p.compareTo(PRICE_MAX) > 0 || p.stripTrailingZeros().scale() > 2) {
				reasons.add("fixedPrice: more than 0, at most 100000, 2 decimals");
			}
			else {
				fixedPrice = p.setScale(2, java.math.RoundingMode.UNNECESSARY);
			}
		}
		Rules rules = rules(body.rules(), s, (before != null) ? before.rules() : null, reasons);
		boolean roundTripOn = (body.roundTripOn() != null) ? body.roundTripOn() : s.general().roundTrip();
		boolean nightExtraOn = !Boolean.FALSE.equals(body.nightExtraOn());
		TransferZones.Zones zones = TransferZones.check(kind, body.zones(), reasons);
		return new Checked(name, body.categoryId(), slug,
				new Data(kind, description, route, prices, roundTripOn, nightExtraOn, rules, zones, fixedPrice, infoBox,
						(body.showPhotoOnForm() != null) ? body.showPhotoOnForm()
								: (before == null || before.showsPhoto())));
	}

	private static Route route(String kind, Route value, TransferSettings s, List<String> reasons) {
		Route r = (value != null) ? value : new Route(null, null, null, null, null, null, null);
		Set<UUID> airports = new HashSet<>();
		s.places().airports().forEach((a) -> airports.add(a.id()));
		Set<UUID> areas = new HashSet<>();
		s.places().serviceArea().forEach((a) -> areas.add(a.id()));
		if ("GOLF".equals(kind)) {
			if (r.fromAreaId() != null && !areas.contains(r.fromAreaId())) {
				reasons.add("route.fromAreaId: not in the Transfer settings service area");
			}
			Set<UUID> golf = new HashSet<>();
			s.places().golfCourses().forEach((g) -> golf.add(g.id()));
			if (r.golfCourseId() != null && !golf.contains(r.golfCourseId())) {
				reasons.add("route.golfCourseId: not in Transfer settings");
			}
			return new Route(null, null, null, r.fromAreaId(), null, !Boolean.FALSE.equals(r.bothWays()), null,
					r.golfCourseId());
		}
		if ("AIRPORT".equals(kind)) {
			if (r.airportId() != null && !airports.contains(r.airportId())) {
				reasons.add("route.airportId: not in Transfer settings");
			}
			String direction = (r.direction() != null) ? r.direction() : "BOTH";
			if (!DIRECTIONS.contains(direction)) {
				reasons.add("route.direction: BOTH, FROM_AIRPORT or TO_AIRPORT");
			}
			List<UUID> ids = new ArrayList<>();
			if (r.areaIds() != null) {
				for (UUID id : r.areaIds()) {
					if (id == null || !areas.contains(id)) {
						reasons.add("route.areaIds: each one a city of the Transfer settings service area");
						break;
					}
					if (ids.contains(id)) {
						reasons.add("route.areaIds: a city is there twice");
						break;
					}
					ids.add(id);
				}
			}
			return new Route(r.airportId(), direction, ids, null, null, null, null);
		}
		if ("CITY_TO_CITY".equals(kind)) {
			for (UUID id : new UUID[] { r.fromAreaId(), r.toAreaId() }) {
				if (id != null && !areas.contains(id)) {
					reasons.add("route: fromAreaId and toAreaId must be cities of the Transfer settings service area");
					break;
				}
			}
			if (r.fromAreaId() != null && r.fromAreaId().equals(r.toAreaId())) {
				reasons.add("route.toAreaId: another city than fromAreaId");
			}
			return new Route(null, null, null, r.fromAreaId(), r.toAreaId(), !Boolean.FALSE.equals(r.bothWays()), null);
		}
		if ("IN_CITY".equals(kind)) {
			if (r.areaId() != null && !areas.contains(r.areaId())) {
				reasons.add("route.areaId: not in the Transfer settings service area");
			}
			return new Route(null, null, null, null, null, null, r.areaId());
		}
		return null;
	}

	private List<Price> prices(List<Price> values, List<String> reasons) {
		List<Price> out = new ArrayList<>();
		if (values == null) {
			return out;
		}
		Set<UUID> known = new HashSet<>(this.jdbc.queryForList("SELECT id FROM vehicle_classes", UUID.class));
		Set<UUID> seen = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			Price p = values.get(i);
			String at = "prices[" + i + "]";
			if (p == null || p.vehicleClassId() == null) {
				reasons.add(at + ".vehicleClassId: required");
				continue;
			}
			if (!known.contains(p.vehicleClassId())) {
				reasons.add(at + ".vehicleClassId: unknown car class");
			}
			if (!seen.add(p.vehicleClassId())) {
				reasons.add(at + ".vehicleClassId: already used");
			}
			if (p.oneWay() == null || p.oneWay().signum() <= 0 || p.oneWay().compareTo(PRICE_MAX) > 0
					|| p.oneWay().stripTrailingZeros().scale() > 2) {
				reasons.add(at + ".oneWay: more than 0, at most 100000, 2 decimals");
			}
			if (p.roundTrip() != null && (p.roundTrip().signum() < 0 || p.roundTrip().compareTo(PRICE_MAX) > 0
					|| p.roundTrip().stripTrailingZeros().scale() > 2)) {
				reasons.add(at + ".roundTrip: null, or 0 to 100000 with 2 decimals");
			}
			out.add(new Price(p.vehicleClassId(), !Boolean.FALSE.equals(p.active()), p.oneWay(), p.roundTrip()));
		}
		return out;
	}

	/** flightRequired left out: the stored one, else the settings value (always stored). */
	private static Rules rules(Rules value, TransferSettings s, Rules before, List<String> reasons) {
		Rules r = (value != null) ? value : new Rules(null, null, null, null);
		Hours hours = r.serviceHours();
		if (hours != null) {
			String from = (hours.from() != null) ? hours.from().strip() : "";
			String to = (hours.to() != null) ? hours.to().strip() : "";
			if (!HH_MM.matcher(from).matches() || !HH_MM.matcher(to).matches() || from.compareTo(to) >= 0) {
				reasons.add("rules.serviceHours: from and to \"HH:mm\", from before to");
			}
			hours = new Hours(from, to);
		}
		if (r.minNoticeHours() != null && (r.minNoticeHours() < 0 || r.minNoticeHours() > 720)) {
			reasons.add("rules.minNoticeHours: 0 to 720");
		}
		FreeCancellation cancel = r.freeCancellation();
		if (cancel != null && cancel.hours() != null && (cancel.hours() < 1 || cancel.hours() > 168)) {
			reasons.add("rules.freeCancellation.hours: null (none) or 1 to 168");
		}
		Boolean flight = (r.flightRequired() != null) ? r.flightRequired()
				: (before != null && before.flightRequired() != null) ? before.flightRequired()
						: s.rules().flightRequiredForAirportPickup();
		return new Rules(hours, r.minNoticeHours(), cancel, flight);
	}

	/** @throws ApiException 400 cannot_publish with one reason per missing part */
	private void publishProblems(UUID id, Data d, TransferSettings s) {
		List<String> reasons = new ArrayList<>();
		Integer images = this.jdbc.queryForObject("SELECT count(*) FROM product_images WHERE product_id = ?",
				Integer.class, id);
		if (images == null || images == 0) {
			reasons.add("images: add a cover photo");
		}
		Route r = d.route();
		if ("AIRPORT".equals(d.kind()) && (r == null || r.airportId() == null || r.areaIds() == null
				|| r.areaIds().isEmpty())) {
			reasons.add("route: choose the airport and at least one city");
		}
		else if ("CITY_TO_CITY".equals(d.kind()) && (r == null || r.fromAreaId() == null || r.toAreaId() == null)) {
			reasons.add("route: choose the from and to cities");
		}
		else if ("IN_CITY".equals(d.kind()) && (r == null || r.areaId() == null)) {
			reasons.add("route: choose the city");
		}
		else if ("GOLF".equals(d.kind()) && (r == null || r.fromAreaId() == null || r.golfCourseId() == null)) {
			reasons.add("route: choose the city and the golf course");
		}
		Map<UUID, Boolean> classes = activeClasses();
		List<String> missing = missing(d, s, classes);
		missing.stream().filter((m) -> m.startsWith("route")).findFirst()
			.ifPresent((m) -> reasons.add(m + ": this place was removed or turned off in Transfer settings"));
		boolean priced = false;
		for (int i = 0; i < d.prices().size(); i++) {
			Price p = d.prices().get(i);
			if (Boolean.TRUE.equals(p.active())) {
				if (!Boolean.TRUE.equals(classes.get(p.vehicleClassId()))) {
					reasons.add("prices[" + i + "].vehicleClassId: this car class was removed or is off");
				}
				else if (p.oneWay() != null) {
					priced = true;
				}
			}
		}
		if ("GOLF".equals(d.kind())) {
			if (d.fixedPrice() == null) {
				reasons.add("fixedPrice: set the golf price");
			}
		}
		else if (!priced) {
			reasons.add("prices: turn on at least one car class with a price");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("cannot_publish", "The transfer can't be published yet", reasons);
		}
	}

}
