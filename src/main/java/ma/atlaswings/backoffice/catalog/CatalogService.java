package ma.atlaswings.backoffice.catalog;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.configuration.FormSettingsService;
import ma.atlaswings.backoffice.product.DestinationService;
import ma.atlaswings.backoffice.product.LabelService;
import ma.atlaswings.backoffice.product.ProductRequest;
import ma.atlaswings.backoffice.product.ProductResponse;
import ma.atlaswings.backoffice.product.ProductService;
import ma.atlaswings.backoffice.publicform.PublicFormException;
import ma.atlaswings.backoffice.publicform.PublicFormResponse;
import ma.atlaswings.backoffice.publicform.PublicFormService;
import ma.atlaswings.backoffice.storage.ImageStorage;
import ma.atlaswings.backoffice.transfer.TransferResponse;
import ma.atlaswings.backoffice.transfer.TransferService;
import ma.atlaswings.backoffice.transfer.TransferSettings;
import ma.atlaswings.backoffice.transfer.TransferSettingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The public catalog of one brand's website (design/website-catalog/contract.md): the day trips the booking form sells
 * and the transfer products the transfer form sells, with the forms' own rules (a product the form refuses is not in the
 * catalog). Read-only, published products only, no private data.
 */
@Service
public class CatalogService {

	static final int SHORT_TEXT_MAX = 300;

	static final int SEO_MAX = 160;

	private final JdbcTemplate jdbc;

	private final PublicFormService forms;

	private final ProductService products;

	private final TransferService transfers;

	private final TransferSettingsService transferSettings;

	private final FormSettingsService formSettings;

	private final ImageStorage storage;

	private final String companyName;

	private final String apiUrl;

	private final String bookingUrl;

	private final String transferUrl;

	public CatalogService(JdbcTemplate jdbc, PublicFormService forms, ProductService products, TransferService transfers,
			TransferSettingsService transferSettings, FormSettingsService formSettings, ImageStorage storage,
			@Value("${app.company-name:Atlas Wings}") String companyName,
			@Value("${app.catalog.public-api-url:${app.base-url}}") String apiUrl,
			@Value("${app.catalog.booking-url:https://book.atlaswings.ma}") String bookingUrl,
			@Value("${app.catalog.transfer-url:https://transfer.atlaswings.ma}") String transferUrl) {
		this.jdbc = jdbc;
		this.forms = forms;
		this.products = products;
		this.transfers = transfers;
		this.transferSettings = transferSettings;
		this.formSettings = formSettings;
		this.storage = storage;
		this.companyName = companyName;
		this.apiUrl = strip(apiUrl);
		this.bookingUrl = strip(bookingUrl);
		this.transferUrl = strip(transferUrl);
	}

	// ---------------------------------------------------------------- shapes

	public record Catalog(Brand brand, String currency, List<Category> categories, List<Tag> destinations,
			List<Tag> labels, List<DayTrip> dayTrips, List<Transfer> transfers, Instant generatedAt) {
	}

	public record Brand(String publicId, String name, String websiteUrl, String companyName, Contact contact) {
	}

	/** The public contact numbers the forms show. */
	public record Contact(String whatsapp) {
	}

	/** @param kind DAY_TRIP or TRANSFER (the category's booking form) */
	public record Category(UUID id, String name, String slug, UUID parentId, String kind, int position) {
	}

	/**
	 * @param photos destinations only: the covers of up to 3 of its products ("Where we go"); labels: empty
	 * @param productSlugs destinations only: its products
	 */
	public record Tag(UUID id, String name, String slug, String colour, List<Photo> photos, List<String> productSlugs) {
	}

	/** @param width and height: null in v1 (not stored) */
	public record Photo(String url, String alt, Integer width, Integer height) {
	}

	/**
	 * A day-trip card.
	 * @param hub the top-level category's slug (day-trips, activities, tours)
	 * @param priceUnit person or vehicle (the cheapest option)
	 * @param groupType private, shared or both
	 */
	public record DayTrip(UUID id, String slug, String name, String shortText, String hub, UUID categoryId,
			List<String> categoryPath, List<UUID> destinationIds, List<UUID> labelIds, List<TagRef> tags, Photo cover,
			List<Photo> images, BigDecimal priceFrom, BigDecimal oldPriceFrom, String priceUnit, Integer durationMinutes,
			String groupType, boolean pickup, String badge, Integer freeCancellationHours, BigDecimal rating,
			Integer reviewCount, Boolean featured, Integer position, String bookingUrl, Instant updatedAt) {
	}

	public record TagRef(String slug, String name) {
	}

	/** A transfer card (also a route of /catalog/transfers). */
	public record Transfer(String slug, String name, String shortText, String kind, String type, UUID categoryId,
			Route route, Photo cover, List<Photo> images, BigDecimal priceFrom, BigDecimal fixedPrice, String priceUnit,
			boolean roundTripOn, boolean roundTripOnly, List<Car> cars, Integer durationMinutes, Integer distanceKm,
			Boolean popular, String bookingUrl, Instant updatedAt) {
	}

	/** Place names (not ids); null when the kind has none. */
	public record Route(Place airport, String from, String to, String golfCourse) {
	}

	public record Place(String code, String name) {
	}

	/** @param minCapacity owner, 2026-12-31: min passengers, null = no rule */
	public record Car(UUID vehicleId, String name, Integer seats, Integer luggage, BigDecimal oneWay,
			BigDecimal roundTrip, Integer minCapacity) {
	}

	/** A day-trip page. */
	public record DayTripPage(DayTrip card, Seo seo, String description, List<String> overview,
			List<String> highlights, List<String> included, List<String> excluded, PickupInfo pickup,
			List<Stop> itinerary, List<String> goodToKnow, String cancellation, List<Faq> faq, List<OptionSummary> options,
			List<Object> reviews, List<String> similar) {
	}

	public record Seo(String title, String description) {
	}

	/** @param intro and window: null in v1 */
	public record PickupInfo(boolean available, String intro, List<String> areas, String window, String note) {
	}

	/** @param timeLabel and optional: null in v1 */
	public record Stop(String timeLabel, String title, String text, Boolean optional) {
	}

	public record Faq(String question, String answer) {
	}

	public record OptionSummary(UUID id, String name, String description, BigDecimal priceFrom, String priceUnit,
			Integer durationMinutes, List<String> startTimes, String privacy, String ribbon) {
	}

	/** A transfer page. */
	public record TransferPage(Transfer card, Seo seo, TransferResponse.ProductRules rules,
			ma.atlaswings.backoffice.product.TransferZones.Zones zones) {
	}

	/** GET /catalog/transfers. */
	public record Transfers(List<Place> airports, List<String> cities, List<String> golfCourses, List<Vehicle> vehicles,
			List<Transfer> routes) {
	}

	/** @param minCapacity owner, 2026-12-31: min passengers, null = no rule */
	public record Vehicle(UUID id, String name, Integer seats, Integer luggage, String imageUrl, Integer minCapacity) {
	}

	/** The stored photo. */
	public record Image(String contentType, byte[] bytes) {
	}

	// ---------------------------------------------------------------- reading

	/** @throws PublicFormException 400 brand_required, 404 brand_not_found, 410 brand_inactive */
	@Transactional(readOnly = true)
	public Catalog catalog(String brandParam) {
		Brand brand = brand(brandParam);
		List<DayTrip> trips = new ArrayList<>();
		Set<UUID> featured = featured();
		for (Found f : dayTrips(brand)) {
			DayTrip t = card(f, brand, trips.size() + 1);
			trips.add(withFeatured(t, featured.contains(t.id())));
		}
		Set<UUID> usedDestinations = new LinkedHashSet<>();
		Set<UUID> usedLabels = new LinkedHashSet<>();
		trips.forEach((t) -> {
			usedDestinations.addAll(t.destinationIds());
			usedLabels.addAll(t.labelIds());
		});
		List<Tag> destinations = new ArrayList<>();
		for (Tag d : tags("destinations", usedDestinations)) {
			List<DayTrip> with = trips.stream().filter((t) -> t.destinationIds().contains(d.id())).toList();
			destinations.add(new Tag(d.id(), d.name(), d.slug(), d.colour(),
					with.stream().map(DayTrip::cover).filter(Objects::nonNull).limit(3).toList(),
					with.stream().map(DayTrip::slug).toList()));
		}
		return new Catalog(brand, "EUR", categories(), destinations, tags("labels", usedLabels), trips,
				transferCards(brand), Instant.now());
	}

	/** @throws PublicFormException the brand errors, 404 product_not_found */
	@Transactional(readOnly = true)
	public Object product(String brandParam, String slug) {
		Brand brand = brand(brandParam);
		String clean = (slug == null) ? "" : slug.strip().toLowerCase(Locale.ROOT);
		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"SELECT id, type FROM products WHERE slug = ? AND system_key IS NULL", clean);
		if (!rows.isEmpty() && "TRANSFER".equals(rows.get(0).get("type"))) {
			TransferResponse.Product p = transferProduct(clean);
			if (p != null) {
				Transfer card = transferCard(p, brand, transferData((UUID) rows.get(0).get("id")));
				return new TransferPage(card, new Seo(p.name(), cut(p.shortDescription(), SEO_MAX)), p.rules(), p.zones());
			}
		}
		else if (!rows.isEmpty()) {
			Found f = found((UUID) rows.get(0).get("id"), brand);
			if (f != null) {
				return page(f, brand);
			}
		}
		throw new PublicFormException(HttpStatus.NOT_FOUND, "product_not_found", "This product does not exist");
	}

	@Transactional(readOnly = true)
	public Transfers transfers(String brandParam) {
		Brand brand = brand(brandParam);
		List<Transfer> routes = transferCards(brand);
		TransferSettings s = this.transferSettings.current();
		Set<String> airports = new LinkedHashSet<>();
		Set<String> cities = new LinkedHashSet<>();
		Set<String> golf = new LinkedHashSet<>();
		List<Place> airportList = new ArrayList<>();
		for (Transfer t : routes) {
			if (t.route().airport() != null && airports.add(t.route().airport().code())) {
				airportList.add(t.route().airport());
			}
			if (t.route().from() != null) {
				cities.add(t.route().from());
			}
			if (t.route().to() != null) {
				cities.add(t.route().to());
			}
			if (t.route().golfCourse() != null) {
				golf.add(t.route().golfCourse());
			}
		}
		List<Vehicle> vehicles = routes.isEmpty() ? List.of() : this.jdbc.query("""
				SELECT c.id, c.name, c.capacity, c.max_bags, c.min_passengers,
				       (SELECT i.id FROM vehicle_class_images i WHERE i.vehicle_class_id = c.id ORDER BY i.position LIMIT 1)
				         AS image_id
				FROM vehicle_classes c WHERE c.active AND c.capacity IS NOT NULL ORDER BY c.display_order, lower(c.name)""",
				(rs, n) -> {
					UUID id = rs.getObject("id", UUID.class);
					UUID image = rs.getObject("image_id", UUID.class);
					return new Vehicle(id, rs.getString("name"), rs.getObject("capacity", Integer.class),
							rs.getObject("max_bags", Integer.class),
							(image != null) ? this.apiUrl + "/api/public/vehicle-classes/" + id + "/images/" + image : null,
							rs.getObject("min_passengers", Integer.class));
				});
		return new Transfers(airportList, List.copyOf(cities), List.copyOf(golf), vehicles, routes);
	}

	/** A published product's photo. @throws PublicFormException 404 image_not_found */
	@Transactional(readOnly = true)
	public Image image(UUID imageId) {
		List<Map<String, Object>> rows = this.jdbc.queryForList("""
				SELECT i.content_type, i.storage_key FROM product_images i JOIN products p ON p.id = i.product_id
				WHERE i.id = ? AND p.active AND p.system_key IS NULL""", imageId);
		if (rows.isEmpty()) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "image_not_found", "This image does not exist");
		}
		byte[] bytes = this.storage.read((String) rows.get(0).get("storage_key"))
			.orElseThrow(() -> new PublicFormException(HttpStatus.NOT_FOUND, "image_not_found",
					"This image does not exist"));
		return new Image((String) rows.get(0).get("content_type"), bytes);
	}

	// ---------------------------------------------------------------- day trips

	/** What the booking form sells (its own rules) and the product's full stored fields. */
	private record Found(PublicFormResponse.Product form, ProductResponse full) {
	}

	private List<Found> dayTrips(Brand brand) {
		List<Found> out = new ArrayList<>();
		for (UUID id : this.jdbc.queryForList("""
				SELECT p.id FROM products p LEFT JOIN categories c ON c.id = p.category_id
				WHERE p.type = 'DAY_TRIP' AND p.system_key IS NULL AND p.active
				ORDER BY c.display_order NULLS LAST, lower(p.name)""", UUID.class)) {
			Found f = found(id, brand);
			if (f != null) {
				out.add(f);
			}
		}
		return out;
	}

	private Found found(UUID id, Brand brand) {
		try {
			PublicFormResponse.Form form = this.forms.catalogForm(brand.publicId(), id.toString());
			return new Found(form.product(), this.products.get(id));
		}
		catch (PublicFormException | ma.atlaswings.backoffice.common.ApiException ex) {
			return null;
		}
	}

	private DayTrip card(Found f, Brand brand, int position) {
		PublicFormResponse.Product p = f.form();
		ProductResponse full = f.full();
		List<PublicFormResponse.Option> options = p.options();
		PublicFormResponse.Option cheapest = options.stream()
			.filter((o) -> minPrice(o) != null)
			.min((a, b) -> minPrice(a).compareTo(minPrice(b)))
			.orElse(options.isEmpty() ? null : options.get(0));
		Integer duration = options.stream().map(PublicFormResponse.Option::durationMinutes).filter(Objects::nonNull)
			.min(Integer::compare).orElse(null);
		Set<String> privacy = new LinkedHashSet<>();
		options.forEach((o) -> {
			if (o.privacy() != null) {
				privacy.add(o.privacy());
			}
		});
		String group = privacy.contains("both") || privacy.size() > 1 ? "both" : privacy.stream().findFirst().orElse(null);
		boolean pickup = (p.pickup() != null && p.pickup().available()) || options.stream()
			.anyMatch((o) -> o.pickup() != null && o.pickup().mode() != null && !"none".equals(o.pickup().mode()));
		String badge = (cheapest != null && cheapest.ribbon() != null) ? cheapest.ribbon()
				: options.stream().map(PublicFormResponse.Option::ribbon).filter(Objects::nonNull).findFirst().orElse(null);
		List<TagRef> tags = new ArrayList<>();
		List<UUID> labelIds = new ArrayList<>();
		List<UUID> destinationIds = new ArrayList<>();
		for (LabelService.LabelRef l : full.labels()) {
			if (l.active()) {
				labelIds.add(l.id());
				tags.add(new TagRef(slug(l.name()), l.name()));
			}
		}
		for (DestinationService.DestinationRef d : full.destinations()) {
			if (d.active()) {
				destinationIds.add(d.id());
				tags.add(new TagRef(slug(d.name()), d.name()));
			}
		}
		List<String> path = full.categoryPath().stream().map(ProductResponse.CategoryRef::name).toList();
		List<Photo> images = full.images().stream()
			.map((i) -> new Photo(this.apiUrl + "/api/public/catalog/images/" + i.id(), full.name(), null, null))
			.toList();
		return new DayTrip(full.id(), full.slug(), full.name(), cut(full.overview(), SHORT_TEXT_MAX),
				path.isEmpty() ? null : slug(path.get(0)), full.categoryId(), path, destinationIds, labelIds, tags,
				images.isEmpty() ? null : images.get(0), images, p.priceFrom(), null,
				(cheapest != null && cheapest.people() != null && "byVehicle".equals(cheapest.people().mode())) ? "vehicle"
						: "person",
				duration, group, pickup, badge, p.freeCancellationHours(), null, null, null, position,
				this.bookingUrl + "/?p=" + full.slug() + "&aw_brand=" + brand.publicId(), full.updatedAt());
	}

	private static BigDecimal minPrice(PublicFormResponse.Option o) {
		return (o.prices() == null) ? null : o.prices().stream().map(ProductRequest.OptionPrice::price)
			.filter(Objects::nonNull).min(BigDecimal::compareTo).orElse(null);
	}

	private DayTripPage page(Found f, Brand brand) {
		DayTrip card = card(f, brand, 0);
		ProductResponse full = f.full();
		PublicFormResponse.Product p = f.form();
		List<String> overview = new ArrayList<>();
		if (full.overview() != null) {
			for (String part : full.overview().split("\\r?\\n\\s*\\r?\\n")) {
				if (!part.isBlank()) {
					overview.add(part.strip());
				}
			}
		}
		List<String> areas = new ArrayList<>();
		String pickupNote = (p.pickup() != null) ? p.pickup().note() : null;
		for (PublicFormResponse.Option o : p.options()) {
			if (o.pickup() == null) {
				continue;
			}
			if (o.pickup().places() != null) {
				o.pickup().places().forEach((pl) -> {
					if (pl.name() != null && !areas.contains(pl.name())) {
						areas.add(pl.name());
					}
				});
			}
			if (o.pickup().rings() != null && !o.pickup().rings().isEmpty()) {
				String ring = "Up to " + o.pickup().rings().get(o.pickup().rings().size() - 1).radiusKm()
					.stripTrailingZeros().toPlainString() + " km from "
						+ ((o.pickup().center() != null && o.pickup().center().label() != null) ? o.pickup().center().label()
								: "the centre");
				if (!areas.contains(ring)) {
					areas.add(ring);
				}
			}
			if (pickupNote == null && o.pickup().note() != null) {
				pickupNote = o.pickup().note();
			}
		}
		List<Stop> itinerary = new ArrayList<>();
		for (PublicFormResponse.Option o : p.options()) {
			if (o.itinerary() != null && o.itinerary().stops() != null && !o.itinerary().stops().isEmpty()) {
				for (ProductRequest.ItineraryStop stop : o.itinerary().stops()) {
					itinerary.add(new Stop(null, stop.name(), stop.activity(), null));
				}
				break;
			}
		}
		List<String> goodToKnow = new ArrayList<>();
		if (full.needToKnow() != null) {
			tools.jackson.databind.JsonNode n = tools.jackson.databind.json.JsonMapper.builder().build()
				.valueToTree(full.needToKnow());
			for (String key : List.of("whatToBring", "notAllowed", "accessibility", "additionalInfo")) {
				for (tools.jackson.databind.JsonNode item : n.path(key)) {
					String text = item.isString() ? item.asString() : item.path("text").asString(null);
					if (text != null && !text.isBlank()) {
						goodToKnow.add(text.strip());
					}
				}
			}
		}
		List<OptionSummary> options = p.options().stream()
			.map((o) -> new OptionSummary(o.id(), o.name(), o.description(), minPrice(o),
					(o.people() != null && "byVehicle".equals(o.people().mode())) ? "vehicle" : "person",
					o.durationMinutes(), o.startTimes(), o.privacy(), o.ribbon()))
			.toList();
		List<Faq> faq = (p.faqs() == null) ? List.of()
				: p.faqs().stream().map((q) -> new Faq(q.question(), q.answer())).toList();
		List<String> similar = new ArrayList<>();
		for (Found other : dayTrips(brand)) {
			if (similar.size() >= 4) {
				break;
			}
			if (!other.full().id().equals(full.id()) && !other.full().categoryPath().isEmpty()
					&& !full.categoryPath().isEmpty()
					&& other.full().categoryPath().get(0).id().equals(full.categoryPath().get(0).id())) {
				similar.add(other.full().slug());
			}
		}
		Integer hours = p.freeCancellationHours();
		return new DayTripPage(card, new Seo(full.name(), cut(full.overview(), SEO_MAX)), full.description(), overview,
				nz(full.highlights()), nz(full.included()), nz(full.notIncluded()),
				new PickupInfo(card.pickup(), null, areas, null, pickupNote), itinerary, goodToKnow,
				(hours != null) ? "Free cancellation up to " + hours + " hours before" : null, faq, options, List.of(),
				similar);
	}

	// ---------------------------------------------------------------- transfers

	private TransferResponse.Product transferProduct(String slug) {
		try {
			return this.transfers.publicProduct(slug, true);
		}
		catch (PublicFormException ex) {
			return null;
		}
	}

	private record TransferRow(UUID id, Instant updatedAt, List<UUID> images) {
	}

	private TransferRow transferData(UUID id) {
		Instant updated = this.jdbc.queryForObject("SELECT updated_at FROM products WHERE id = ?",
				java.sql.Timestamp.class, id).toInstant();
		return new TransferRow(id, updated, this.jdbc.queryForList(
				"SELECT id FROM product_images WHERE product_id = ? ORDER BY position", UUID.class, id));
	}

	private List<Transfer> transferCards(Brand brand) {
		if (!this.transferSettings.current().general().active()) {
			return List.of();
		}
		List<Transfer> out = new ArrayList<>();
		Set<UUID> featured = featured();
		for (Map<String, Object> row : this.jdbc.queryForList("""
				SELECT p.id, p.slug FROM products p LEFT JOIN categories c ON c.id = p.category_id
				WHERE p.type = 'TRANSFER' AND p.active ORDER BY c.display_order NULLS LAST, lower(p.name)""")) {
			TransferResponse.Product p = transferProduct((String) row.get("slug"));
			if (p != null) {
				Transfer t = transferCard(p, brand, transferData((UUID) row.get("id")));
				out.add(new Transfer(t.slug(), t.name(), t.shortText(), t.kind(), t.type(), t.categoryId(), t.route(),
						t.cover(), t.images(), t.priceFrom(), t.fixedPrice(), t.priceUnit(), t.roundTripOn(),
						t.roundTripOnly(), t.cars(), t.durationMinutes(), t.distanceKm(),
						featured.contains((UUID) row.get("id")), t.bookingUrl(), t.updatedAt()));
			}
		}
		return out;
	}

	private Transfer transferCard(TransferResponse.Product p, Brand brand, TransferRow data) {
		TransferSettings s = this.transferSettings.current();
		Map<UUID, TransferSettings.Airport> airports = new HashMap<>();
		s.places().airports().forEach((a) -> airports.put(a.id(), a));
		Map<UUID, String> cities = new HashMap<>();
		s.places().serviceArea().forEach((a) -> cities.put(a.id(), a.name()));
		Map<UUID, String> golf = new HashMap<>();
		s.places().golfCourses().forEach((g) -> golf.put(g.id(), g.name()));
		var r = p.route();
		Place airport = (r != null && r.airportId() != null && airports.containsKey(r.airportId()))
				? new Place(airports.get(r.airportId()).code(), airports.get(r.airportId()).name()) : null;
		String from = (r == null) ? null
				: (r.fromAreaId() != null) ? cities.get(r.fromAreaId())
						: (r.areaId() != null) ? cities.get(r.areaId())
								: (r.areaIds() != null && !r.areaIds().isEmpty()) ? cities.get(r.areaIds().get(0)) : null;
		String to = (r != null && r.toAreaId() != null) ? cities.get(r.toAreaId()) : null;
		String course = (r != null && r.golfCourseId() != null) ? golf.get(r.golfCourseId()) : null;
		List<Car> cars = p.cars().stream()
			.map((c) -> new Car(c.vehicleClassId(), c.name(), c.capacity(), c.maxBags(), c.oneWay(), c.roundTrip(),
					c.minCapacity()))
			.toList();
		BigDecimal from_ = (p.fixedPrice() != null) ? p.fixedPrice()
				: cars.stream().map(Car::oneWay).filter(Objects::nonNull).min(BigDecimal::compareTo).orElse(null);
		List<Photo> images = data.images().stream()
			.map((i) -> new Photo(this.apiUrl + "/api/public/catalog/images/" + i, p.name(), null, null))
			.toList();
		return new Transfer(p.slug(), p.name(), cut(p.shortDescription(), SHORT_TEXT_MAX), p.kind(), p.type(),
				categoryOf(data.id()), new Route(airport, from, to, course), images.isEmpty() ? null : images.get(0), images,
				from_, p.fixedPrice(), (p.fixedPrice() != null) ? "trip" : "vehicle", p.roundTripOn(), p.roundTripOnly(),
				cars, null, null, null, this.transferUrl + "/?p=" + p.slug() + "&aw_brand=" + brand.publicId(),
				data.updatedAt());
	}

	private UUID categoryOf(UUID productId) {
		return this.jdbc.queryForObject("SELECT category_id FROM products WHERE id = ?", UUID.class, productId);
	}

	// ---------------------------------------------------------------- brand, categories, tags

	private Brand brand(String publicId) {
		if (publicId == null || publicId.isBlank()) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "brand_required", "The request has no brand");
		}
		List<Map<String, Object>> rows = this.jdbc.queryForList(
				"SELECT public_id, name, website_url, active FROM brands WHERE public_id = ?", cut(publicId.strip(), 40));
		if (rows.isEmpty()) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "brand_not_found", "This brand does not exist");
		}
		if (!Boolean.TRUE.equals(rows.get(0).get("active"))) {
			throw new PublicFormException(HttpStatus.GONE, "brand_inactive", "This brand is not available");
		}
		String whatsapp = Optional.ofNullable(this.formSettings.current().help())
			.map(FormSettingsService.FormSettings.Help::whatsappNumber)
			.orElse(null);
		return new Brand((String) rows.get(0).get("public_id"), (String) rows.get(0).get("name"),
				(String) rows.get(0).get("website_url"), this.companyName, new Contact(whatsapp));
	}

	private List<Category> categories() {
		return this.jdbc.query("""
				WITH RECURSIVE tree AS (
				  SELECT id, parent_id, name, active, booking_form_key, display_order, booking_form_key AS form_key
				  FROM categories WHERE parent_id IS NULL AND active
				  UNION ALL
				  SELECT c.id, c.parent_id, c.name, c.active, c.booking_form_key, c.display_order,
				         coalesce(c.booking_form_key, tree.form_key)
				  FROM categories c JOIN tree ON c.parent_id = tree.id WHERE c.active)
				SELECT id, parent_id, name, form_key, display_order FROM tree ORDER BY display_order, lower(name)""",
				(rs, n) -> new Category(rs.getObject("id", UUID.class), rs.getString("name"), slug(rs.getString("name")),
						rs.getObject("parent_id", UUID.class),
						"transfer".equals(rs.getString("form_key")) ? "TRANSFER" : "DAY_TRIP", rs.getInt("display_order")));
	}

	/** v1 "featured" (home trips) and "popular" (routes): the products with an active label named "Featured". */
	private Set<UUID> featured() {
		return new java.util.HashSet<>(this.jdbc.queryForList("""
				SELECT pl.product_id FROM product_labels pl JOIN labels l ON l.id = pl.label_id
				WHERE l.active AND lower(l.name) = 'featured'""", UUID.class));
	}

	private static DayTrip withFeatured(DayTrip t, boolean featured) {
		return new DayTrip(t.id(), t.slug(), t.name(), t.shortText(), t.hub(), t.categoryId(), t.categoryPath(),
				t.destinationIds(), t.labelIds(), t.tags(), t.cover(), t.images(), t.priceFrom(), t.oldPriceFrom(),
				t.priceUnit(), t.durationMinutes(), t.groupType(), t.pickup(), t.badge(), t.freeCancellationHours(),
				t.rating(), t.reviewCount(), featured, t.position(), t.bookingUrl(), t.updatedAt());
	}

	private List<Tag> tags(String table, Set<UUID> used) {
		if (used.isEmpty()) {
			return List.of();
		}
		Map<UUID, Tag> byId = new LinkedHashMap<>();
		this.jdbc.query("SELECT id, name, colour FROM " + table + " WHERE active ORDER BY lower(name)", (rs) -> {
			UUID id = rs.getObject("id", UUID.class);
			if (used.contains(id)) {
				byId.put(id, new Tag(id, rs.getString("name"), slug(rs.getString("name")), rs.getString("colour"), List.of(),
						List.of()));
			}
		});
		return List.copyOf(byId.values());
	}

	// ---------------------------------------------------------------- helpers

	/** "Day trips" → "day-trips", "Côte & mer" → "cote-mer". */
	static String slug(String name) {
		if (name == null) {
			return null;
		}
		String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		return plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
	}

	static String cut(String text, int max) {
		if (text == null || text.isBlank()) {
			return null;
		}
		String t = text.strip().replaceAll("\\s+", " ");
		return (t.codePointCount(0, t.length()) <= max) ? t
				: t.substring(0, t.offsetByCodePoints(0, max - 1)).stripTrailing() + "…";
	}

	private static List<String> nz(List<String> list) {
		return (list != null) ? list : List.of();
	}

	private static String strip(String url) {
		String u = (url == null) ? "" : url.strip();
		while (u.endsWith("/")) {
			u = u.substring(0, u.length() - 1);
		}
		return u;
	}

}
