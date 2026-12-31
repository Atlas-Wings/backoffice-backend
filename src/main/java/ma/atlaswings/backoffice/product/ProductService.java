package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.PageResponse;
import ma.atlaswings.backoffice.configuration.Category;
import ma.atlaswings.backoffice.configuration.CategoryRepository;
import ma.atlaswings.backoffice.configuration.FormSettingsService;
import ma.atlaswings.backoffice.product.ProductCatalog.PeopleTypeDef;
import ma.atlaswings.backoffice.product.ProductCatalog.TrustSignalDef;
import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.NeedToKnow;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleType;
import ma.atlaswings.backoffice.product.ProductRequest.Pickup;
import ma.atlaswings.backoffice.product.ProductResponse.CategoryRef;
import ma.atlaswings.backoffice.product.ProductResponse.ImageResponse;
import ma.atlaswings.backoffice.product.ProductResponse.OptionResponse;
import ma.atlaswings.backoffice.product.ProductResponse.PeopleTypeResponse;
import ma.atlaswings.backoffice.product.ProductResponse.PriceResponse;
import ma.atlaswings.backoffice.storage.ImageStorage;
import ma.atlaswings.backoffice.user.UserResponse;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Products (Module 3, PRD-01..20): created and edited by the OWNER and MANAGERs (the security
 * config keeps FLEET out of /api/products). Every change is in the action log, category
 * PRODUCTS (PRD-02). Deleted only while it has no requests (PRD-09), otherwise turned off.
 */
@Service
public class ProductService {

	static final String TARGET = "PRODUCT";

	public static final String CURRENCY = "EUR";

	private static final int PAGE_SIZE_MAX = 100;

	private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
	};

	private static final TypeReference<List<PeopleType>> PEOPLE_TYPES = new TypeReference<>() {
	};

	private static final TypeReference<List<Extra>> EXTRAS = new TypeReference<>() {
	};

	private static final TypeReference<List<Option>> OPTIONS = new TypeReference<>() {
	};

	private static final Map<String, String> SORTS = Map.of("name", "lower(p.name) ASC, p.id",
			"-name", "lower(p.name) DESC, p.id", "updatedAt", "p.updated_at ASC, p.id", "-updatedAt",
			"p.updated_at DESC, p.id", "priceFrom", "p.price_from ASC NULLS LAST, lower(p.name), p.id", "-priceFrom",
			"p.price_from DESC NULLS LAST, lower(p.name), p.id");

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final CategoryRepository categories;

	private final FormSettingsService formSettings;

	private final ProductUsage usage;

	private final ImageStorage storage;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ZoneId zone;

	private final LabelService labels;

	private final DestinationService destinations;

	private final ma.atlaswings.backoffice.routing.RoutingService routing;

	public ProductService(JdbcTemplate jdbc, JsonMapper json, CategoryRepository categories,
			FormSettingsService formSettings, ProductUsage usage, ImageStorage storage, AuditLog auditLog, Clock clock,
			@Value("${app.time-zone}") String timeZone, LabelService labels, DestinationService destinations,
			ma.atlaswings.backoffice.routing.RoutingService routing) {
		this.labels = labels;
		this.destinations = destinations;
		this.routing = routing;
		this.jdbc = jdbc;
		this.json = json;
		this.categories = categories;
		this.formSettings = formSettings;
		this.usage = usage;
		this.storage = storage;
		this.auditLog = auditLog;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	/** What the edit page needs: the category tree, the server lists, the infants rule. */
	@Transactional(readOnly = true)
	public Options options() {
		return new Options(tree().options(null), ProductCatalog.PEOPLE_TYPES, ProductCatalog.TRUST_SIGNALS,
				ProductCatalog.FREE_CANCELLATION_HOURS, this.formSettings.current().tickets().infantsCountTowardMax(),
				CURRENCY, ProductCatalog.PERK_TYPES, ProductCatalog.PERK_PRICINGS, timeSlots(),
				this.formSettings.current().dates().minNoticeHours());
	}

	/**
	 * @param search part of the name, case ignored
	 * @param categoryId this category and every category below it
	 * @param sort name, -name, updatedAt, -updatedAt, priceFrom, -priceFrom (default name)
	 * @param year the year of requestsPerMonth (null = this year in Casablanca)
	 */
	@Transactional(readOnly = true)
	public PageResponse<ProductResponse.Row> list(String search, UUID categoryId, Boolean active, int page, int size,
			String sort, Integer year) {
		return list(search, categoryId, active, List.of(), page, size, sort, year);
	}

	/** @param labelIds products with any of these labels (empty = no filter) */
	@Transactional(readOnly = true)
	public PageResponse<ProductResponse.Row> list(String search, UUID categoryId, Boolean active, List<UUID> labelIds,
			int page, int size, String sort, Integer year) {
		return list(search, categoryId, active, labelIds, List.of(), page, size, sort, year);
	}

	/** Every type (batch 25: day trips and transfers). */
	@Transactional(readOnly = true)
	public PageResponse<ProductResponse.Row> list(String search, UUID categoryId, Boolean active, List<UUID> labelIds,
			List<UUID> destinationIds, int page, int size, String sort, Integer year) {
		return list(search, categoryId, active, labelIds, destinationIds, null, page, size, sort, year);
	}

	/**
	 * @param destinationIds products with any of these destinations (empty = no filter; batch 7)
	 * @param type DAY_TRIP or TRANSFER (null = both)
	 */
	@Transactional(readOnly = true)
	public PageResponse<ProductResponse.Row> list(String search, UUID categoryId, Boolean active, List<UUID> labelIds,
			List<UUID> destinationIds, String type, int page, int size, String sort, Integer year) {
		if (page < 0 || size < 1 || size > PAGE_SIZE_MAX) {
			throw ApiException.badRequest("validation_error", "The request is not valid",
					List.of("page: 0 or more; size: 1 to " + PAGE_SIZE_MAX));
		}
		String order = SORTS.get((sort == null || sort.isBlank()) ? "name" : sort);
		if (order == null) {
			throw ApiException.badRequest("validation_error", "The request is not valid",
					List.of("sort: one of name, -name, updatedAt, -updatedAt, priceFrom, -priceFrom"));
		}
		if (year != null && (year < 2000 || year > 2100)) {
			throw ApiException.badRequest("validation_error", "The request is not valid", List.of("year: 2000 to 2100"));
		}
		if (type != null && !TYPES.contains(type)) {
			throw ApiException.badRequest("validation_error", "The request is not valid",
					List.of("type: DAY_TRIP or TRANSFER"));
		}
		int chartYear = (year != null) ? year : LocalDate.ofInstant(this.clock.instant(), this.zone).getYear();
		Tree tree = tree();
		// System products (the transfer form's "Transfer") are not in the list (V51).
		StringBuilder where = new StringBuilder(" WHERE p.system_key IS NULL");
		List<Object> args = new ArrayList<>();
		if (search != null && !search.isBlank()) {
			where.append(" AND lower(p.name) LIKE ? ESCAPE '\\'");
			args.add("%" + search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
				.replace("_", "\\_") + "%");
		}
		if (categoryId != null) {
			List<UUID> ids = tree.withDescendants(categoryId);
			where.append(" AND p.category_id IN (")
				.append(String.join(",", Collections.nCopies(ids.size(), "?")))
				.append(")");
			args.addAll(ids);
		}
		if (type != null) {
			where.append(" AND p.type = ?");
			args.add(type);
		}
		if (active != null) {
			where.append(" AND p.active = ?");
			args.add(active);
		}
		if (labelIds != null && !labelIds.isEmpty()) {
			where.append(" AND EXISTS (SELECT 1 FROM product_labels pl WHERE pl.product_id = p.id AND pl.label_id = ANY (?))");
			args.add(labelIds.toArray(new UUID[0]));
		}
		if (destinationIds != null && !destinationIds.isEmpty()) {
			where.append(" AND EXISTS (SELECT 1 FROM product_destinations pd WHERE pd.product_id = p.id"
					+ " AND pd.destination_id = ANY (?))");
			args.add(destinationIds.toArray(new UUID[0]));
		}
		Long total = this.jdbc.queryForObject("SELECT count(*) FROM products p" + where, Long.class, args.toArray());
		List<Object> pageArgs = new ArrayList<>(args);
		pageArgs.add(size);
		pageArgs.add((long) page * size);
		List<ProductResponse.Row> rows = this.jdbc.query("""
				SELECT p.id, p.name, p.overview, p.category_id, p.active, p.updated_at, p.price_from, p.slug, p.type,
				       p.price_from_old_price, (p.pickup ->> 'available')::boolean AS pickup_available,
				       (SELECT CASE WHEN bool_or(s.seats IS NULL) THEN NULL ELSE coalesce(sum(s.seats), 0)::int END
				        FROM (SELECT CASE WHEN o -> 'capacity' IS NOT NULL THEN (o -> 'capacity' ->> 'seatsPerDay')::int
				                          ELSE p.seats_per_day END AS seats
				              FROM jsonb_array_elements(p.options) o) s) AS seats_per_day,
				       jsonb_array_length(p.options) AS option_count,
				       (SELECT i.id FROM product_images i WHERE i.product_id = p.id
				        ORDER BY i.position LIMIT 1) AS main_image
				FROM products p""" + where + " ORDER BY " + order + " LIMIT ? OFFSET ?", (rs, n) -> {
			UUID id = rs.getObject("id", UUID.class);
			UUID mainImage = rs.getObject("main_image", UUID.class);
			UUID category = rs.getObject("category_id", UUID.class);
			return new ProductResponse.Row(id, rs.getString("name"), rs.getString("overview"), category,
					tree.path(category).stream().map(CategoryRef::name).toList(),
					(mainImage != null) ? imageUrl(id, mainImage) : null, rs.getInt("option_count"),
					rs.getBigDecimal("price_from"), rs.getBigDecimal("price_from_old_price"), CURRENCY,
					rs.getObject("seats_per_day", Integer.class), rs.getBoolean("pickup_available"), this.usage.requestCount(id), months(this.usage.requestsPerMonth(id, chartYear)),
					rs.getBoolean("active"), rs.getTimestamp("updated_at").toInstant(), rs.getString("slug"), List.of(),
					List.of(), rs.getString("type"));
		}, pageArgs.toArray());
		Map<UUID, List<LabelService.LabelRef>> labels = this.labels
			.ofProducts(rows.stream().map(ProductResponse.Row::id).toList());
		Map<UUID, List<DestinationService.DestinationRef>> places = this.destinations
			.ofProducts(rows.stream().map(ProductResponse.Row::id).toList());
		rows = rows.stream()
			.map((r) -> new ProductResponse.Row(r.id(), r.name(), r.overview(), r.categoryId(), r.categoryPath(),
					r.mainImageUrl(), r.optionCount(), r.priceFrom(), r.priceFromOldPrice(), r.currency(),
					r.seatsPerDay(), r.pickupAvailable(), r.requestCount(), r.requestsPerMonth(), r.active(),
					r.updatedAt(), r.slug(), labels.getOrDefault(r.id(), List.of()),
					places.getOrDefault(r.id(), List.of()), r.type()))
			.toList();
		long totalItems = (total != null) ? total : 0;
		return new PageResponse<>(rows, page, size, totalItems, (int) ((totalItems + size - 1) / size));
	}

	@Transactional(readOnly = true)
	public ProductResponse get(UUID id) {
		requireType(this.jdbc, id, DAY_TRIP);
		return response(load(id), tree());
	}

	/** @throws ApiException 400 invalid_product */
	@Transactional
	public ProductResponse create(UUID actorId, ProductRequest body) {
		Tree tree = tree();
		List<String> labelProblems = new ArrayList<>(
				this.labels.problems((body != null) ? body.labelIds() : null, Set.of()));
		labelProblems.addAll(this.destinations.problems((body != null) ? body.destinationIds() : null, Set.of()));
		labelProblems.addAll(tagsRequired(body));
		ProductRequest checked = vehicleRows(ProductRules.check(body, tree::problem, true, labelProblems));
		timeSlots(checked, null);
		if (checked.slug() != null && slugTaken(checked.slug(), null)) {
			throw ProductRules.invalid(List.of("slug: already taken"));
		}
		String slug = (checked.slug() != null) ? checked.slug()
				: Slugs.fromName(checked.name(), (candidate) -> slugTaken(candidate, null));
		ProductRequest product = routes(checked.withFaqs((checked.faqs() != null) ? checked.faqs() : List.of())
			.withSlug(slug)
			.withAccessibility((checked.accessibility() != null) ? checked.accessibility()
					: ProductRules.NO_ACCESSIBILITY)
			.withAdditionalInfo(info(checked.additionalInfo(), null)), null);
		UUID id = UUID.randomUUID();
		Instant now = this.clock.instant();
		this.jdbc.update("""
				INSERT INTO products (id, name, category_id, overview, description, highlights,
				                      included, not_included, need_to_know, trust_signals, people_types, options,
				                      free_cancellation_hours, pickup, min_people, max_people, seats_per_day,
				                      price_from, price_from_old_price, payment, extras, active, created_at, updated_at,
				                      updated_by, slug, accessibility, additional_info)
				VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?,
				        ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)""", id, product.name(),
				product.categoryId(), product.overview(), product.description(), write(product.highlights()), write(product.included()), write(product.notIncluded()),
				write(product.needToKnow()), write(product.trustSignals()), write(product.peopleTypes()),
				write(product.options()), product.freeCancellationHours(), write(product.pickup()),
				product.capacity().minPeople(), product.capacity().maxPeople(), product.capacity().seatsPerDay(),
				priceFrom(product), priceFromOldPrice(product), write(product.payment()), write(product.extras()),
				product.active(), Timestamp.from(now), Timestamp.from(now), actorId, slug, write(product.accessibility()),
				infoJson(product.additionalInfo()));
		writeFaqs(id, product.faqs());
		this.auditLog.record(AuditAction.PRODUCT_CREATED, actorId, TARGET, id, null, product);
		if (body.labelIds() != null) {
			this.labels.setForProduct(actorId, id, body.labelIds());
		}
		if (body.destinationIds() != null) {
			this.destinations.setForProduct(actorId, id, body.destinationIds());
		}
		return get(id);
	}

	/**
	 * The full product. Its category may stay as it is even if that category was turned off
	 * since; a new category must be visible.
	 * @throws ApiException 404 product_not_found, 400 invalid_product
	 */
	@Transactional
	/**
	 * The edit as sent: an option (by id) that leaves out ribbonColor, ribbonFont or ribbonTextColor keeps its stored value (an old hub
	 * tab must not clear them; owner, 2026-12-30). An explicit null clears it.
	 */
	public ProductResponse update(UUID actorId, UUID id, tools.jackson.databind.JsonNode raw) {
		ProductRequest body;
		try {
			if (raw != null && raw.path("options").isArray()) {
				requireNotSystem(id);
				requireType(this.jdbc, id, DAY_TRIP);
				Map<String, ProductRequest.Option> stored = new HashMap<>();
				for (ProductRequest.Option option : load(id).product().options()) {
					if (option.id() != null) {
						stored.put(option.id().toString(), option);
					}
				}
				List<String> guideProblems = new ArrayList<>();
				int index = 0;
				for (tools.jackson.databind.JsonNode node : raw.get("options")) {
					ProductRequest.Option old = node.isObject() ? stored.get(node.path("id").asString("")) : null;
					if (old != null) {
						tools.jackson.databind.node.ObjectNode object = (tools.jackson.databind.node.ObjectNode) node;
						guides(object, old, "options[" + index + "]", guideProblems);
						if (!object.has("ribbonColor")) {
							object.put("ribbonColor", old.ribbonColor());
						}
						if (!object.has("ribbonFont")) {
							object.put("ribbonFont", old.ribbonFont());
						}
						if (!object.has("ribbonTextColor")) {
							object.put("ribbonTextColor", old.ribbonTextColor());
						}
						// Owner, 2026-12-30: the option's minimum notice, left out = kept (null = the general one).
						if (!object.has("minNoticeHours")) {
							object.put("minNoticeHours", old.minNoticeHours());
						}
					}
					index++;
				}
				if (!guideProblems.isEmpty()) {
					throw ProductRules.invalid(guideProblems);
				}
			}
			body = (raw == null || raw.isNull()) ? null : this.json.treeToValue(raw, ProductRequest.class);
		}
		catch (tools.jackson.core.JacksonException ex) {
			throw new ma.atlaswings.backoffice.common.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
					"bad_request", "The request is not valid");
		}
		return update(actorId, id, body);
	}

	/**
	 * The guides of a stored option on save (owner, 2026-12-30, design/multiple-guides). With "guides": every stored
	 * guide must be in it (no Delete: turn it off). Without (a hub of before, or a save of "guide" only): the stored
	 * guides are kept, and "guide" changes the default guide only ({provided:false} = that one off). An option that
	 * has no guide yet is left as sent ("guide" makes the first one).
	 */
	private void guides(tools.jackson.databind.node.ObjectNode node, ProductRequest.Option old, String at,
			List<String> problems) {
		List<ProductRequest.Guide> stored = OptionDefaults.guides(old);
		if (node.has("guides") && !node.get("guides").isNull()) {
			if (!node.get("guides").isArray()) {
				return;
			}
			Set<String> sent = new HashSet<>();
			for (tools.jackson.databind.JsonNode g : node.get("guides")) {
				sent.add(g.path("id").asString(""));
			}
			for (ProductRequest.Guide g : stored) {
				if (!sent.contains(g.id().toString())) {
					problems.add(at + ".guides: guide " + g.id() + " is missing (turn it off instead)");
				}
			}
			return;
		}
		if (stored.isEmpty()) {
			return;
		}
		List<ProductRequest.Guide> guides = new ArrayList<>(stored);
		tools.jackson.databind.JsonNode given = node.get("guide");
		if (given != null && given.isObject()) {
			int d = guides.indexOf(OptionDefaults.defaultGuide(guides));
			ProductRequest.Guide current = guides.get(d);
			if (!given.path("provided").asBoolean(false)) {
				guides.set(d, current.withActive(false));
			}
			else {
				ProductRequest.OptionGuide g = this.json.treeToValue(given, ProductRequest.OptionGuide.class);
				guides.set(d, new ProductRequest.Guide(current.id(), true, current.name(), g.type(),
						g.languages(), g.otherLanguage(), g.included(), g.price(), current.extra()));
			}
		}
		node.set("guides", this.json.valueToTree(guides));
	}

	public ProductResponse update(UUID actorId, UUID id, ProductRequest body) {
		requireNotSystem(id);
		requireType(this.jdbc, id, DAY_TRIP);
		Stored stored = load(id);
		Tree tree = tree();
		ProductRequest before = stored.product();
		Set<UUID> currentLabels = new HashSet<>(
				this.labels.ofProduct(id).stream().map(LabelService.LabelRef::id).toList());
		List<String> labelProblems = new ArrayList<>(
				this.labels.problems((body != null) ? body.labelIds() : null, currentLabels));
		Set<UUID> currentDestinations = new HashSet<>(
				this.destinations.ofProduct(id).stream().map(DestinationService.DestinationRef::id).toList());
		labelProblems.addAll(this.destinations.problems((body != null) ? body.destinationIds() : null,
				currentDestinations));
		labelProblems.addAll(tagsRequired(body));
		// The product-level capacity is passed through: left out = unchanged.
		ProductRequest given = (body != null && body.capacity() == null) ? body.withCapacity(before.capacity()) : body;
		ProductRequest checked = vehicleRows(ProductRules.check(given,
				(categoryId) -> (categoryId.equals(before.categoryId()) && tree.contains(categoryId)) ? null
						: tree.problem(categoryId),
				before.active(), labelProblems));
		timeSlots(checked, before);
		// Left out: the FAQ and the slug stay as they are.
		if (checked.slug() != null && slugTaken(checked.slug(), id)) {
			throw ProductRules.invalid(List.of("slug: already taken"));
		}
		ProductRequest product = routes(checked.withFaqs((checked.faqs() != null) ? checked.faqs() : before.faqs())
			.withSlug((checked.slug() != null) ? checked.slug() : before.slug())
			.withAccessibility((checked.accessibility() != null) ? checked.accessibility() : before.accessibility())
			.withAdditionalInfo(info(checked.additionalInfo(), before.additionalInfo())), before);
		if (!product.equals(before)) {
			if (!product.slug().equals(before.slug())) {
				this.jdbc.update("UPDATE products SET slug = ? WHERE id = ?", product.slug(), id);
			}
			if (!product.faqs().equals(before.faqs())) {
				writeFaqs(id, product.faqs());
			}
			this.jdbc.update("""
					UPDATE products SET name = ?, category_id = ?, overview = ?, description = ?, highlights = ?::jsonb, included = ?::jsonb, not_included = ?::jsonb, need_to_know = ?::jsonb,
					       trust_signals = ?::jsonb, people_types = ?::jsonb, options = ?::jsonb,
					       free_cancellation_hours = ?, pickup = ?::jsonb, min_people = ?, max_people = ?,
					       seats_per_day = ?, price_from = ?, price_from_old_price = ?, payment = ?::jsonb, extras = ?::jsonb, active = ?,
					       updated_at = ?, updated_by = ?, accessibility = ?::jsonb, additional_info = ?::jsonb
					WHERE id = ?""", product.name(), product.categoryId(), product.overview(), product.description(),
					write(product.highlights()), write(product.included()),
					write(product.notIncluded()), write(product.needToKnow()), write(product.trustSignals()),
					write(product.peopleTypes()), write(product.options()), product.freeCancellationHours(),
					write(product.pickup()), product.capacity().minPeople(), product.capacity().maxPeople(),
					product.capacity().seatsPerDay(), priceFrom(product), priceFromOldPrice(product),
					write(product.payment()),
					write(product.extras()), product.active(), Timestamp.from(this.clock.instant()), actorId,
					write(product.accessibility()), infoJson(product.additionalInfo()), id);
			this.auditLog.record(AuditAction.PRODUCT_UPDATED, actorId, TARGET, id, before, product);
		}
		if (body.labelIds() != null) {
			this.labels.setForProduct(actorId, id, body.labelIds());
		}
		if (body.destinationIds() != null) {
			this.destinations.setForProduct(actorId, id, body.destinationIds());
		}
		return get(id);
	}

	/**
	 * The Form settings time slots (owner, 2026-12-24): new or changed start times and open-hours windows must fit;
	 * times an option already had are kept.
	 * @throws ApiException 400 invalid_product
	 */
	private void timeSlots(ProductRequest product, ProductRequest before) {
		Map<UUID, ProductRequest.Option> old = new HashMap<>();
		if (before != null && before.options() != null) {
			for (ProductRequest.Option o : before.options()) {
				if (o.id() != null) {
					old.put(o.id(), o);
				}
			}
		}
		List<String> reasons = TimeSlots.problems(product.options(), old, this.formSettings.current().dates());
		if (!reasons.isEmpty()) {
			throw ProductRules.invalid(reasons);
		}
	}

	/**
	 * byVehicle rows against the vehicle classes (batch 6): the class must exist and have a capacity.
	 * maxPeople = the class capacity (owner, 2026-12-14: no per-option limit; a sent value is ignored, and
	 * {@link #liveVehicles} follows later capacity changes).
	 * @throws ApiException 400 invalid_product
	 */
	private ProductRequest vehicleRows(ProductRequest product) {
		if (product.options().stream().noneMatch((o) -> o.people() != null && o.people().withVehicles())) {
			return product;
		}
		Map<UUID, Integer> capacities = new HashMap<>();
		this.jdbc.query("SELECT id, capacity FROM vehicle_classes", (rs) -> {
			capacities.put(rs.getObject("id", UUID.class), rs.getObject("capacity", Integer.class));
		});
		List<String> reasons = new ArrayList<>();
		List<Option> options = new ArrayList<>();
		for (int i = 0; i < product.options().size(); i++) {
			Option option = product.options().get(i);
			if (option.people() == null || !option.people().withVehicles()) {
				options.add(option);
				continue;
			}
			List<ProductRequest.VehicleRow> rows = new ArrayList<>();
			for (int j = 0; j < option.people().vehicles().size(); j++) {
				ProductRequest.VehicleRow row = option.people().vehicles().get(j);
				String at = "options[" + i + "].people.vehicles[" + j + "]";
				if (!capacities.containsKey(row.vehicleClassId())) {
					reasons.add(at + ".vehicleClassId: unknown vehicle class");
					continue;
				}
				Integer capacity = capacities.get(row.vehicleClassId());
				if (capacity == null) {
					reasons.add(at + ".vehicleClassId: give this vehicle class a capacity first");
					continue;
				}
				// bySeat (batch 13): the ranges end within the vehicle's seats.
				Integer last = row.lastSeat();
				if (last != null && last > capacity) {
					reasons.add(at + ".seatRanges: the last range ends after the vehicle's " + capacity + " seats");
					continue;
				}
				// Batch 18: people ranges end within the vehicle's seats; a row with only a price = 1..capacity.
				List<ProductRequest.SeatRange> ranges = row.priceRanges();
				if (ranges != null && !ranges.isEmpty()) {
					Integer lastPeople = ranges.get(ranges.size() - 1).to();
					if (lastPeople != null && lastPeople > capacity) {
						reasons.add(at + ".priceRanges: the last range ends after the vehicle's " + capacity + " seats");
						continue;
					}
				}
				else if ("byVehicle".equals(option.people().mode()) && row.price() != null) {
					ranges = List.of(new ProductRequest.SeatRange(1, capacity, row.price(), null));
				}
				rows.add(new ProductRequest.VehicleRow(row.vehicleClassId(), capacity, row.price(), row.seatRanges(),
						ranges));
			}
			ProductRequest.OptionPeople people = new ProductRequest.OptionPeople(option.people().mode(), List.of(), rows,
					null, option.people().seatRule());
			options.add(option.withPeople(people, ProductRules.vehiclePrices(people)));
		}
		if (!reasons.isEmpty()) {
			throw ProductRules.invalid(reasons);
		}
		return product.withOptions(options);
	}

	/**
	 * The road routes of the options' itineraries. A route is made again only when the stops' points
	 * changed (or it was missing); otherwise the stored one stays.
	 * @param before the product as stored (null on create)
	 */
	private ProductRequest routes(ProductRequest product, ProductRequest before) {
		List<ProductRequest.Option> options = new ArrayList<>();
		for (ProductRequest.Option option : product.options()) {
			ProductRequest.OptionItinerary itinerary = OptionDefaults.itinerary(option.itinerary());
			ProductRequest.ItineraryRoute route = null;
			if (itinerary.stops().size() >= 2) {
				ProductRequest.Option old = (before != null) ? OptionDefaults.option(before, option.id()) : null;
				ProductRequest.OptionItinerary oldItinerary = (old != null) ? old.itinerary() : null;
				// A stored road is kept when the stops are the same; a straight one is asked again (owner, 2026-12-31).
				route = (oldItinerary != null && oldItinerary.route() != null
						&& !"straight".equals(oldItinerary.route().source())
						&& points(oldItinerary.stops()).equals(points(itinerary.stops()))) ? oldItinerary.route()
								: this.routing.route(points(itinerary.stops()), true);
			}
			options.add(option.withItinerary(new ProductRequest.OptionItinerary(itinerary.stops(), route)));
		}
		return product.withOptions(options);
	}

	private static List<ma.atlaswings.backoffice.routing.RouteClient.Point> points(
			List<ProductRequest.ItineraryStop> stops) {
		return (stops == null) ? List.of()
				: stops.stream()
					.map((s) -> new ma.atlaswings.backoffice.routing.RouteClient.Point(s.lat(), s.lng()))
					.toList();
	}

	/**
	 * Asks the router again for one option (the "Retry" after a straight-line route).
	 * @return the option's itinerary with its new route
	 * @throws ApiException 404 product_not_found / option_not_found
	 */
	@Transactional
	public ProductRequest.OptionItinerary recomputeRoute(UUID actorId, UUID id, UUID optionId) {
		this.jdbc.queryForList("SELECT id FROM products WHERE id = ? FOR UPDATE", UUID.class, id);
		ProductRequest before = load(id).product();
		ProductRequest.Option option = OptionDefaults.option(before, optionId);
		if (option == null) {
			throw new ApiException(HttpStatus.NOT_FOUND, "option_not_found", "Option not found");
		}
		ProductRequest.OptionItinerary itinerary = OptionDefaults.itinerary(option.itinerary());
		ProductRequest.ItineraryRoute route = this.routing.route(points(itinerary.stops()), false);
		ProductRequest.OptionItinerary next = new ProductRequest.OptionItinerary(itinerary.stops(), route);
		if (!java.util.Objects.equals(itinerary.route(), route)) {
			List<ProductRequest.Option> options = before.options()
				.stream()
				.map((o) -> o.id().equals(optionId) ? o.withItinerary(next) : o)
				.toList();
			this.jdbc.update("UPDATE products SET options = ?::jsonb, updated_at = ?, updated_by = ? WHERE id = ?",
					write(options), Timestamp.from(this.clock.instant()), actorId, id);
			Map<String, Object> oldValue = new LinkedHashMap<>();
			oldValue.put("option", option.name());
			oldValue.put("route", itinerary.route());
			Map<String, Object> newValue = new LinkedHashMap<>();
			newValue.put("option", option.name());
			newValue.put("route", route);
			this.auditLog.record(AuditAction.PRODUCT_UPDATED, actorId, TARGET, id, oldValue, newValue);
		}
		return next;
	}

	/** Left out (null): the stored one (create: none). Sent without content: cleared. */
	private static ProductRequest.AdditionalInfo info(ProductRequest.AdditionalInfo given,
			ProductRequest.AdditionalInfo before) {
		if (given == null) {
			return before;
		}
		return (given.content() == null) ? null : given;
	}

	private String infoJson(ProductRequest.AdditionalInfo info) {
		return (info != null) ? write(info) : null;
	}

	/** The switch: off hides the product from the booking forms (PRD-32); its requests stay. */
	@Transactional
	public ProductResponse setActive(UUID actorId, UUID id, boolean active) {
		requireNotSystem(id);
		Stored stored = load(id);
		if (stored.product().active() != active) {
			this.jdbc.update("UPDATE products SET active = ?, updated_at = ?, updated_by = ? WHERE id = ?", active,
					Timestamp.from(this.clock.instant()), actorId, id);
			this.auditLog.record(active ? AuditAction.PRODUCT_ACTIVATED : AuditAction.PRODUCT_DEACTIVATED, actorId,
					TARGET, id, Map.of("active", !active), Map.of("active", active));
		}
		return get(id);
	}

	/**
	 * Only a product with no requests (PRD-09). Its images are removed from the storage once
	 * the delete is committed.
	 * @throws ApiException 404 product_not_found, 409 product_has_requests
	 */
	@Transactional
	public void delete(UUID actorId, UUID id) {
		requireNotSystem(id);
		Stored stored = load(id);
		long requests = this.usage.requestCount(id);
		if (requests > 0) {
			throw new ApiException(HttpStatus.CONFLICT, "product_has_requests",
					"It has " + requests + " requests. Turn it off instead.");
		}
		List<String> keys = this.jdbc.queryForList("SELECT storage_key FROM product_images WHERE product_id = ?",
				String.class, id);
		this.jdbc.update("DELETE FROM products WHERE id = ?", id);
		this.auditLog.record(AuditAction.PRODUCT_DELETED, actorId, TARGET, id, stored.product(), null);
		afterCommit(() -> keys.forEach(this.storage::delete));
	}

	/** PRD-20: full when the seats taken reach the seats limit of the day; null limit = unlimited, never full. */
	static boolean full(ProductUsage.Taken taken, Integer seatsLimit) {
		return seatsLimit != null && taken.seats() >= seatsLimit;
	}

	/** Always 12 numbers (January to December): missing ones are 0, extra ones are ignored. */
	static List<Long> months(long[] counts) {
		List<Long> months = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			months.add((counts != null && counts.length > i) ? counts[i] : 0L);
		}
		return months;
	}

	/**
	 * The "from" price: the lowest adult price of all options (if adult is off: the lowest price of
	 * any type). On a tie, the first one in the option order.
	 */
	static OptionPrice cheapest(ProductRequest product) {
		List<OptionPrice> prices = product.options().stream().flatMap((option) -> option.prices().stream()).toList();
		// Adult, or the one traveler price (V42); else any type.
		List<OptionPrice> adult = prices.stream()
			.filter((price) -> ProductCatalog.ADULT.equals(price.peopleType())
					|| ProductCatalog.TRAVELER.equals(price.peopleType()))
			.toList();
		return (adult.isEmpty() ? prices : adult).stream()
			.min(Comparator.comparing(OptionPrice::price))
			.orElse(null);
	}

	public static BigDecimal priceFrom(ProductRequest product) {
		OptionPrice cheapest = cheapest(product);
		return (cheapest != null) ? cheapest.price() : null;
	}

	/** The old price of the same option and people type as {@link #priceFrom} (null = no discount). */
	static BigDecimal priceFromOldPrice(ProductRequest product) {
		OptionPrice cheapest = cheapest(product);
		return (cheapest != null) ? cheapest.oldPrice() : null;
	}

	/** round((1 - price / oldPrice) x 100), or null without an old price. */
	static Integer discountPercent(BigDecimal price, BigDecimal oldPrice) {
		if (oldPrice == null || oldPrice.signum() <= 0 || price == null) {
			return null;
		}
		return BigDecimal.ONE.subtract(price.divide(oldPrice, 6, java.math.RoundingMode.HALF_UP))
			.multiply(new BigDecimal("100"))
			.setScale(0, java.math.RoundingMode.HALF_UP)
			.intValueExact();
	}

	/**
	 * Batch 10: every save (create and edit) needs at least one label and one destination; an old product without
	 * them gets them on its next save. Left out or empty = "labelIds: required" / "destinationIds: required".
	 */
	private static List<String> tagsRequired(ProductRequest body) {
		List<String> reasons = new ArrayList<>();
		if (body == null) {
			return reasons;
		}
		if (body.labelIds() == null || body.labelIds().stream().noneMatch(java.util.Objects::nonNull)) {
			reasons.add("labelIds: required");
		}
		if (body.destinationIds() == null || body.destinationIds().stream().noneMatch(java.util.Objects::nonNull)) {
			reasons.add("destinationIds: required");
		}
		return reasons;
	}

	/**
	 * A system product (V51: the transfer form's "Transfer") can't be edited, turned off or deleted.
	 * @throws ApiException 409 system_product
	 */
	void requireNotSystem(UUID id) {
		if (!this.jdbc.queryForList("SELECT system_key FROM products WHERE id = ? AND system_key IS NOT NULL",
				String.class, id).isEmpty()) {
			throw new ApiException(HttpStatus.CONFLICT, "system_product",
					"This product is used by the transfer form. It can't be changed here.");
		}
	}

	/** @throws ApiException 404 product_not_found */
	Stored load(UUID id) {
		List<Stored> found = this.jdbc.query("""
				SELECT p.*, u.id AS by_id, u.display_name AS by_name
				FROM products p LEFT JOIN users u ON u.id = p.updated_by WHERE p.id = ?""", this::stored, id);
		if (found.isEmpty()) {
			throw notFound();
		}
		Stored stored = found.get(0);
		List<ProductRequest.Faq> faqs = faqRows(id).stream()
			.map((f) -> new ProductRequest.Faq(f.question(), f.answer()))
			.toList();
		String slug = this.jdbc.queryForObject("SELECT slug FROM products WHERE id = ?", String.class, id);
		return new Stored(stored.id(), liveVehicles(stored.product().withFaqs(faqs).withSlug(slug)),
				stored.createdAt(), stored.updatedAt(), stored.updatedBy());
	}

	/**
	 * byVehicle rows read with maxPeople = the CURRENT class capacity (owner, 2026-12-14): a capacity
	 * changed later is followed by every option (null = the class has no capacity: no booking fits).
	 */
	private ProductRequest liveVehicles(ProductRequest product) {
		if (product.options() == null
				|| product.options().stream().noneMatch((o) -> o.people() != null && o.people().withVehicles())) {
			return product;
		}
		Map<UUID, Integer> capacities = new HashMap<>();
		Map<UUID, Integer> minimums = new HashMap<>();
		this.jdbc.query("SELECT id, capacity, min_passengers FROM vehicle_classes", (rs) -> {
			capacities.put(rs.getObject("id", UUID.class), rs.getObject("capacity", Integer.class));
			minimums.put(rs.getObject("id", UUID.class), rs.getObject("min_passengers", Integer.class));
		});
		return product.withOptions(product.options().stream().map((option) -> {
			if (option.people() == null || !option.people().withVehicles()) {
				return option;
			}
			List<ProductRequest.VehicleRow> rows = option.people().vehicles().stream()
				.map((row) -> new ProductRequest.VehicleRow(row.vehicleClassId(), capacities.get(row.vehicleClassId()),
						row.price(), row.seatRanges(), row.priceRanges(), minimums.get(row.vehicleClassId())))
				.toList();
			return option.withPeople(new ProductRequest.OptionPeople(option.people().mode(), List.of(), rows, null,
					option.people().seatRule()), option.prices());
		}).toList());
	}

	/**
	 * The slug check while typing: cleaned, then free or why not.
	 * @param excludeId the product being edited (its own slug is fine), or null
	 */
	@Transactional(readOnly = true)
	public SlugCheck slugAvailable(String slug, UUID excludeId) {
		String normalized = Slugs.normalize(slug);
		if (!Slugs.isValid(normalized)) {
			return new SlugCheck(false, normalized.isEmpty() ? null : normalized, "invalid");
		}
		if (Slugs.isReserved(normalized)) {
			return new SlugCheck(false, normalized, "reserved");
		}
		return slugTaken(normalized, excludeId) ? new SlugCheck(false, normalized, "taken")
				: new SlugCheck(true, normalized, null);
	}

	boolean slugTaken(String slug, UUID excludeId) {
		Integer count = this.jdbc.queryForObject("SELECT count(*) FROM products WHERE slug = ? AND id <> ?",
				Integer.class, slug, (excludeId != null) ? excludeId : new UUID(0, 0));
		return count != null && count > 0;
	}

	/** @param reason invalid, reserved or taken (null when available) */
	public record SlugCheck(boolean available, String normalized, String reason) {
	}

	/** The FAQ of a product, in order, with ids. */
	private List<ProductResponse.FaqResponse> faqRows(UUID productId) {
		return this.jdbc.query("SELECT id, question, answer FROM product_faqs WHERE product_id = ? ORDER BY position",
				(rs, n) -> new ProductResponse.FaqResponse(rs.getObject("id", UUID.class), rs.getString("question"),
						rs.getString("answer")),
				productId);
	}

	/** Replaces the FAQ list (new ids). */
	private void writeFaqs(UUID productId, List<ProductRequest.Faq> faqs) {
		this.jdbc.update("DELETE FROM product_faqs WHERE product_id = ?", productId);
		Timestamp now = Timestamp.from(this.clock.instant());
		for (int i = 0; i < faqs.size(); i++) {
			this.jdbc.update("""
					INSERT INTO product_faqs (id, product_id, position, question, answer, created_at, updated_at)
					VALUES (?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), productId, i + 1, faqs.get(i).question(),
					faqs.get(i).answer(), now, now);
		}
	}

	public static final String DAY_TRIP = "DAY_TRIP";

	public static final String TRANSFER = "TRANSFER";

	static final List<String> TYPES = List.of(DAY_TRIP, TRANSFER);

	/**
	 * The product exists and has this type (batch 25).
	 * @throws ApiException 404 product_not_found, 409 wrong_product_type
	 */
	static void requireType(JdbcTemplate jdbc, UUID id, String type) {
		List<String> found = jdbc.queryForList("SELECT type FROM products WHERE id = ?", String.class, id);
		if (found.isEmpty()) {
			throw notFound();
		}
		if (!type.equals(found.get(0))) {
			throw new ApiException(HttpStatus.CONFLICT, "wrong_product_type", TRANSFER.equals(found.get(0))
					? "This product is a transfer: use /api/transfer-products." : "This product is a day trip: use /api/products.");
		}
	}

	/** DAY_TRIP or TRANSFER. @throws ApiException 404 product_not_found */
	public String typeOf(UUID id) {
		List<String> found = this.jdbc.queryForList("SELECT type FROM products WHERE id = ?", String.class, id);
		if (found.isEmpty()) {
			throw notFound();
		}
		return found.get(0);
	}

	/** A category for a new or moved product: null when fine, else why not. keep = its current category. */
	String categoryProblem(UUID categoryId, UUID keep) {
		Tree tree = tree();
		return (categoryId.equals(keep) && tree.contains(categoryId)) ? null : tree.problem(categoryId);
	}

	static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "product_not_found", "Product not found");
	}

	static String imageUrl(UUID productId, UUID imageId) {
		return "/api/products/" + productId + "/images/" + imageId;
	}

	/** Runs after the current transaction is committed (or now, without a transaction). */
	static void afterCommit(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					action.run();
				}
			});
		}
		else {
			action.run();
		}
	}

	private Stored stored(ResultSet rs, int n) throws SQLException {
		UUID id = rs.getObject("id", UUID.class);
		ProductRequest product = new ProductRequest(rs.getString("name"), rs.getObject("category_id", UUID.class),
				rs.getString("overview"), rs.getString("description"), read(rs.getString("highlights"), STRINGS), read(rs.getString("included"), STRINGS),
				read(rs.getString("not_included"), STRINGS),
				this.json.readValue(rs.getString("need_to_know"), NeedToKnow.class),
				read(rs.getString("trust_signals"), STRINGS), read(rs.getString("people_types"), PEOPLE_TYPES),
				read(rs.getString("options"), OPTIONS), rs.getObject("free_cancellation_hours", Integer.class),
				this.json.readValue(rs.getString("pickup"), Pickup.class),
				new Capacity(rs.getInt("min_people"), rs.getInt("max_people"), rs.getObject("seats_per_day", Integer.class)),
				this.json.readValue(rs.getString("payment"), Payment.class), read(rs.getString("extras"), EXTRAS),
				rs.getBoolean("active"))
			.withAccessibility(this.json.readValue(rs.getString("accessibility"), ProductRequest.Accessibility.class))
			.withAdditionalInfo((rs.getString("additional_info") != null)
					? this.json.readValue(rs.getString("additional_info"), ProductRequest.AdditionalInfo.class) : null);
		UUID byId = rs.getObject("by_id", UUID.class);
		return new Stored(id, product, rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant(),
				(byId != null) ? new UserResponse.Inviter(byId, rs.getString("by_name")) : null);
	}

	private ProductResponse response(Stored stored, Tree tree) {
		ProductRequest p = stored.product();
		List<PeopleTypeResponse> peopleTypes = p.peopleTypes().stream().map((type) -> {
			PeopleTypeDef def = ProductCatalog.peopleType(type.code()).orElse(null);
			return new PeopleTypeResponse(type.code(), (def != null) ? def.label() : type.code(),
					def != null && def.infant(), Boolean.TRUE.equals(type.enabled()), type.minAge(), type.maxAge(),
					type.minCount(), type.maxCount());
		}).toList();
		List<OptionResponse> options = p.options()
			.stream()
			.map((option) -> new OptionResponse(option.id(), option.name(), option.description(),
					option.durationMinutes(), option.startTimes(), option.included(), option.notIncluded(),
					option.prices()
						.stream()
						.map((price) -> new PriceResponse(price.peopleType(), price.price(), price.oldPrice(),
								discountPercent(price.price(), price.oldPrice())))
						.toList(),
					PickupZones.of(option.pickup()), OptionDefaults.capacity(p, option), OptionDefaults.guideView(option),
					OptionDefaults.dropoff(option.dropoff()), option.privacy(), OptionDefaults.itinerary(option.itinerary()),
					OptionDefaults.schedule(option), OptionDefaults.people(p, option),
					OptionDefaults.perkIds(p, option), option.isActive(),
					(option.safety() != null) ? option.safety() : List.of(), option.tier(),
					option.ribbon(), option.ribbonColor(), option.ribbonFont(), OptionDefaults.guides(option),
					option.minNoticeHours(), option.ribbonTextColor()))
			.toList();
		List<ImageResponse> images = this.jdbc.query("""
				SELECT id, content_type, size_bytes, position FROM product_images WHERE product_id = ?
				ORDER BY position""", (rs, n) -> {
			UUID imageId = rs.getObject("id", UUID.class);
			return new ImageResponse(imageId, imageUrl(stored.id(), imageId), rs.getString("content_type"),
					rs.getInt("size_bytes"), rs.getInt("position"), n == 0);
		}, stored.id());
		long requests = this.usage.requestCount(stored.id());
		return new ProductResponse(stored.id(), p.name(), p.categoryId(), tree.path(p.categoryId()), p.overview(),
				p.description(), p.highlights(), p.included(), p.notIncluded(), p.needToKnow(),
				p.trustSignals(), peopleTypes, options, p.freeCancellationHours(), p.pickup(), p.capacity(),
				p.payment(), p.extras(), p.active(), images, options.size(), priceFrom(p), CURRENCY, requests,
				requests == 0, stored.createdAt(), stored.updatedAt(), stored.updatedBy(), faqRows(stored.id()),
				p.slug(), this.labels.ofProduct(stored.id()),
				(p.accessibility() != null) ? p.accessibility() : ProductRules.NO_ACCESSIBILITY, p.additionalInfo(),
				this.destinations.ofProduct(stored.id()));
	}


	private String write(Object value) {
		return this.json.writeValueAsString(value);
	}

	private <T> T read(String value, TypeReference<T> type) {
		return this.json.readValue(value, type);
	}

	private Tree tree() {
		return new Tree(this.categories.findAllOrdered());
	}

	record Stored(UUID id, ProductRequest product, Instant createdAt, Instant updatedAt,
			UserResponse.Inviter updatedBy) {
	}

	/**
	 * @param categories the whole tree; visible = active and every category above it active (a
	 * new product needs a visible category)
	 * @param peopleTypes the types a product can turn on, with their default ages
	 * @param trustSignals the signals a product can turn on
	 * @param infantsCountTowardMax from Form settings: do infants count in seats
	 * @param perkTypes the perk catalog: types and their items ("other" has none: a free name)
	 * @param perkPricings included, perPerson, perGroup
	 * @param minNoticeHours the general minimum notice (Form settings › dates), for the option help (owner,
	 * 2026-12-30: an option may have its own)
	 */
	public record Options(List<CategoryOption> categories, List<PeopleTypeDef> peopleTypes,
			List<TrustSignalDef> trustSignals, List<Integer> freeCancellationHours, boolean infantsCountTowardMax,
			String currency, List<ProductCatalog.PerkTypeDef> perkTypes, List<String> perkPricings,
			TimeSlotRange timeSlots, int minNoticeHours) {
	}

	/** Form settings › booking time slots: start times are firstSlot + n × slotStepMinutes, up to lastSlot. */
	public record TimeSlotRange(String firstSlot, String lastSlot, int slotStepMinutes) {
	}

	private TimeSlotRange timeSlots() {
		FormSettingsService.FormSettings.Dates d = this.formSettings.current().dates();
		return new TimeSlotRange(d.firstSlot(), d.lastSlot(), d.slotStepMinutes());
	}

	public record CategoryOption(UUID id, UUID parentId, String name, boolean active, boolean visible,
			List<CategoryOption> children) {
	}

	/** The categories in memory (the table is small). */
	private static final class Tree {

		private final Map<UUID, Category> byId = new HashMap<>();

		private final Map<UUID, List<Category>> children = new HashMap<>();

		Tree(List<Category> ordered) {
			for (Category category : ordered) {
				this.byId.put(category.getId(), category);
				this.children.computeIfAbsent(category.getParentId(), (key) -> new ArrayList<>()).add(category);
			}
		}

		boolean contains(UUID id) {
			return this.byId.containsKey(id);
		}

		/** Why a product can't go in this category, or null. */
		String problem(UUID id) {
			if (!this.byId.containsKey(id)) {
				return "unknown category";
			}
			return visible(id) ? null : "this category (or one above it) is turned off";
		}

		boolean visible(UUID id) {
			Set<UUID> seen = new HashSet<>();
			Category current = this.byId.get(id);
			while (current != null && seen.add(current.getId())) {
				if (!current.isActive()) {
					return false;
				}
				current = (current.getParentId() != null) ? this.byId.get(current.getParentId()) : null;
			}
			return true;
		}

		/** From the top-level category down to this one. */
		List<CategoryRef> path(UUID id) {
			List<CategoryRef> path = new ArrayList<>();
			Set<UUID> seen = new HashSet<>();
			Category current = this.byId.get(id);
			while (current != null && seen.add(current.getId())) {
				path.add(0, new CategoryRef(current.getId(), current.getName()));
				current = (current.getParentId() != null) ? this.byId.get(current.getParentId()) : null;
			}
			return path;
		}

		/** This category and every category below it (just the id when it is unknown). */
		List<UUID> withDescendants(UUID id) {
			List<UUID> ids = new ArrayList<>();
			List<UUID> todo = new ArrayList<>(List.of(id));
			Set<UUID> seen = new HashSet<>();
			while (!todo.isEmpty()) {
				UUID next = todo.remove(todo.size() - 1);
				if (seen.add(next)) {
					ids.add(next);
					this.children.getOrDefault(next, List.of()).forEach((child) -> todo.add(child.getId()));
				}
			}
			return ids;
		}

		List<CategoryOption> options(UUID parentId) {
			return this.children.getOrDefault(parentId, List.of())
				.stream()
				.map((c) -> new CategoryOption(c.getId(), c.getParentId(), c.getName(), c.isActive(),
						visible(c.getId()), options(c.getId())))
				.toList();
		}

	}

}
