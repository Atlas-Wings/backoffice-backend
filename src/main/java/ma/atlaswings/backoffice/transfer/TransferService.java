package ma.atlaswings.backoffice.transfer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.common.PhoneNumbers;
import ma.atlaswings.backoffice.configuration.FormSettingsService;
import ma.atlaswings.backoffice.product.TransferProductService;
import ma.atlaswings.backoffice.product.TransferZones;
import ma.atlaswings.backoffice.publicform.PublicFormException;
import tools.jackson.databind.json.JsonMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The public transfer form (design/transfer-form/api-contract.md b, c, d): the settings it needs, the quote (the
 * server always prices) and the request, saved as NEW bookings, one per leg, on the system product "Transfer".
 */
@Service
public class TransferService {

	private static final Logger logger = LoggerFactory.getLogger(TransferService.class);

	static final String CURRENCY = "EUR";

	private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

	private static final Pattern TIME = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");

	private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	/** The flight as typed: one plain line, at most this long (longer is cut). The form only hints at odd ones. */
	static final int FLIGHT_MAX = 20;

	private static final Duration MIN_FILL_TIME = Duration.ofSeconds(3);

	private static final String REFERENCE_LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

	private static final List<String> TRACKING_KEYS = List.of("utm_source", "utm_medium", "utm_campaign", "utm_term",
			"utm_content", "aw_ch", "gclid", "fbclid");

	private final JdbcTemplate jdbc;

	private final TransferSettingsService settings;

	private final TransferRouter router;

	private final TransferCatalog catalog;

	private final AuditLog auditLog;

	private final JsonMapper json;

	private final Clock clock;

	private final ZoneId zone;

	private final SecureRandom random = new SecureRandom();

	private final FormSettingsService formSettings;

	private final ma.atlaswings.backoffice.payment.OnlinePaymentService payments;

	private final ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	private final ma.atlaswings.backoffice.promo.PromoService promos;

	/** The transfer form's holds (design/transfer-hold-pay). */
	@org.springframework.beans.factory.annotation.Autowired
	private TransferHolds holds;

	/** Batch 23: receipts. */
	@org.springframework.beans.factory.annotation.Autowired
	private ma.atlaswings.backoffice.billing.Billing billing;

	public TransferService(JdbcTemplate jdbc, TransferSettingsService settings, TransferRouter router,
			TransferCatalog catalog, AuditLog auditLog, JsonMapper json, Clock clock,
			@Value("${app.time-zone}") String timeZone, FormSettingsService formSettings,
			ma.atlaswings.backoffice.payment.OnlinePaymentService payments,
			ma.atlaswings.backoffice.booking.BookingEmails bookingEmails,
			ma.atlaswings.backoffice.promo.PromoService promos, ma.atlaswings.backoffice.visits.VisitService visits) {
		this.visits = visits;
		this.promos = promos;
		this.bookingEmails = bookingEmails;
		this.formSettings = formSettings;
		this.payments = payments;
		this.jdbc = jdbc;
		this.settings = settings;
		this.router = router;
		this.catalog = catalog;
		this.auditLog = auditLog;
		this.json = json;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	// ---------------------------------------------------------------- (b) the public settings

	@Transactional(readOnly = true)
	public TransferResponse.Settings publicSettings(String brandParam) {
		Brand brand = brand(brandParam);
		TransferSettings s = openSettings(brandParam);
		List<String> types = enabledTypes(s);
		List<TransferResponse.Place> airports = s.places()
			.airports()
			.stream()
			.filter(TransferSettings.Airport::active)
			.map((a) -> new TransferResponse.Place(a.id(), a.code(), a.name(), a.lat(), a.lng()))
			.toList();
		List<TransferResponse.Place> golf = s.places()
			.golfCourses()
			.stream()
			.filter(TransferSettings.GolfCourse::active)
			.map((g) -> new TransferResponse.Place(g.id(), null, g.name(), g.lat(), g.lng()))
			.toList();
		List<TransferResponse.Area> area = s.places()
			.serviceArea()
			.stream()
			.filter(TransferSettings.Area::active)
			.map((a) -> new TransferResponse.Area(a.name(), a.lat(), a.lng(), a.radiusKm()))
			.toList();
		List<TransferResponse.Extra> extras = s.extras()
			.stream()
			.filter(TransferSettings.Extra::active)
			.map((e) -> new TransferResponse.Extra(e.id(), e.name(), e.price(), e.maxQuantity()))
			.toList();
		String termsUrl = (s.texts().termsLegalPageId() != null) ? this.jdbc
			.queryForList("SELECT slug FROM legal_pages WHERE id = ? AND active", String.class,
					s.texts().termsLegalPageId())
			.stream()
			.findFirst()
			.map((slug) -> "/api/public/legal/" + slug)
			.orElse(null) : null;
		return new TransferResponse.Settings(new TransferResponse.Brand(brand.name(), brand.websiteUrl()), CURRENCY, types,
				s.general().roundTrip(), s.general().roundTripDiscountPercent(),
				new TransferResponse.Window(s.window().minNoticeHours(), s.window().maxMonthsAhead(),
						s.window().serviceHours(), today()),
				airports, golf, area, offered(s, null).stream().map(Car::view).toList(), extras,
				// Owner, 2026-12-31: the flight is always required at an airport pickup (the field stays, always true).
				new TransferResponse.Rules(true, s.rules().freeCancellationHours()),
				new TransferResponse.Texts(s.texts().trustLine(), s.texts().intro(), s.texts().infoBox(),
						s.texts().thankYou(), termsUrl),
				paymentView(s), this.formSettings.current().appearance(),
				this.formSettings.current().contact().languages(),
				(this.formSettings.current().help() != null) ? this.formSettings.current().help().whatsappNumber() : null);
	}

	/**
	 * The transfer form's OWN deposit rule (owner, 2026-12-31). "default" or none stored (only before V84) still reads
	 * as the form settings' rule.
	 */
	private ma.atlaswings.backoffice.product.ProductRequest.Payment rule(TransferSettings s) {
		return ma.atlaswings.backoffice.product.PaymentRules.effective(s.rules().payment(),
				this.formSettings.current().payment().defaultRule());
	}

	/** The transfer form's OWN switch (owner, 2026-12-31) and Stripe on the server. */
	private boolean onlineAvailable(TransferSettings s) {
		return s.rules() != null && s.rules().onlineOn() && this.formSettings.stripeAvailable();
	}

	private TransferResponse.Payment paymentView(TransferSettings s) {
		ma.atlaswings.backoffice.product.ProductRequest.Payment rule = rule(s);
		boolean available = onlineAvailable(s) && !"none".equals(rule.depositType());
		// Owner, 2026-12-31: the hold time is the only one; timeToPayMinutes stays for old open forms, = the hold time.
		return new TransferResponse.Payment(available, this.formSettings.current().payment().holdMinutes(),
				rule.depositType(), rule.depositValue(), ma.atlaswings.backoffice.product.PaymentRules.fullAllowed(rule),
				available ? this.formSettings.publishableKey() : null, available ? this.formSettings.paymentMode() : null,
				this.formSettings.current().payment().holdMinutes());
	}

	// ---------------------------------------------------------------- (c) the quote

	@Transactional(readOnly = true)
	public TransferResponse.Quote quote(String brandParam, TransferRequest in) {
		brand(brandParam);
		TransferSettings s = openSettings(brandParam);
		Map<String, String> reasons = new LinkedHashMap<>();
		Trip trip = trip(s, in, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		List<TransferResponse.VehicleQuote> vehicles = new ArrayList<>();
		// Owner, 2026-12-31: a car under its min passengers is LEFT OUT (an old form never shows it).
		Integer minPeopleNeeded = null;
		for (Car car : offered(s, trip.product())) {
			if (car.underMinimum(trip)) {
				if (car.tooSmall(trip) == null && (minPeopleNeeded == null || car.minCapacity() < minPeopleNeeded)) {
					minPeopleNeeded = car.minCapacity();
				}
				continue;
			}
			vehicles.add(car.quote(trip, price(s, trip, car), rule(s)));
		}
		vehicles.sort(Comparator.comparing((TransferResponse.VehicleQuote v) -> v.price().total())
			.thenComparing(TransferResponse.VehicleQuote::capacity));
		// Only when no car is left that fits: the smallest minimum of the cars the minimum alone left out.
		boolean anyFits = vehicles.stream().anyMatch(TransferResponse.VehicleQuote::fits);
		return new TransferResponse.Quote(CURRENCY, trip.routes(), vehicles, freeCancellation(s, trip),
				anyFits ? null : minPeopleNeeded);
	}

	// ---------------------------------------------------------------- transfer products (zones-contract.md 5, 6)

	/** Form type → transfer product kind. */
	private static final Map<String, String> KIND_OF_TYPE = Map.of("airport", "AIRPORT", "cityToCity", "CITY_TO_CITY",
			"inCity", "IN_CITY", "golf", "GOLF");

	record Product(UUID id, String slug, String name, TransferProductService.Data data) {

		boolean golf() {
			return "GOLF".equals(this.data.kind());
		}

	}

	/**
	 * A published transfer product whose route places are all on in the settings.
	 * @throws PublicFormException 404 product_not_found
	 */
	private Product product(TransferSettings s, String slug) {
		List<Product> found = blank(slug) ? List.of() : this.jdbc.query("""
				SELECT id, slug, name, transfer::text AS transfer FROM products
				WHERE slug = ? AND type = 'TRANSFER' AND active""", (rs, n) -> new Product(rs.getObject("id", UUID.class),
				rs.getString("slug"), rs.getString("name"),
				this.json.readValue(rs.getString("transfer"), TransferProductService.Data.class)), slug.strip());
		if (found.isEmpty() || TransferProductService.missing(found.get(0).data(), s, Map.of())
			.stream()
			.anyMatch((m) -> m.startsWith("route"))) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "product_not_found", "This product does not exist");
		}
		return found.get(0);
	}

	/** GET /api/public/transfer/products/{slug}. @throws PublicFormException 404, 410 transfer_form_off */
	@Transactional(readOnly = true)
	public TransferResponse.Product publicProduct(String slug) {
		return publicProduct(slug, false);
	}

	/**
	 * @param forCatalog the website catalog: shown even when the form is off (form-off contract: turning a form off
	 * never hides products on the website)
	 */
	@Transactional(readOnly = true)
	public TransferResponse.Product publicProduct(String slug, boolean forCatalog) {
		TransferSettings s = forCatalog ? this.settings.current() : openSettings(null);
		Product p = product(s, slug);
		TransferProductService.Data d = p.data();
		String type = KIND_OF_TYPE.entrySet().stream().filter((k) -> k.getValue().equals(d.kind())).findFirst()
			.map(Map.Entry::getKey).orElse(null);
		List<TransferResponse.ProductCar> cars = new ArrayList<>();
		if (!p.golf()) {
			for (Car car : offered(s, p)) {
				TransferProductService.Price price = car.productPrice();
				BigDecimal roundTrip = (price.roundTrip() != null) ? price.roundTrip().setScale(2)
						: roundTripOf(s, price.oneWay());
				cars.add(new TransferResponse.ProductCar(car.id(), car.name(), car.imageUrl(), car.capacity(),
						car.maxBags(), price.oneWay().setScale(2), roundTrip, car.minCapacity()));
			}
		}
		TransferProductService.Rules r = d.rules();
		TransferSettings.Hours hours = (r != null && r.serviceHours() != null)
				? new TransferSettings.Hours(r.serviceHours().from(), r.serviceHours().to()) : s.window().serviceHours();
		int notice = (r != null && r.minNoticeHours() != null) ? r.minNoticeHours() : s.window().minNoticeHours();
		Integer cancel = (r != null && r.freeCancellation() != null) ? r.freeCancellation().hours()
				: s.rules().freeCancellationHours();
		// Owner, 2026-12-31: always required at an airport pickup, whatever is stored (the field stays, always true).
		boolean flight = true;
		return new TransferResponse.Product(p.slug(), p.name(), d.kind(), type, d.shortDescription(), d.route(),
				d.zones(), p.golf() ? d.fixedPrice() : null, cars, p.golf() || (d.roundTripOn() && s.general().roundTrip()),
				p.golf(), d.nightExtraOn(), new TransferResponse.ProductRules(hours, notice, cancel, flight), d.infoBox(),
				// Owner, 2026-12-30: the form shows the photo only when the product says so; the website catalog always.
				(forCatalog || d.showsPhoto()) ? coverUrl(p.id()) : null);
	}

	/** The cover photo (first image by position), served by the public catalog's image path; null when none. */
	private String coverUrl(UUID productId) {
		return this.jdbc
			.queryForList("SELECT id FROM product_images WHERE product_id = ? ORDER BY position, id LIMIT 1", UUID.class,
					productId)
			.stream()
			.findFirst()
			.map((id) -> "/api/public/catalog/images/" + id)
			.orElse(null);
	}

	/** One way x 2, minus the settings round-trip discount on each leg (rounded to the step). */
	private static BigDecimal roundTripOf(TransferSettings s, BigDecimal oneWay) {
		BigDecimal step = s.general().roundingStep();
		BigDecimal off = round(oneWay.multiply(BigDecimal.valueOf(s.general().roundTripDiscountPercent()))
			.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP), step);
		return oneWay.subtract(off).max(BigDecimal.ZERO).multiply(BigDecimal.TWO).setScale(2, RoundingMode.HALF_UP);
	}

	/**
	 * The product checks of a trip: type, round trip, its own airport / golf course, the zones. Returns the zone
	 * extra per leg and the zone it comes from (0 and null when there are no zones or for golf).
	 */
	private static ZoneExtra productChecks(Product p, String type, boolean roundTrip, Point from, Point to,
			Map<String, String> reasons) {
		TransferProductService.Data d = p.data();
		if (!d.kind().equals(KIND_OF_TYPE.get(type))) {
			reasons.put("type", "product_mismatch");
			return ZoneExtra.NONE;
		}
		if (p.golf() && !roundTrip) {
			reasons.put("tripType", "round_trip_only");
		}
		else if (!p.golf() && roundTrip && !d.roundTripOn()) {
			reasons.put("tripType", "off");
		}
		TransferProductService.Route route = d.route();
		if (p.golf()) {
			Point course = (from.golf() != null) ? from : to;
			if (route == null || !course.golf().id().equals(route.golfCourseId())) {
				reasons.put((course == from) ? "from" : "to", "golf_mismatch");
			}
		}
		if ("AIRPORT".equals(d.kind())) {
			Point airport = (from.airport() != null) ? from : to;
			if (route == null || !airport.airport().id().equals(route.airportId())) {
				reasons.put((airport == from) ? "from" : "to", "airport_mismatch");
			}
		}
		TransferZones.Zones zones = d.zones();
		if (zones == null || reasons.containsKey("from") || reasons.containsKey("to")) {
			return ZoneExtra.NONE;
		}
		// The client's ends: city to city = the from city only (the one ring center); in a city = both; else the
		// address end. In a city the extra is the HIGHER of the two zones (owner, 2026-12-27: the same price both
		// ways; same zone twice = once; equal prices = the pickup's zone).
		List<String> fields = new ArrayList<>();
		if ("IN_CITY".equals(d.kind())) {
			fields.add("from");
			fields.add("to");
		}
		else if ("CITY_TO_CITY".equals(d.kind())) {
			fields.add("from");
		}
		else {
			fields.add(from.address() ? "from" : "to");
		}
		TransferZones.Match chosen = null;
		for (String field : fields) {
			Point end = "from".equals(field) ? from : to;
			TransferZones.Match match = TransferZones.find(zones, end.lat(), end.lng());
			if (match == null) {
				reasons.put(field, "outside_area");
			}
			else if (chosen == null || price(match).compareTo(price(chosen)) > 0) {
				chosen = match;
			}
		}
		return (p.golf() || chosen == null || reasons.containsKey("from") || reasons.containsKey("to"))
				? ZoneExtra.NONE
				: new ZoneExtra(price(chosen), (price(chosen).signum() > 0) ? chosen.name() : null);
	}

	private static BigDecimal price(TransferZones.Match match) {
		return (match.price() != null) ? match.price() : BigDecimal.ZERO;
	}

	/** A product's zone extra per leg and the zone's name (null when none). */
	record ZoneExtra(BigDecimal price, String name) {

		static final ZoneExtra NONE = new ZoneExtra(BigDecimal.ZERO, null);

	}

	// ---------------------------------------------------------------- holds (design/transfer-hold-pay)

	/**
	 * What a hold keeps: its price and (2026-12-30) the routes it was priced on, so the request stores the same km
	 * and minutes even when the route source changed since (Google back after a pause, OSRM down...).
	 */
	private String heldText(Price price, Trip trip) {
		tools.jackson.databind.node.ObjectNode node = this.json.valueToTree(price);
		tools.jackson.databind.node.ObjectNode routes = node.putObject(HELD_ROUTES);
		routes.set("outbound", this.json.valueToTree(trip.outbound()));
		if (trip.returnLeg() != null) {
			routes.set("return", this.json.valueToTree(trip.returnLeg()));
		}
		return this.json.writeValueAsString(node);
	}

	private static final String HELD_ROUTES = "routes";

	/** The trip with the hold's routes (a hold made before 2026-12-30 has none: the trip as it is). */
	private Trip heldRoutes(Trip trip, String text) {
		tools.jackson.databind.JsonNode routes = this.json.readTree(text).path(HELD_ROUTES);
		if (trip == null || !routes.has("outbound")) {
			return trip;
		}
		TransferRouter.Route outbound = this.json.treeToValue(routes.get("outbound"), TransferRouter.Route.class);
		TransferRouter.Route back = (trip.returnLeg() != null && routes.has("return"))
				? this.json.treeToValue(routes.get("return"), TransferRouter.Route.class) : trip.returnLeg();
		return new Trip(trip.type(), trip.roundTrip(), trip.from(), trip.to(), trip.pickup(), trip.returnPickup(),
				outbound, back, trip.adults(), trip.children(), trip.bags(), trip.golfBags(), trip.extras(),
				trip.product(), trip.zoneExtra(), trip.zoneName());
	}

	/** A hold's stored price, with exact amounts on the extra lines. */
	private Price heldPrice(String text) {
		tools.jackson.databind.node.ObjectNode node = (tools.jackson.databind.node.ObjectNode) this.json.readTree(text);
		node.remove(HELD_ROUTES);
		Price p = this.json.treeToValue(node, Price.class);
		List<Map<String, Object>> lines = new ArrayList<>();
		for (Map<String, Object> line : p.extraLines()) {
			Map<String, Object> copy = new LinkedHashMap<>(line);
			Object amount = copy.get("amount");
			if (amount != null && !(amount instanceof BigDecimal)) {
				copy.put("amount", new BigDecimal(String.valueOf(amount)).setScale(2, RoundingMode.HALF_UP));
			}
			lines.add(copy);
		}
		return new Price(p.outbound(), p.returnLeg(), p.discount(), p.extras(), p.total(), lines);
	}

	/** The car the client chose: offered, and big enough when people or bags are told (reasons.vehicle). */
	private Car car(TransferSettings s, Trip trip, TransferRequest in, Map<String, String> reasons) {
		if (blank(in.vehicleClassId())) {
			reasons.put("vehicle", "required");
			return null;
		}
		Car car = offered(s, (trip != null) ? trip.product() : null).stream()
			.filter((c) -> c.id().toString().equalsIgnoreCase(in.vehicleClassId().strip()))
			.findFirst()
			.orElse(null);
		if (car == null) {
			reasons.put("vehicle", "not_offered");
		}
		else if (trip != null && car.tooSmall(trip) != null) {
			reasons.put("vehicle", "too_small");
		}
		else if (trip != null && car.underMinimum(trip)) {
			// Owner, 2026-12-31: under the car's min passengers (never trust the form).
			reasons.put("vehicle", "too_few_people");
		}
		return car;
	}

	/**
	 * What a hold keeps, normalised: the request must send the same trip, car and product. Not the promo code (owner,
	 * 2026-12-30): a code applied during the hold is checked at the request, on the held price.
	 */
	String tripKey(TransferRequest in, Car car) {
		Map<String, Object> key = new LinkedHashMap<>();
		key.put("type", trim(in.type()));
		key.put("tripType", trim(in.tripType()));
		key.put("from", end(in.from()));
		key.put("to", end(in.to()));
		key.put("pickup", (in.pickup() != null) ? trim(in.pickup().date()) + " " + trim(in.pickup().time()) : null);
		key.put("return", ("roundTrip".equals(trim(in.tripType())) && in.returnTrip() != null)
				? trim(in.returnTrip().date()) + " " + trim(in.returnTrip().time()) : null);
		key.put("adults", (in.adults() != null) ? in.adults() : 1);
		key.put("children", (in.children() != null) ? in.children() : 0);
		key.put("bags", in.bags());
		key.put("golfBags", in.golfBags());
		java.util.TreeMap<String, Integer> extras = new java.util.TreeMap<>();
		if (in.extras() != null) {
			for (TransferRequest.ExtraChoice e : in.extras()) {
				if (e != null && !blank(e.id())) {
					extras.put(e.id().strip().toLowerCase(Locale.ROOT), (e.quantity() != null) ? e.quantity() : 1);
				}
			}
		}
		key.put("extras", extras);
		key.put("productSlug", blank(in.productSlug()) ? null : in.productSlug().strip().toLowerCase(Locale.ROOT));
		key.put("vehicleClassId", car.id().toString());
		return this.json.writeValueAsString(key);
	}

	/** The same held trip: promoCode left out on both sides (holds stored before 2026-12-30 still carry it). */
	private boolean sameTrip(String held, String requested) {
		tools.jackson.databind.JsonNode a = this.json.readTree(held);
		tools.jackson.databind.JsonNode b = this.json.readTree(requested);
		if (a instanceof tools.jackson.databind.node.ObjectNode oa) {
			oa.remove("promoCode");
		}
		if (b instanceof tools.jackson.databind.node.ObjectNode ob) {
			ob.remove("promoCode");
		}
		return a.equals(b);
	}

	private static Map<String, Object> end(TransferRequest.End end) {
		if (end == null) {
			return null;
		}
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("kind", trim(end.kind()));
		m.put("airportId", blank(end.airportId()) ? null : end.airportId().strip().toLowerCase(Locale.ROOT));
		m.put("golfCourseId", blank(end.golfCourseId()) ? null : end.golfCourseId().strip().toLowerCase(Locale.ROOT));
		m.put("lat", end.lat());
		m.put("lng", end.lng());
		return m;
	}

	/**
	 * Holds a quote: everything the request checks (trip, product, car, promo), priced like /quote, kept for the hold
	 * time. @throws PublicFormException 400 invalid_request, 409 promo_invalid, 410 transfer_form_off, 429
	 * too_many_holds
	 */
	@Transactional
	public TransferResponse.HoldCreated hold(String brandParam, TransferRequest in, String visitor) {
		if (in == null) {
			throw invalid(Map.of("body", "required"));
		}
		Brand brand = brand(brandParam);
		TransferSettings s = openSettings(brandParam);
		Map<String, String> reasons = new LinkedHashMap<>();
		Trip trip = trip(s, in, reasons, true);
		Car car = car(s, trip, in, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		Price price = price(s, trip, car);
		if (!blank(in.promoCode())) {
			try {
				this.promos.evaluate(in.promoCode(), "transfer", null, price.total(), null, false);
			}
			catch (ma.atlaswings.backoffice.promo.PromoService.Rejected ex) {
				throw ma.atlaswings.backoffice.promo.PublicPromoController.invalid(ex);
			}
		}
		int minutes = this.formSettings.current().payment().holdMinutes();
		java.time.Instant now = this.clock.instant();
		java.time.Instant expiresAt = now.plusSeconds(minutes * 60L).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		this.holds.lockVisitor(visitor);
		if (!blank(in.replaceToken())) {
			this.holds.release(in.replaceToken());
		}
		if (this.holds.activeFor(visitor) >= TransferHolds.MAX_PER_VISITOR) {
			throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_holds",
					"You are already holding spots. Finish or release them first.");
		}
		String token = this.holds.create(brand.id(), tripKey(in, car), car.id(), heldText(price, trip), visitor,
				expiresAt);
		return new TransferResponse.HoldCreated(token, expiresAt, now, minutes, price.view(rule(s)));
	}

	/** @throws PublicFormException 404 hold_not_found */
	@Transactional(readOnly = true)
	public TransferResponse.HoldStatus holdStatus(String token) {
		TransferHolds.Hold hold = this.holds.find(token);
		if (hold == null) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "hold_not_found", "No such hold");
		}
		java.time.Instant now = this.clock.instant();
		return new TransferResponse.HoldStatus(hold.statusAt(now), hold.expiresAt(), now);
	}

	/** The client leaves or changes the trip (unknown token: nothing). */
	@Transactional
	public void releaseHold(String token) {
		this.holds.release(token);
	}

	// ---------------------------------------------------------------- (d) the request

	/**
	 * Checks everything again, prices on the server and saves NEW bookings (two for a round trip, linked). A filled
	 * honeypot or a send under 3 s gets a reference that looks real, and nothing is saved.
	 */
	@Transactional
	public TransferResponse.Created request(String brandParam, TransferRequest in) {
		if (in == null) {
			throw invalid(Map.of("body", "required"));
		}
		String spam = spam(in);
		if (spam != null) {
			logger.info("Transfer form: a request was dropped as spam ({})", spam);
			return new TransferResponse.Created(fakeReference(), null);
		}
		Brand brand = brand(brandParam);
		// A hold made while the form was on still finishes until it ends (form-off contract); else off = refused.
		TransferHolds.Hold started = blank(in.holdToken()) ? null : this.holds.find(in.holdToken().strip());
		TransferSettings s = (started != null && started.activeAt(this.clock.instant())) ? this.settings.current()
				: openSettings(brandParam);
		Map<String, String> reasons = new LinkedHashMap<>();
		Trip trip = trip(s, in, reasons, true);

		// The car.
		Car car = car(s, trip, in, reasons);
		// The hold (design/transfer-hold-pay): still ACTIVE, and for this very quote (the booking form's codes).
		TransferHolds.Hold hold = null;
		if (!blank(in.holdToken())) {
			hold = this.holds.find(in.holdToken());
			if (hold == null || !hold.activeAt(this.clock.instant())) {
				throw new PublicFormException(HttpStatus.CONFLICT, "hold_expired",
						"Your time to book ran out. Hold your spot again.");
			}
			if (reasons.isEmpty() && car != null
					&& (!sameTrip(hold.tripKey(), tripKey(in, car))
							|| !hold.brandId().equals(brand.id()))) {
				throw new PublicFormException(HttpStatus.CONFLICT, "hold_mismatch",
						"Your choices changed after the spot was held. Hold your spot again.");
			}
		}
		// Flights: a pickup AT an airport always needs one (owner, 2026-12-31). Checked at the request only: the hold
		// does not receive the flight.
		String flight = flight(in.flight(), trip != null && trip.from().airport() != null, s, "flight", reasons);
		String returnFlight = (trip != null && trip.roundTrip())
				? flight(in.returnFlight(), trip.to().airport() != null, s, "returnFlight", reasons) : null;

		// Contact.
		String fullName = blank(in.fullName()) ? null : in.fullName().strip().replaceAll("\\s+", " ");
		if (fullName == null || fullName.length() < 2) {
			reasons.put("fullName", "required");
		}
		else if (fullName.length() > 100) {
			reasons.put("fullName", "too_long");
		}
		String phone = (in.phone() == null || blank(in.phone().e164())) ? null
				: PhoneNumbers.toE164(in.phone().e164().strip()).orElse("");
		if (phone == null) {
			reasons.put("phone", "required");
		}
		else if (phone.isEmpty() || phone.length() > 16) {
			reasons.put("phone", "invalid");
		}
		String email = blank(in.email()) ? null : Emails.normalize(in.email());
		if (email == null) {
			reasons.put("email", "required");
		}
		else if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
			reasons.put("email", "invalid");
		}
		String app = (in.messaging() != null && !blank(in.messaging().app()))
				? in.messaging().app().strip().toLowerCase(Locale.ROOT) : null;
		if (app != null && !FormSettingsService.MESSAGING_APPS.contains(app)) {
			reasons.put("messaging", "invalid_app");
		}
		String language = blank(in.language()) ? "en" : in.language().strip().toLowerCase(Locale.ROOT);
		if (!FormSettingsService.LANGUAGES.contains(language)) {
			reasons.put("language", "invalid");
		}
		String note = blank(in.note()) ? null : in.note().strip();
		if (note != null && note.length() > 500) {
			reasons.put("note", "too_long");
		}
		// Online payment (batch 11).
		String choice = blank(in.payment()) ? null : in.payment().strip();
		String paymentProblem = ma.atlaswings.backoffice.payment.OnlinePaymentService.check(choice, onlineAvailable(s),
				rule(s));
		if (paymentProblem != null) {
			reasons.put("payment", paymentProblem);
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}

		// The price, again on the server, and the bookings (one per leg).
		// With a hold: the price it keeps (the same amounts, whatever changed since).
		Price price = (hold != null) ? heldPrice(hold.price()) : price(s, trip, car);
		if (hold != null) {
			trip = heldRoutes(trip, hold.price());
		}
		UUID productId = this.catalog.productId();
		TransferCatalog.Option option = TransferCatalog.OPTIONS.get(trip.type());
		Map<String, Object> details = new LinkedHashMap<>();
		if (app != null) {
			String handle = (in.messaging() != null && !blank(in.messaging().handle()))
					? cut(in.messaging().handle().strip(), 100) : null;
			details.put("messaging", (handle != null) ? Map.of("app", app, "handle", handle) : Map.of("app", app));
		}
		details.put("language", language);
		Map<String, String> tracking = tracking(in.channel());
		if (!tracking.isEmpty()) {
			details.put("tracking", tracking);
		}
		UUID channelId = channel(tracking);
		Contact contact = new Contact(fullName, phone, email);

		UUID outboundId = UUID.randomUUID();
		UUID returnId = trip.roundTrip() ? UUID.randomUUID() : null;
		// The deposit rule (default resolved) and the deposit due per leg, split like the totals (batch 11).
		ma.atlaswings.backoffice.product.ProductRequest.Payment rule = rule(s);
		BigDecimal outTotal = legTotal(price.outbound(), price.extraLines());
		BigDecimal backTotal = trip.roundTrip() ? legTotal(price.returnLeg(), List.of()) : null;
		// Batch 17: a promo code on the whole trip (one use), split over the legs in proportion to their totals.
		ma.atlaswings.backoffice.booking.PromoCopy outPromo = null;
		ma.atlaswings.backoffice.booking.PromoCopy backPromo = null;
		BigDecimal payTotal = price.total();
		if (!blank(in.promoCode())) {
			ma.atlaswings.backoffice.promo.PromoService.Applied applied;
			try {
				applied = this.promos.evaluate(in.promoCode(), "transfer", null, price.total(), email, true);
			}
			catch (ma.atlaswings.backoffice.promo.PromoService.Rejected ex) {
				throw ma.atlaswings.backoffice.promo.PublicPromoController.invalid(ex);
			}
			BigDecimal tripTotal = price.total();
			BigDecimal outOff = (backTotal == null || tripTotal.signum() == 0) ? applied.discount()
					: applied.discount().multiply(outTotal).divide(tripTotal, 2, RoundingMode.HALF_UP);
			BigDecimal backOff = applied.discount().subtract(outOff);
			outPromo = new ma.atlaswings.backoffice.booking.PromoCopy(applied.id(), applied.code(), applied.type(),
					applied.value(), outOff, outTotal);
			outTotal = outTotal.subtract(outOff);
			if (backTotal != null) {
				backPromo = new ma.atlaswings.backoffice.booking.PromoCopy(applied.id(), applied.code(), applied.type(),
						applied.value(), backOff, backTotal);
				backTotal = backTotal.subtract(backOff);
			}
			payTotal = applied.newTotal();
		}
		BigDecimal[] deposits = legDeposits(rule, outTotal, backTotal);
		String outboundReference = insertLeg(outboundId, returnId, "outbound", trip, trip.outbound(), trip.from(),
				trip.to(), trip.pickup(), flight, car, price.outbound(), price.extraLines(), productId, option, brand,
				channelId, details, contact, note, rule, deposits[0], outPromo, true);
		String returnReference = null;
		if (trip.roundTrip()) {
			returnReference = insertLeg(returnId, outboundId, "return", trip, trip.returnLeg(), trip.to(), trip.from(),
					trip.returnPickup(), returnFlight, car, price.returnLeg(), List.of(), productId, option, brand,
					channelId, details, contact, note, rule, deposits[1], backPromo, false);
		}
		if (hold != null) {
			this.holds.convert(hold.token(), outboundId);
		}
		if (choice == null) {
			// Batch 15: "New booking" to the staff (the outbound leg; a "Pay" booking tells them when it is paid).
			this.bookingEmails.staff(outboundId);
			return new TransferResponse.Created(outboundReference, returnReference);
		}
		List<UUID> ids = (returnId != null) ? List.of(outboundId, returnId) : List.of(outboundId);
		String formUrl = this.jdbc.queryForList("SELECT url FROM booking_forms WHERE key = 'transfer'", String.class)
			.stream()
			.findFirst()
			.orElse("https://transfer.atlaswings.ma");
		String description = "Transfer " + option.name() + " (" + outboundReference + ")";
		if (hold != null) {
			// The new form pays on its own page, like the booking form (one PaymentIntent for both legs); the time to
			// pay is the hold's.
			java.time.Instant deadline = hold.expiresAt().isAfter(this.clock.instant()) ? hold.expiresAt()
					: this.clock.instant();
			ma.atlaswings.backoffice.payment.OnlinePaymentService.Start start = this.payments.startIntent(ids,
					outboundReference, choice, rule(s), payTotal, email, description, deadline);
			return new TransferResponse.Created(outboundReference, returnReference, start);
		}
		ma.atlaswings.backoffice.payment.OnlinePaymentService.Start start = this.payments.start(ids, outboundReference,
				choice, rule(s), payTotal, email, description, formUrl,
				// Owner, 2026-12-31: the old path without a hold also uses the hold time (Stripe Checkout needs 30
				// minutes at least: OnlinePaymentService.start keeps that floor).
				this.formSettings.current().payment().holdMinutes());
		return new TransferResponse.Created(outboundReference, returnReference, start);
	}

	/** A leg's total: its price and its extras. */
	private static BigDecimal legTotal(LegAmount amount, List<Map<String, Object>> extras) {
		BigDecimal extrasTotal = extras.stream()
			.map((e) -> (BigDecimal) e.get("amount"))
			.reduce(BigDecimal.ZERO, BigDecimal::add);
		return amount.total().add(extrasTotal).setScale(2, RoundingMode.HALF_UP);
	}

	/**
	 * The deposit due per leg: the rule's deposit on the whole price, split like the leg totals (the return leg
	 * gets the rest, so the two add up); no deposit = the leg's total.
	 * @param back the return leg's total, or null for a one-way trip
	 */
	static BigDecimal[] legDeposits(ma.atlaswings.backoffice.product.ProductRequest.Payment rule, BigDecimal out,
			BigDecimal back) {
		BigDecimal whole = (back != null) ? out.add(back) : out;
		BigDecimal deposit = ma.atlaswings.backoffice.product.PaymentRules.deposit(rule, whole);
		if (deposit == null) {
			return new BigDecimal[] { out, back };
		}
		if (back == null || whole.signum() == 0) {
			return new BigDecimal[] { deposit, (back != null) ? BigDecimal.ZERO.setScale(2) : null };
		}
		BigDecimal first = deposit.multiply(out).divide(whole, 2, RoundingMode.HALF_UP).min(out);
		return new BigDecimal[] { first, deposit.subtract(first).min(back) };
	}

	private String insertLeg(UUID id, UUID linkedId, String leg, Trip trip, TransferRouter.Route route, Point from,
			Point to, LocalDateTime pickup, String flight, Car car, LegAmount amount, List<Map<String, Object>> extras,
			UUID productId, TransferCatalog.Option option, Brand brand, UUID channelId, Map<String, Object> details,
			Contact contact, String note, ma.atlaswings.backoffice.product.ProductRequest.Payment rule,
			BigDecimal depositDue, ma.atlaswings.backoffice.booking.PromoCopy promo, boolean countsAsUse) {
		BigDecimal total = legTotal(amount, extras);
		if (promo != null) {
			total = total.subtract(promo.discount());
		}
		int people = trip.adults() + trip.children();
		Map<String, Object> line = new LinkedHashMap<>();
		line.put("code", "traveler");
		// Transfers have passengers only (owner, 2026-12-30).
		line.put("label", "Passengers (" + car.name() + ")");
		line.put("count", people);
		line.put("basePrice", amount.total());
		line.put("unitPrice", amount.total());
		line.put("amount", amount.total());
		Map<String, Object> transfer = new LinkedHashMap<>();
		transfer.put("type", trip.type());
		transfer.put("tripType", trip.roundTrip() ? "roundTrip" : "oneWay");
		transfer.put("leg", leg);
		transfer.put("linkedBookingId", linkedId);
		transfer.put("from", from.view());
		transfer.put("to", to.view());
		transfer.put("km", route.km());
		transfer.put("minutes", route.minutes());
		transfer.put("routeSource", route.source());
		// Owner, 2026-12-31: the road itself, so the hub can draw it; the quote had none = the shape cached since (null
		// for an estimate, never a fake road).
		transfer.put("geometry", (route.geometry() != null || "estimate".equals(route.source())) ? route.geometry()
				: this.router.cachedShape(from.lat(), from.lng(), to.lat(), to.lng()));
		transfer.put("adults", trip.adults());
		transfer.put("children", trip.children());
		transfer.put("passengers", trip.adults() + trip.children());
		transfer.put("bags", trip.bags());
		transfer.put("golfBags", trip.golfBags());
		Map<String, Object> lines = new LinkedHashMap<>();
		lines.put("base", amount.base());
		lines.put("night", amount.night());
		lines.put("airportFee", amount.airportFee());
		lines.put("zone", amount.zone());
		if (amount.zoneName() != null) {
			lines.put("zoneName", amount.zoneName());
		}
		lines.put("discount", amount.discount());
		transfer.put("priceLines", lines);
		if (trip.product() != null) {
			// The transfer product it was priced with (a copy: the product may change later).
			Map<String, Object> product = new LinkedHashMap<>();
			product.put("id", trip.product().id());
			product.put("slug", trip.product().slug());
			product.put("name", trip.product().name());
			product.put("kind", trip.product().data().kind());
			transfer.put("product", product);
		}
		transfer.put("note", note);
		String reference = newReference();
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.update("""
				INSERT INTO bookings (id, reference, product_id, option_id, option_name, trip_date, start_time, status,
				       payment_status, people, people_count, seats, extras, payment_rule, total, deposit_due, amount_paid,
				       pickup_address, flight, vehicle_class_id, customer_name, customer_phone, customer_email, source,
				       brand_id, channel_id, form_details, created_at, updated_at, dropoff, transfer, promo, promo_code_id)
				VALUES (?, ?, ?, ?, ?, ?, ?, 'NEW', 'UNPAID', ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?, ?, 0, ?, ?, ?, ?, ?, ?,
				        'FORM', ?, ?, ?::jsonb, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?)""", id, reference, productId, option.id(),
				option.name(), Date.valueOf(pickup.toLocalDate()), pickup.toLocalTime().toString(),
				this.json.writeValueAsString(List.of(line)), people, people, this.json.writeValueAsString(extras),
				this.json.writeValueAsString(rule), total, depositDue,
				cut(from.label(), 200), flight, car.id(), contact.name(), contact.phone(), contact.email(), brand.id(),
				channelId, this.json.writeValueAsString(details), now, now,
				this.json.writeValueAsString(Map.of("mode", "other", "address", cut(to.label(), 200))),
				this.json.writeValueAsString(transfer), (promo != null) ? this.json.writeValueAsString(promo) : null,
				(promo != null && countsAsUse) ? promo.promoCodeId() : null);
		Map<String, Object> logged = new LinkedHashMap<>();
		logged.put("reference", reference);
		logged.put("product", "Transfer");
		logged.put("option", option.name());
		logged.put("leg", leg);
		logged.put("tripDate", pickup.toLocalDate().toString());
		logged.put("startTime", pickup.toLocalTime().toString());
		logged.put("total", total.toPlainString());
		this.auditLog.record(AuditAction.BOOKING_CREATED, null, "BOOKING", id, null, logged);
		// Batch 23: each leg is a booking, with its own receipt.
		this.billing.issueReceipt(id, null);
		return reference;
	}

	// ---------------------------------------------------------------- the trip checks

	/** The checked trip, with its routes; null (and reasons) when a part is wrong. */
	/** How long POST /route waits for the road's shape (the quote never waits for it). */
	static final java.time.Duration ROAD_SHAPE_WAIT = java.time.Duration.ofSeconds(4);

	/** The places a type needs: one airport, one golf course, or two addresses. */
	private static void typeRules(String type, Point from, Point to, Map<String, String> reasons) {
		if (from == null || to == null || type == null || reasons.containsKey("type")) {
			return;
		}
		int airports = (from.airport() != null ? 1 : 0) + (to.airport() != null ? 1 : 0);
		int golf = (from.golf() != null ? 1 : 0) + (to.golf() != null ? 1 : 0);
		switch (type) {
			case "airport" -> {
				if (airports != 1 || golf != 0) {
					reasons.put(airports == 0 ? "from" : "to", "airport_required");
				}
			}
			case "golf" -> {
				if (golf != 1 || airports != 0) {
					reasons.put(golf == 0 ? "from" : "to", "golf_required");
				}
			}
			default -> {
				if (airports + golf > 0) {
					reasons.put(from.address() ? "to" : "from", "address_required");
				}
			}
		}
	}

	/**
	 * POST /api/public/transfer/route (owner, 2026-12-31, real roads): the road between A and B as soon as both are set
	 * (no date, time, people or car; no price). The same place rules as the quote.
	 * @throws PublicFormException 400 invalid_request {reasons}, 410 transfer_form_off
	 */
	@Transactional(readOnly = true)
	public TransferResponse.Road road(String brandParam, TransferRequest in) {
		brand(brandParam);
		TransferSettings s = openSettings(brandParam);
		Map<String, String> reasons = new LinkedHashMap<>();
		if (in == null) {
			throw invalid(Map.of("body", "required"));
		}
		String type = in.type();
		if (blank(type)) {
			reasons.put("type", "required");
		}
		else if (!TransferCatalog.TYPES.contains(type)) {
			reasons.put("type", "invalid");
		}
		else if (!enabledTypes(s).contains(type)) {
			reasons.put("type", "off");
		}
		Point from = point(s, in.from(), "from", reasons);
		Point to = point(s, in.to(), "to", reasons);
		typeRules(type, from, to, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		// Only this call waits for the shape (a few seconds); busy = null, the form asks once more.
		TransferRouter.Route r = this.router.route(from.lat(), from.lng(), to.lat(), to.lng(), ROAD_SHAPE_WAIT);
		return new TransferResponse.Road(r.geometry(), r.km(), r.minutes(), r.source());
	}

	private Trip trip(TransferSettings s, TransferRequest in, Map<String, String> reasons) {
		return trip(s, in, reasons, false);
	}

	/** @param booking a hold or a request: waits longer for the road (TransferRouter.routeToBook) */
	private Trip trip(TransferSettings s, TransferRequest in, Map<String, String> reasons, boolean booking) {
		if (in == null) {
			reasons.put("body", "required");
			return null;
		}
		String type = in.type();
		if (blank(type)) {
			reasons.put("type", "required");
		}
		else if (!TransferCatalog.TYPES.contains(type)) {
			reasons.put("type", "invalid");
		}
		else if (!enabledTypes(s).contains(type)) {
			reasons.put("type", "off");
		}
		boolean roundTrip = "roundTrip".equals(in.tripType());
		if (!"oneWay".equals(in.tripType()) && !roundTrip) {
			reasons.put("tripType", "invalid");
		}
		else if (roundTrip && !s.general().roundTrip()) {
			reasons.put("tripType", "off");
		}
		Point from = point(s, in.from(), "from", reasons);
		Point to = point(s, in.to(), "to", reasons);
		Product product = blank(in.productSlug()) ? null : product(s, in.productSlug());
		typeRules(type, from, to, reasons);
		ZoneExtra zoneExtra = ZoneExtra.NONE;
		if (product != null && from != null && to != null && type != null && !reasons.containsKey("type")
				&& !reasons.containsKey("from") && !reasons.containsKey("to")) {
			zoneExtra = productChecks(product, type, roundTrip, from, to, reasons);
		}
		// Dates.
		LocalDateTime pickup = when(s, in.pickup(), "pickup", reasons);
		LocalDateTime returnPickup = roundTrip ? when(s, in.returnTrip(), "return", reasons) : null;
		// People, bags, extras.
		int adults = count(in.adults(), 1, 60, reasons);
		int children = count(in.children(), 0, 60, reasons);
		// Owner, 2026-12-26: bags are optional; null = not told (the cars are then not checked for bags).
		Integer bags = optionalCount(in.bags(), 0, 60, reasons);
		Integer golfBags = optionalCount(in.golfBags(), 0, 60, reasons);
		List<Chosen> extras = extras(s, in.extras(), reasons);
		if (from == null || to == null || reasons.containsKey("type") || reasons.containsKey("from")
				|| reasons.containsKey("to")) {
			return null;
		}
		TransferRouter.Route outbound = booking ? this.router.routeToBook(from.lat(), from.lng(), to.lat(), to.lng())
				: this.router.route(from.lat(), from.lng(), to.lat(), to.lng());
		TransferRouter.Route back = !roundTrip ? null
				: booking ? this.router.routeToBook(to.lat(), to.lng(), from.lat(), from.lng())
						: this.router.route(to.lat(), to.lng(), from.lat(), from.lng());
		if ("inCity".equals(type) && outbound.km() > s.places().inCityMaxKm()) {
			reasons.put("to", "too_far_for_in_city");
		}
		if (pickup != null && returnPickup != null && returnPickup.isBefore(pickup.plusMinutes(outbound.minutes()))) {
			reasons.put("return", "before_arrival");
		}
		if (!reasons.isEmpty()) {
			return null;
		}
		return new Trip(type, roundTrip, from, to, pickup, returnPickup, outbound, back, adults, children, bags,
				golfBags, extras, product, zoneExtra.price().setScale(2, RoundingMode.HALF_UP), zoneExtra.name());
	}

	/** An end of the trip: a known airport or golf course, or an address inside the service area. */
	private Point point(TransferSettings s, TransferRequest.End end, String field, Map<String, String> reasons) {
		if (end == null || blank(end.kind())) {
			reasons.put(field, "required");
			return null;
		}
		switch (end.kind()) {
			case "airport" -> {
				TransferSettings.Airport airport = s.places()
					.airports()
					.stream()
					.filter(TransferSettings.Airport::active)
					.filter((a) -> a.id().toString().equalsIgnoreCase(trim(end.airportId())))
					.findFirst()
					.orElse(null);
				if (airport == null) {
					reasons.put(field, "unknown_airport");
					return null;
				}
				return new Point("airport", airport.name() + " (" + airport.code() + ")", airport.lat(), airport.lng(),
						airport, null, null);
			}
			case "golf" -> {
				TransferSettings.GolfCourse golf = s.places()
					.golfCourses()
					.stream()
					.filter(TransferSettings.GolfCourse::active)
					.filter((g) -> g.id().toString().equalsIgnoreCase(trim(end.golfCourseId())))
					.findFirst()
					.orElse(null);
				if (golf == null) {
					reasons.put(field, "unknown_golf_course");
					return null;
				}
				return new Point("golf", golf.name(), golf.lat(), golf.lng(), null, golf, null);
			}
			case "address" -> {
				String label = blank(end.label()) ? null : end.label().strip().replaceAll("\\s+", " ");
				if (label == null || label.length() > 200 || end.lat() == null || end.lng() == null
						|| end.lat() < -90 || end.lat() > 90 || end.lng() < -180 || end.lng() > 180) {
					reasons.put(field, "invalid");
					return null;
				}
				boolean inside = s.places()
					.serviceArea()
					.stream()
					.filter(TransferSettings.Area::active)
					.anyMatch((a) -> TransferRouter.haversineKm(a.lat(), a.lng(), end.lat(), end.lng()) <= a.radiusKm());
				if (!inside) {
					reasons.put(field, "outside_area");
					return null;
				}
				return new Point("address", label, end.lat(), end.lng(), null, null,
						blank(end.placeId()) ? null : cut(end.placeId().strip(), 300));
			}
			default -> {
				reasons.put(field, "invalid");
				return null;
			}
		}
	}

	/** A pickup date and time: in the service hours, after the notice, not too far ahead. */
	private LocalDateTime when(TransferSettings s, TransferRequest.When when, String field, Map<String, String> reasons) {
		if (when == null || blank(when.date()) || blank(when.time())) {
			reasons.put(field, "required");
			return null;
		}
		LocalDate date;
		try {
			date = DATE.matcher(when.date().strip()).matches() ? LocalDate.parse(when.date().strip()) : null;
		}
		catch (DateTimeParseException ex) {
			date = null;
		}
		if (date == null || !TIME.matcher(when.time().strip()).matches()) {
			reasons.put(field, "invalid");
			return null;
		}
		LocalTime time = LocalTime.parse(when.time().strip());
		LocalTime open = LocalTime.parse(s.window().serviceHours().from());
		LocalTime close = LocalTime.parse(s.window().serviceHours().to());
		ZonedDateTime now = ZonedDateTime.now(this.clock.withZone(this.zone));
		LocalDateTime at = date.atTime(time);
		if (time.isBefore(open) || time.isAfter(close)) {
			reasons.put(field, "outside_hours");
		}
		else if (at.atZone(this.zone).isBefore(now.plusHours(s.window().minNoticeHours()))) {
			reasons.put(field, "too_soon");
		}
		else if (date.isAfter(now.toLocalDate().plusMonths(s.window().maxMonthsAhead()))) {
			reasons.put(field, "too_far");
		}
		return at;
	}

	/** null stays null (not told); a number must be min..max. */
	private static Integer optionalCount(Integer value, int min, int max, Map<String, String> reasons) {
		if (value == null) {
			return null;
		}
		if (value < min || value > max) {
			reasons.put("tickets", "invalid");
		}
		return value;
	}

	private static int count(Integer value, int min, int max, Map<String, String> reasons) {
		int n = (value != null) ? value : min;
		if (n < min || n > max) {
			reasons.put("tickets", "invalid");
		}
		return n;
	}

	private static List<Chosen> extras(TransferSettings s, List<TransferRequest.ExtraChoice> given,
			Map<String, String> reasons) {
		List<Chosen> chosen = new ArrayList<>();
		if (given == null) {
			return chosen;
		}
		for (TransferRequest.ExtraChoice choice : given) {
			TransferSettings.Extra extra = (choice == null) ? null : s.extras()
				.stream()
				.filter((e) -> e.active() && e.id().toString().equalsIgnoreCase(trim(choice.id())))
				.findFirst()
				.orElse(null);
			int quantity = (choice != null && choice.quantity() != null) ? choice.quantity() : 1;
			if (extra == null || quantity < 1 || quantity > extra.maxQuantity()
					|| chosen.stream().anyMatch((c) -> c.extra().id().equals(extra.id()))) {
				reasons.put("extras", "invalid");
				continue;
			}
			chosen.add(new Chosen(extra, quantity));
		}
		return chosen;
	}

	private static String flight(String given, boolean needed, TransferSettings s, String field,
			Map<String, String> reasons) {
		// Owner, 2026-12-26: never refused for its format; control characters out, spaces collapsed, upper case.
		String flight = (given == null) ? ""
				: given.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip().toUpperCase(Locale.ROOT);
		if (flight.isEmpty()) {
			// Owner, 2026-12-31: a pickup AT an airport always needs its flight number (only empty is refused, never
			// the format); the stored flight-required settings have no switch any more and are ignored.
			if (needed) {
				reasons.put(field, "required");
			}
			return null;
		}
		return (flight.length() > FLIGHT_MAX) ? flight.substring(0, FLIGHT_MAX).strip() : flight;
	}

	// ---------------------------------------------------------------- the price

	/**
	 * leg = round(max(minimumFare, baseFare + km x perKm) + night extra + airport fee); a round trip takes the
	 * discount off each leg; extras once (on the outbound leg). Rounded to the settings' step.
	 */
	Price price(TransferSettings s, Trip trip, Car car) {
		BigDecimal step = s.general().roundingStep();
		LegAmount outbound;
		LegAmount back;
		if (trip.product() != null && trip.product().golf()) {
			// GOLF: one fixed price for the whole trip (no km, night or fee), split over the two legs.
			BigDecimal fixed = trip.product().data().fixedPrice().setScale(2, RoundingMode.HALF_UP);
			BigDecimal half = fixed.divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP);
			BigDecimal zero = BigDecimal.ZERO.setScale(2);
			outbound = new LegAmount(half, zero, zero, zero, zero, half);
			back = trip.roundTrip() ? new LegAmount(fixed.subtract(half), zero, zero, zero, zero, fixed.subtract(half))
					: null;
		}
		else if (trip.product() != null) {
			TransferProductService.Price p = car.productPrice();
			BigDecimal[] bases = { p.oneWay(), p.oneWay() };
			boolean ownRoundTrip = trip.roundTrip() && p.roundTrip() != null;
			if (ownRoundTrip) {
				bases[0] = p.roundTrip().divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP);
				bases[1] = p.roundTrip().subtract(bases[0]);
			}
			boolean night = trip.product().data().nightExtraOn();
			outbound = productLeg(s, bases[0], trip.pickup(), trip.zoneExtra(), night,
					trip.roundTrip() && !ownRoundTrip, step).zoneName(trip.zoneName());
			back = trip.roundTrip() ? productLeg(s, bases[1], trip.returnPickup(), trip.zoneExtra(), night,
					!ownRoundTrip, step).zoneName(trip.zoneName()) : null;
		}
		else {
			outbound = leg(s, trip.outbound(), trip.pickup(), trip.from(), trip.to(), car, trip.roundTrip(), step);
			back = trip.roundTrip()
					? leg(s, trip.returnLeg(), trip.returnPickup(), trip.to(), trip.from(), car, true, step) : null;
		}
		List<Map<String, Object>> extraLines = new ArrayList<>();
		BigDecimal extras = BigDecimal.ZERO.setScale(2);
		for (Chosen chosen : trip.extras()) {
			BigDecimal amount = round(chosen.extra().price().multiply(BigDecimal.valueOf(chosen.quantity())), step);
			extras = extras.add(amount);
			Map<String, Object> line = new LinkedHashMap<>();
			line.put("id", chosen.extra().id());
			line.put("name", chosen.extra().name());
			line.put("type", "transfer");
			line.put("pricing", "perGroup");
			line.put("quantity", chosen.quantity());
			line.put("amount", amount);
			extraLines.add(line);
		}
		BigDecimal discount = outbound.discount().add((back != null) ? back.discount() : BigDecimal.ZERO);
		BigDecimal total = outbound.total().add((back != null) ? back.total() : BigDecimal.ZERO).add(extras);
		return new Price(outbound, back, discount.setScale(2), extras, total.setScale(2), extraLines);
	}

	private static LegAmount leg(TransferSettings s, TransferRouter.Route route, LocalDateTime pickup, Point from,
			Point to, Car car, boolean roundTrip, BigDecimal step) {
		TransferSettings.ClassPrice p = car.price();
		BigDecimal distance = p.baseFare().add(p.perKm().multiply(BigDecimal.valueOf(route.km())));
		BigDecimal base = round(distance.max(p.minimumFare()), step);
		BigDecimal night = BigDecimal.ZERO.setScale(2);
		TransferSettings.Night rule = s.night();
		if (rule.enabled() && rule.value() != null && inWindow(pickup.toLocalTime(), rule.from(), rule.to())) {
			night = "percent".equals(rule.type())
					? round(base.multiply(rule.value()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP), step)
					: round(rule.value(), step);
		}
		BigDecimal fee = BigDecimal.ZERO.setScale(2);
		for (Point end : List.of(from, to)) {
			if (end.airport() != null && end.airport().fee() != null) {
				fee = fee.add(end.airport().fee());
			}
		}
		BigDecimal total = round(base.add(night).add(fee), step);
		BigDecimal discount = BigDecimal.ZERO.setScale(2);
		if (roundTrip && s.general().roundTripDiscountPercent() > 0) {
			discount = round(total.multiply(BigDecimal.valueOf(s.general().roundTripDiscountPercent()))
				.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP), step);
			total = total.subtract(discount).max(BigDecimal.ZERO);
		}
		return new LegAmount(base, night, fee.setScale(2), BigDecimal.ZERO.setScale(2), discount, total.setScale(2));
	}

	/**
	 * A transfer product leg: its fixed car price (no km, no airport fee: fixed means fixed) + the night extra (when
	 * the product follows it) + the zone extra; the settings round-trip discount on the car price when the product
	 * has no own round-trip price.
	 */
	private static LegAmount productLeg(TransferSettings s, BigDecimal price, LocalDateTime pickup, BigDecimal zone,
			boolean nightOn, boolean discountOn, BigDecimal step) {
		BigDecimal base = price.setScale(2, RoundingMode.HALF_UP);
		BigDecimal night = BigDecimal.ZERO.setScale(2);
		TransferSettings.Night rule = s.night();
		if (nightOn && rule.enabled() && rule.value() != null && inWindow(pickup.toLocalTime(), rule.from(), rule.to())) {
			night = "percent".equals(rule.type())
					? round(base.multiply(rule.value()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP), step)
					: round(rule.value(), step);
		}
		BigDecimal discount = BigDecimal.ZERO.setScale(2);
		if (discountOn && s.general().roundTripDiscountPercent() > 0) {
			discount = round(base.multiply(BigDecimal.valueOf(s.general().roundTripDiscountPercent()))
				.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP), step);
		}
		BigDecimal total = base.add(night).add(zone).subtract(discount).max(BigDecimal.ZERO);
		return new LegAmount(base, night, BigDecimal.ZERO.setScale(2), zone.setScale(2), discount, total.setScale(2));
	}

	/** In [from, to), across midnight when from > to. */
	static boolean inWindow(LocalTime time, String from, String to) {
		LocalTime start = LocalTime.parse(from);
		LocalTime end = LocalTime.parse(to);
		if (start.isBefore(end)) {
			return !time.isBefore(start) && time.isBefore(end);
		}
		return !time.isBefore(start) || time.isBefore(end);
	}

	/** To the nearest multiple of the step, half up, 2 decimals. */
	static BigDecimal round(BigDecimal value, BigDecimal step) {
		if (step == null || step.signum() <= 0) {
			return value.setScale(2, RoundingMode.HALF_UP);
		}
		return value.divide(step, 0, RoundingMode.HALF_UP).multiply(step).setScale(2, RoundingMode.HALF_UP);
	}

	private OffsetDateTime freeCancellation(TransferSettings s, Trip trip) {
		Integer hours = s.rules().freeCancellationHours();
		if (hours == null) {
			return null;
		}
		return trip.pickup().minusHours(hours).atZone(this.zone).toOffsetDateTime();
	}

	// ---------------------------------------------------------------- cars, settings, brand

	/** The cars the form offers: a price row that is on, an active class with a capacity; smallest first. */
	private List<Car> offered(TransferSettings s, Product product) {
		if (product != null && !product.golf()) {
			return productCars(product);
		}
		Map<UUID, TransferSettings.ClassPrice> prices = new HashMap<>();
		for (TransferSettings.ClassPrice p : s.prices()) {
			if (p.active()) {
				prices.put(p.vehicleClassId(), p);
			}
		}
		List<Car> cars = new ArrayList<>();
		this.jdbc.query("""
				SELECT v.id, v.name, v.description, v.capacity, v.max_bags, v.min_passengers,
				       (SELECT i.id FROM vehicle_class_images i WHERE i.vehicle_class_id = v.id ORDER BY i.position
				        LIMIT 1) AS cover
				FROM vehicle_classes v WHERE v.active AND v.capacity IS NOT NULL ORDER BY v.display_order""", (rs) -> {
			UUID id = rs.getObject("id", UUID.class);
			TransferSettings.ClassPrice price = prices.get(id);
			if (price != null) {
				UUID cover = rs.getObject("cover", UUID.class);
				cars.add(new Car(id, rs.getString("name"), rs.getString("description"), rs.getInt("capacity"),
						rs.getObject("max_bags", Integer.class),
						(cover != null) ? "/api/public/vehicle-classes/" + id + "/images/" + cover : null, price, null,
						rs.getObject("min_passengers", Integer.class)));
			}
		});
		cars.sort(Comparator.comparingInt(Car::capacity));
		return cars;
	}

	/** A transfer product's cars: its price rows that are on, for an active class with a capacity; smallest first. */
	private List<Car> productCars(Product product) {
		Map<UUID, TransferProductService.Price> prices = new HashMap<>();
		for (TransferProductService.Price p : product.data().prices()) {
			if (Boolean.TRUE.equals(p.active()) && p.oneWay() != null) {
				prices.put(p.vehicleClassId(), p);
			}
		}
		List<Car> cars = new ArrayList<>();
		this.jdbc.query("""
				SELECT v.id, v.name, v.description, v.capacity, v.max_bags, v.min_passengers,
				       (SELECT i.id FROM vehicle_class_images i WHERE i.vehicle_class_id = v.id ORDER BY i.position
				        LIMIT 1) AS cover
				FROM vehicle_classes v WHERE v.active AND v.capacity IS NOT NULL ORDER BY v.display_order""", (rs) -> {
			UUID id = rs.getObject("id", UUID.class);
			TransferProductService.Price price = prices.get(id);
			if (price != null) {
				UUID cover = rs.getObject("cover", UUID.class);
				cars.add(new Car(id, rs.getString("name"), rs.getString("description"), rs.getInt("capacity"),
						rs.getObject("max_bags", Integer.class),
						(cover != null) ? "/api/public/vehicle-classes/" + id + "/images/" + cover : null, null, price,
						rs.getObject("min_passengers", Integer.class)));
			}
		});
		cars.sort(Comparator.comparingInt(Car::capacity));
		return cars;
	}

	/**
	 * The settings, when the form is on (the Forms table's value). Off: 410 transfer_form_off with what the off page
	 * needs (design/form-off): offMessage, brand (when known), appearance, languages, helpWhatsapp; no prices.
	 */
	private TransferSettings openSettings(String brandParam) {
		TransferSettings s = this.settings.current();
		if (!s.general().active()) {
			var look = this.formSettings.current();
			PublicFormException off = new PublicFormException(HttpStatus.GONE, "transfer_form_off",
					"Transfers are not available")
				.with("offMessage", s.general().offMessage())
				.with("appearance", look.appearance())
				.with("languages", look.contact().languages())
				.with("helpWhatsapp", (look.help() != null) ? look.help().whatsappNumber() : null);
			if (!blank(brandParam)) {
				List<Map<String, Object>> rows = this.jdbc.queryForList(
						"SELECT public_id, name, website_url FROM brands WHERE public_id = ? AND active",
						cut(brandParam.strip(), 40));
				if (!rows.isEmpty()) {
					String id = (String) rows.get(0).get("public_id");
					off.with("brand", new ma.atlaswings.backoffice.publicform.PublicFormResponse.Brand(id,
							(String) rows.get(0).get("name"), "/api/public/brands/" + id + "/logo",
							(String) rows.get(0).get("website_url")));
				}
			}
			throw off;
		}
		return s;
	}

	/** For the zone check (form-off): 410 transfer_form_off when the form is off. */
	public void requireOpen() {
		openSettings(null);
	}

	/** For the promo check (form-off): the same, unless the client holds an active transfer hold. */
	@Transactional(readOnly = true)
	public void requireOpen(String brandParam, String holdToken) {
		TransferHolds.Hold started = blank(holdToken) ? null : this.holds.find(holdToken.strip());
		if (started == null || !started.activeAt(this.clock.instant())) {
			openSettings(brandParam);
		}
	}

	private static List<String> enabledTypes(TransferSettings s) {
		TransferSettings.Types t = s.general().types();
		List<String> types = new ArrayList<>();
		if (t.airport()) {
			types.add("airport");
		}
		if (t.cityToCity()) {
			types.add("cityToCity");
		}
		if (t.inCity()) {
			types.add("inCity");
		}
		if (t.golf()) {
			types.add("golf");
		}
		return types;
	}

	private Brand brand(String publicId) {
		if (blank(publicId)) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "brand_required", "The link has no brand");
		}
		List<Brand> found = this.jdbc.query("SELECT id, name, website_url, active FROM brands WHERE public_id = ?",
				(rs, n) -> new Brand(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("website_url"),
						rs.getBoolean("active")),
				cut(publicId.strip(), 40));
		if (found.isEmpty()) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "brand_not_found", "This booking page does not exist");
		}
		if (!found.get(0).active()) {
			throw new PublicFormException(HttpStatus.GONE, "brand_inactive", "This booking page is not available");
		}
		return found.get(0);
	}

	// ---------------------------------------------------------------- small helpers

	private String spam(TransferRequest in) {
		if (!blank(in.website())) {
			return "honeypot";
		}
		if (!blank(in.startedAt())) {
			try {
				Duration elapsed = Duration.between(OffsetDateTime.parse(in.startedAt().strip()).toInstant(),
						this.clock.instant());
				if (!elapsed.isNegative() && elapsed.compareTo(MIN_FILL_TIME) < 0) {
					return "too_fast";
				}
			}
			catch (DateTimeParseException ex) {
				// Not a date: ignored.
			}
		}
		return null;
	}

	private String newReference() {
		for (int attempt = 0; attempt < 20; attempt++) {
			String reference = fakeReference();
			Integer used = this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE reference = ?", Integer.class,
					reference);
			if (used == null || used == 0) {
				return reference;
			}
		}
		throw new IllegalStateException("No free booking reference");
	}

	private String fakeReference() {
		StringBuilder reference = new StringBuilder("AW-");
		for (int i = 0; i < 5; i++) {
			reference.append(REFERENCE_LETTERS.charAt(this.random.nextInt(REFERENCE_LETTERS.length())));
		}
		return reference.toString();
	}

	private static Map<String, String> tracking(Map<String, Object> channel) {
		Map<String, String> tracking = new LinkedHashMap<>();
		if (channel == null) {
			return tracking;
		}
		for (String key : TRACKING_KEYS) {
			if (channel.get(key) instanceof String value && !value.isBlank()) {
				tracking.put(key, cut(value.strip(), 200));
			}
		}
		return tracking;
	}

	private UUID channel(Map<String, String> tracking) {
		// The visits' rules (channels/visits-contract.md): utm_medium=referral reads utm_source as a host; else Direct.
		return this.visits.bookingChannel(tracking);
	}

	private final ma.atlaswings.backoffice.visits.VisitService visits;

	private LocalDate today() {
		return LocalDate.now(this.clock.withZone(this.zone));
	}

	private static PublicFormException invalid(Map<String, String> reasons) {
		return new PublicFormException(HttpStatus.BAD_REQUEST, "invalid_request", "Some answers need a fix")
			.with("reasons", reasons);
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	private static String trim(String value) {
		return (value != null) ? value.strip() : "";
	}

	private static String cut(String value, int max) {
		return (value == null || value.length() <= max) ? value : value.substring(0, max);
	}

	// ---------------------------------------------------------------- records

	private record Brand(UUID id, String name, String websiteUrl, boolean active) {
	}

	private record Contact(String name, String phone, String email) {
	}

	private record Chosen(TransferSettings.Extra extra, int quantity) {
	}

	/** @param kind airport, golf or address */
	record Point(String kind, String label, double lat, double lng, TransferSettings.Airport airport,
			TransferSettings.GolfCourse golf, String placeId) {

		boolean address() {
			return "address".equals(this.kind);
		}

		Map<String, Object> view() {
			Map<String, Object> view = new LinkedHashMap<>();
			view.put("kind", this.kind);
			view.put("label", this.label);
			if (this.airport != null) {
				view.put("code", this.airport.code());
			}
			view.put("lat", this.lat);
			view.put("lng", this.lng);
			if (this.placeId != null) {
				view.put("placeId", this.placeId);
			}
			return view;
		}

	}

	record Trip(String type, boolean roundTrip, Point from, Point to, LocalDateTime pickup, LocalDateTime returnPickup,
			TransferRouter.Route outbound, TransferRouter.Route returnLeg, int adults, int children, Integer bags,
			Integer golfBags, List<Chosen> extras, Product product, BigDecimal zoneExtra, String zoneName) {

		TransferResponse.Routes routes() {
			return new TransferResponse.Routes(
					new TransferResponse.Leg(this.outbound.km(), this.outbound.minutes(), this.outbound.source(),
							this.outbound.geometry()),
					(this.returnLeg != null) ? new TransferResponse.Leg(this.returnLeg.km(), this.returnLeg.minutes(),
							this.returnLeg.source(), this.returnLeg.geometry()) : null);
		}

	}

	/**
	 * @param productPrice the transfer product's price row (with a product, not golf), else null
	 * @param minCapacity owner, 2026-12-31: the class's min passengers, null = no rule
	 */
	record Car(UUID id, String name, String description, int capacity, Integer maxBags, String imageUrl,
			TransferSettings.ClassPrice price, TransferProductService.Price productPrice, Integer minCapacity) {

		/** Fewer passengers than the car's minimum (counted like the max). */
		boolean underMinimum(Trip trip) {
			return this.minCapacity != null && trip.adults() + trip.children() < this.minCapacity;
		}

		/** null, "people" or "bags". */
		String tooSmall(Trip trip) {
			if (trip.adults() + trip.children() > this.capacity) {
				return "people";
			}
			// Bags not told (both null): no bag check (owner, 2026-12-26).
			boolean told = trip.bags() != null || trip.golfBags() != null;
			int bags = ((trip.bags() != null) ? trip.bags() : 0) + ((trip.golfBags() != null) ? trip.golfBags() : 0);
			if (told && this.maxBags != null && bags > this.maxBags) {
				return "bags";
			}
			return null;
		}

		TransferResponse.VehicleClass view() {
			return new TransferResponse.VehicleClass(this.id, this.name, this.description, this.capacity, this.maxBags,
					this.imageUrl, this.minCapacity);
		}

		TransferResponse.VehicleQuote quote(Trip trip, Price price,
				ma.atlaswings.backoffice.product.ProductRequest.Payment rule) {
			String small = tooSmall(trip);
			return new TransferResponse.VehicleQuote(this.id, this.name, this.capacity, this.maxBags, this.imageUrl,
					small == null, small, price.view(rule), this.minCapacity);
		}

	}

	/** @param zoneName the zone the zone extra comes from (a product with zones), else null */
	record LegAmount(BigDecimal base, BigDecimal night, BigDecimal airportFee, BigDecimal zone, BigDecimal discount,
			BigDecimal total, String zoneName) {

		LegAmount(BigDecimal base, BigDecimal night, BigDecimal airportFee, BigDecimal zone, BigDecimal discount,
				BigDecimal total) {
			this(base, night, airportFee, zone, discount, total, null);
		}

		LegAmount zoneName(String name) {
			return new LegAmount(this.base, this.night, this.airportFee, this.zone, this.discount, this.total, name);
		}

		TransferResponse.LegPrice view() {
			return new TransferResponse.LegPrice(this.base, this.night, this.airportFee, this.zone, this.total,
					this.zoneName);
		}

	}

	record Price(LegAmount outbound, LegAmount returnLeg, BigDecimal discount, BigDecimal extras, BigDecimal total,
			List<Map<String, Object>> extraLines) {

		TransferResponse.Price view(ma.atlaswings.backoffice.product.ProductRequest.Payment rule) {
			return new TransferResponse.Price(this.outbound.view(),
					(this.returnLeg != null) ? this.returnLeg.view() : null, this.discount, this.extras, this.total,
					new TransferResponse.PayNow(ma.atlaswings.backoffice.product.PaymentRules.deposit(rule, this.total),
							this.total));
		}

	}

}
