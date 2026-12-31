package ma.atlaswings.backoffice.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The form with a transfer product (design/transfer-product/zones-contract.md 5, 6). */
class TransferProductQuoteIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testtpq01";

	private static final String AIRPORT = "5c000000-0000-4000-8000-0000000000a1";

	private static final String GOLF = "5c000000-0000-4000-8000-0000000000d1";

	private static final String AREA = "5c000000-0000-4000-8000-0000000000b1";

	@Autowired
	private TransferPublicController form;

	private String original;

	private String sedan;

	private String van;

	private UUID category;

	private LocalDate day;

	@BeforeEach
	void setUp() {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
		matchTransferSwitch();
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Atlas Transfers', 'https://transfer.atlaswings.ma', true, now(), now())""",
				UUID.randomUUID(), BRAND);
		this.sedan = UUID.randomUUID().toString();
		this.van = UUID.randomUUID().toString();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, display_order, active, capacity, max_bags, created_at, updated_at)
				VALUES (?::uuid, 'Test Q sedan', 50, true, 3, 3, now(), now()),
				       (?::uuid, 'Test Q van', 51, true, 7, 6, now(), now())""", this.sedan, this.van);
		this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", """
				{"version":1,
				 "general":{"active":true,"offMessage":"Paused","types":{"airport":true,"cityToCity":true,"inCity":true,
				   "golf":true},"roundTrip":true,"roundTripDiscountPercent":10,"roundingStep":1},
				 "window":{"minNoticeHours":6,"maxMonthsAhead":12,"serviceHours":{"from":"00:00","to":"23:59"}},
				 "places":{"airports":[{"id":"%s","code":"TST","name":"Test airport","lat":31.6,"lng":-8.0,"fee":5}],
				   "golfCourses":[{"id":"%s","name":"Test golf","lat":31.62,"lng":-8.01}],
				   "serviceArea":[{"id":"%s","name":"Marrakech","lat":31.65,"lng":-8.0,"radiusKm":40}],
				   "inCityMaxKm":10},
				 "prices":[{"vehicleClassId":"%s","baseFare":5,"perKm":1,"minimumFare":25,"active":true},
				           {"vehicleClassId":"%s","baseFare":10,"perKm":2,"minimumFare":25,"active":true}],
				 "night":{"enabled":true,"from":"22:00","to":"06:00","type":"percent","value":20},
				 "extras":[],
				 "rules":{"flightRequiredForAirportPickup":true,"freeCancellationHours":24},
				 "texts":{"trustLine":"","intro":"","infoBox":"","thankYou":"Thanks","termsLegalPageId":null}}"""
			.formatted(AIRPORT, GOLF, AREA, this.sedan, this.van));
		matchTransferSwitch();
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test quote transfers', 99, true, NULL, 'booking', now(), now())""", this.category);
		product("golf-day", true, """
				{"kind":"GOLF","shortDescription":"Play at Test golf","route":{"fromAreaId":"%s","golfCourseId":"%s",
				  "bothWays":true},"prices":[],"roundTripOn":true,"nightExtraOn":true,"rules":null,
				 "zones":{"mode":"radius","center":{"lat":31.65,"lng":-8.0,"label":null},
				   "rings":[{"id":"%s","radiusKm":10.0,"price":null}]},"fixedPrice":150.00}"""
			.formatted(AREA, GOLF, UUID.randomUUID()));
		product("rak-airport", true, """
				{"kind":"AIRPORT","shortDescription":null,"route":{"airportId":"%s","direction":"BOTH","areaIds":["%s"]},
				 "prices":[{"vehicleClassId":"%s","active":true,"oneWay":30,"roundTrip":null},
				           {"vehicleClassId":"%s","active":true,"oneWay":50,"roundTrip":90}],
				 "roundTripOn":true,"nightExtraOn":false,"rules":{"serviceHours":null,"minNoticeHours":12,
				   "freeCancellation":null,"flightRequired":true},
				 "zones":{"mode":"drawn","polygons":[{"id":"%s","name":"Medina","price":5,"points":[
				   {"lat":31.68,"lng":-8.02},{"lat":31.72,"lng":-8.02},{"lat":31.72,"lng":-7.98},{"lat":31.68,"lng":-7.98}]}]},
				 "fixedPrice":null,"infoBox":"Your driver waits at arrivals with a name sign."}"""
			.formatted(AIRPORT, AREA, this.sedan, this.van, UUID.randomUUID()));
		// In the city: Medina (0) and Hivernage (+5), side by side.
		product("city-ride", true, """
				{"kind":"IN_CITY","shortDescription":null,"route":{"areaId":"%s"},
				 "prices":[{"vehicleClassId":"%s","active":true,"oneWay":15,"roundTrip":30}],
				 "roundTripOn":true,"nightExtraOn":false,"rules":null,
				 "zones":{"mode":"drawn","polygons":[
				   {"id":"%s","name":"Medina","price":0,"points":[
				     {"lat":31.68,"lng":-8.02},{"lat":31.72,"lng":-8.02},{"lat":31.72,"lng":-7.98},{"lat":31.68,"lng":-7.98}]},
				   {"id":"%s","name":"Hivernage","price":5,"points":[
				     {"lat":31.64,"lng":-8.02},{"lat":31.67,"lng":-8.02},{"lat":31.67,"lng":-7.98},{"lat":31.64,"lng":-7.98}]}]},
				 "fixedPrice":null}""".formatted(AREA, this.sedan, UUID.randomUUID(), UUID.randomUUID()));
		product("draft-transfer", false, """
				{"kind":"IN_CITY","shortDescription":null,"route":{"areaId":"%s"},"prices":[],"roundTripOn":true,
				 "nightExtraOn":true,"rules":null,"zones":null,"fixedPrice":null}""".formatted(AREA));
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM transfer_holds");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE type = 'TRANSFER'");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test quote transfers'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test Q %'");
		if (this.original != null) {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", this.original);
			matchTransferSwitch();
		}
	}

	private void product(String slug, boolean published, String transfer) {
		this.jdbc.update("""
				INSERT INTO products (id, name, category_id, overview, description, need_to_know, people_types, options,
				                      free_cancellation_hours, pickup, min_people, max_people, seats_per_day,
				                      price_from, payment, active, created_at, updated_at, updated_by, slug, type, transfer)
				VALUES (?, ?, ?, NULL, NULL,
				        '{"whatToBring":[],"notAllowed":[],"accessibility":[],"additionalInfo":[]}', '[]', '[]', NULL,
				        '{"available":false,"note":null}', 1, 60, 1, NULL,
				        '{"depositType":"none","depositValue":null,"allowFullPayment":true}', ?, now(), now(), NULL, ?,
				        'TRANSFER', ?::jsonb)""", UUID.randomUUID(), "Test " + slug, this.category, published, slug,
				transfer);
	}

	private String trip(String type, String tripType, String from, String to, String returnTime, String slug) {
		return """
				{"type":"%s","tripType":"%s","from":%s,"to":%s,"pickup":{"date":"%s","time":"10:00"},%s
				 "adults":2,"children":0,"bags":1,"golfBags":0%s}"""
			.formatted(type, tripType, from, to, this.day,
					(returnTime != null) ? "\"return\":{\"date\":\"" + this.day + "\",\"time\":\"" + returnTime + "\"},"
							: "",
					(slug != null) ? ",\"productSlug\":\"" + slug + "\"" : "");
	}

	private static String address(double lat, double lng) {
		return "{\"kind\":\"address\",\"label\":\"Riad Test\",\"lat\":" + lat + ",\"lng\":" + lng + "}";
	}

	private static String airport() {
		return "{\"kind\":\"airport\",\"airportId\":\"" + AIRPORT + "\"}";
	}

	private static String golf() {
		return "{\"kind\":\"golf\",\"golfCourseId\":\"" + GOLF + "\"}";
	}

	private JsonNode car(JsonNode quote, String id) {
		for (JsonNode vehicle : quote.get("vehicles")) {
			if (vehicle.get("vehicleClassId").asString().equals(id)) {
				return vehicle;
			}
		}
		throw new AssertionError("no car " + id);
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertReason(HttpResponse<String> response, String field, String reason) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
		assertThat(JSON.readTree(response.body()).get("reasons").get(field).asString()).isEqualTo(reason);
	}

	private static String quote() {
		return "/api/public/transfer/quote?brand=" + BRAND;
	}

	@org.springframework.beans.factory.annotation.Autowired
	private TransferService transfers;

	@Test
	void theFormReadsAPublishedTransferProduct() throws Exception {
		Client visitor = client();
		// The cover photo for the receipt (owner, 2026-12-27): the first image by position, as a catalog image path.
		String cover = java.util.UUID.randomUUID().toString();
		this.jdbc.update("""
				INSERT INTO product_images (id, product_id, position, content_type, size_bytes, storage_key, created_at)
				SELECT ?::uuid, id, 1, 'image/png', 1, 'test/second.png', now() FROM products WHERE slug = 'rak-airport'
				UNION ALL
				SELECT ?::uuid, id, 0, 'image/png', 1, 'test/cover.png', now() FROM products WHERE slug = 'rak-airport'""",
				java.util.UUID.randomUUID().toString(), cover);
		JsonNode golf = ok(visitor.get("/api/public/transfer/products/golf-day"));
		assertThat(golf.get("kind").asString()).isEqualTo("GOLF");
		assertThat(golf.get("type").asString()).isEqualTo("golf");
		assertThat(golf.get("fixedPrice").decimalValue()).isEqualByComparingTo("150");
		assertThat(golf.get("cars").size()).isZero();
		assertThat(golf.get("roundTripOnly").asBoolean()).isTrue();
		assertThat(golf.get("route").get("golfCourseId").asString()).isEqualTo(GOLF);
		assertThat(golf.get("zones").get("mode").asString()).isEqualTo("radius");
		assertThat(golf.get("rules").get("minNoticeHours").asInt()).isEqualTo(6);
		assertThat(golf.get("rules").get("freeCancellationHours").asInt()).isEqualTo(24);

		JsonNode airport = ok(visitor.get("/api/public/transfer/products/rak-airport"));
		assertThat(airport.get("type").asString()).isEqualTo("airport");
		assertThat(airport.get("fixedPrice").isNull()).isTrue();
		assertThat(airport.get("roundTripOnly").asBoolean()).isFalse();
		assertThat(airport.get("rules").get("minNoticeHours").asInt()).isEqualTo(12);
		// Each product's own info box (owner, 2026-12-26).
		assertThat(airport.get("infoBox").asString()).isEqualTo("Your driver waits at arrivals with a name sign.");
		assertThat(golf.get("infoBox").isNull()).isTrue();
		assertThat(airport.get("imageUrl").asString()).isEqualTo("/api/public/catalog/images/" + cover);
		assertThat(golf.get("imageUrl").isNull()).isTrue();
		// Owner, 2026-12-30: the photo off the form = no imageUrl on the form; the website catalog still gets it.
		this.jdbc.update("UPDATE products SET transfer = transfer || '{\"showPhotoOnForm\": false}' WHERE slug = 'rak-airport'");
		assertThat(ok(visitor.get("/api/public/transfer/products/rak-airport")).get("imageUrl").isNull()).isTrue();
		assertThat(this.transfers.publicProduct("rak-airport", true).imageUrl())
			.isEqualTo("/api/public/catalog/images/" + cover);
		this.jdbc.update("UPDATE products SET transfer = transfer - 'showPhotoOnForm' WHERE slug = 'rak-airport'");
		assertThat(ok(visitor.get("/api/public/transfer/products/rak-airport")).get("imageUrl").asString())
			.isEqualTo("/api/public/catalog/images/" + cover);
		JsonNode sedan = airport.get("cars").get(0);
		assertThat(sedan.get("vehicleClassId").asString()).isEqualTo(this.sedan);
		assertThat(sedan.get("oneWay").decimalValue()).isEqualByComparingTo("30");
		// No round trip price set: one way x 2 (owner, 2026-12-31: no global discount any more).
		assertThat(sedan.get("roundTrip").decimalValue()).isEqualByComparingTo("60");
		assertThat(airport.get("cars").get(1).get("roundTrip").decimalValue()).isEqualByComparingTo("90");

		// Published only.
		HttpResponse<String> draft = visitor.get("/api/public/transfer/products/draft-transfer");
		assertThat(draft.statusCode()).isEqualTo(404);
		assertThat(draft.body()).contains("product_not_found");
		assertThat(visitor.get("/api/public/transfer/products/nope").statusCode()).isEqualTo(404);
		// A route place turned off in the settings hides the product.
		this.jdbc.update("UPDATE transfer_settings SET settings = jsonb_set(settings, '{places,golfCourses,0,active}', "
				+ "'false') WHERE id = 1");
		assertThat(visitor.get("/api/public/transfer/products/golf-day").statusCode()).isEqualTo(404);
	}

	@Test
	void aCarUnderItsMinPassengersIsLeftOut() throws Exception {
		// Owner, 2026-12-31: a minibus for 8 to 14, next to the sedan (no minimum, 3 seats).
		String minibus = UUID.randomUUID().toString();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, display_order, active, capacity, max_bags, min_passengers,
				                             created_at, updated_at)
				VALUES (?::uuid, 'Test Q minibus', 52, true, 14, 14, 8, now(), now())""", minibus);
		String zones = """
				"zones":{"mode":"drawn","polygons":[{"id":"%s","name":"Medina","price":0,"points":[
				  {"lat":31.68,"lng":-8.02},{"lat":31.72,"lng":-8.02},{"lat":31.72,"lng":-7.98},{"lat":31.68,"lng":-7.98}]}]}"""
			.formatted(UUID.randomUUID());
		product("group-airport", true, """
				{"kind":"AIRPORT","shortDescription":null,"route":{"airportId":"%s","direction":"BOTH","areaIds":["%s"]},
				 "prices":[{"vehicleClassId":"%s","active":true,"oneWay":30,"roundTrip":null},
				           {"vehicleClassId":"%s","active":true,"oneWay":120,"roundTrip":null}],
				 "roundTripOn":true,"nightExtraOn":false,"rules":null,%s,"fixedPrice":null}"""
			.formatted(AIRPORT, AREA, this.sedan, minibus, zones));
		product("minibus-only", true, """
				{"kind":"AIRPORT","shortDescription":null,"route":{"airportId":"%s","direction":"BOTH","areaIds":["%s"]},
				 "prices":[{"vehicleClassId":"%s","active":true,"oneWay":120,"roundTrip":null}],
				 "roundTripOn":true,"nightExtraOn":false,"rules":null,%s,"fixedPrice":null}"""
			.formatted(AIRPORT, AREA, minibus, zones.replace("Medina", "Medina 2")));
		Client visitor = client();
		JsonNode cars = ok(visitor.get("/api/public/transfer/products/group-airport")).get("cars");
		assertThat(cars.get(0).get("minCapacity").isNull()).isTrue();
		assertThat(cars.get(1).get("minCapacity").asInt()).isEqualTo(8);

		// 2: the sedan only, the minibus left out; nothing to ask (a car fits).
		JsonNode two = groupQuote(visitor, 2);
		assertThat(two.get("vehicles").size()).isEqualTo(1);
		assertThat(two.get("vehicles").get(0).get("vehicleClassId").asString()).isEqualTo(this.sedan);
		assertThat(two.get("minPeopleNeeded").isNull()).isTrue();
		// 7: the sedan is too small, the minibus left out: "This trip is for 8 people or more".
		JsonNode seven = groupQuote(visitor, 7);
		assertThat(seven.get("vehicles").size()).isEqualTo(1);
		assertThat(seven.get("vehicles").get(0).get("fits").asBoolean()).isFalse();
		assertThat(seven.get("minPeopleNeeded").asInt()).isEqualTo(8);
		// 8 and 14: the minibus fits (exactly the minimum, exactly the max).
		for (int people : new int[] { 8, 14 }) {
			JsonNode q = groupQuote(visitor, people);
			assertThat(car(q, minibus).get("fits").asBoolean()).isTrue();
			assertThat(car(q, minibus).get("minCapacity").asInt()).isEqualTo(8);
			assertThat(q.get("minPeopleNeeded").isNull()).isTrue();
		}
		// 15: too many for the minibus too (listed, too small); not a minimum problem.
		JsonNode fifteen = groupQuote(visitor, 15);
		assertThat(car(fifteen, minibus).get("tooSmall").asString()).isEqualTo("people");
		assertThat(fifteen.get("minPeopleNeeded").isNull()).isTrue();
		// A round trip follows the same rule.
		JsonNode round = ok(visitor.post(quote(), trip("airport", "roundTrip", airport(), address(31.70, -8.0),
				"18:00", "group-airport").replace("\"adults\":2", "\"adults\":9")));
		assertThat(car(round, minibus).get("fits").asBoolean()).isTrue();
		// The product with ONLY the minibus: no car at all for 3.
		JsonNode alone = ok(visitor.post(quote(), trip("airport", "oneWay", airport(), address(31.70, -8.0), null,
				"minibus-only").replace("\"adults\":2", "\"adults\":3")));
		assertThat(alone.get("vehicles").size()).isZero();
		assertThat(alone.get("minPeopleNeeded").asInt()).isEqualTo(8);

		// Never trust the form: the request with the minibus for 4 is refused, for 8 it is booked.
		String body = trip("airport", "oneWay", airport(), address(31.70, -8.0), null, "group-airport");
		body = body.substring(0, body.lastIndexOf('}')) + """
				,"vehicleClassId":"%s","flight":"AT 800",
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","note":null,"website":"","startedAt":"%s"}"""
			.formatted(minibus, Instant.now().minusSeconds(60));
		assertReason(visitor.post("/api/public/transfer/requests?brand=" + BRAND,
				body.replace("\"adults\":2", "\"adults\":4")), "vehicle", "too_few_people");
		HttpResponse<String> sent = visitor.post("/api/public/transfer/requests?brand=" + BRAND,
				body.replace("\"adults\":2", "\"adults\":8"));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
	}

	private JsonNode groupQuote(Client visitor, int people) throws Exception {
		return ok(visitor.post(quote(), trip("airport", "oneWay", airport(), address(31.70, -8.0), null, "group-airport")
			.replace("\"adults\":2", "\"adults\":" + people)));
	}

	@Test
	void golfHasOneFixedPriceForTheWholeTrip() throws Exception {
		Client visitor = client();
		JsonNode q = ok(visitor.post(quote(), trip("golf", "roundTrip", address(31.66, -8.0), golf(), "18:00",
				"golf-day")));
		for (JsonNode vehicle : q.get("vehicles")) {
			JsonNode price = vehicle.get("price");
			assertThat(price.get("total").decimalValue()).isEqualByComparingTo("150");
			assertThat(price.get("outbound").get("base").decimalValue()).isEqualByComparingTo("75");
			assertThat(price.get("return").get("total").decimalValue()).isEqualByComparingTo("75");
			assertThat(price.get("outbound").get("zone").decimalValue()).isEqualByComparingTo("0");
		}
		// Round trip only; the pickup must be inside the ring.
		assertReason(visitor.post(quote(), trip("golf", "oneWay", address(31.66, -8.0), golf(), null, "golf-day")),
				"tripType", "round_trip_only");
		assertReason(visitor.post(quote(), trip("golf", "roundTrip", address(31.80, -8.0), golf(), "18:00",
				"golf-day")), "from", "outside_area");
		// The product's kind must match the form type.
		assertReason(visitor.post(quote(), trip("cityToCity", "oneWay", address(31.66, -8.0), address(31.70, -8.0),
				null, "golf-day")), "type", "product_mismatch");
		assertThat(visitor.post(quote(), trip("golf", "roundTrip", address(31.66, -8.0), golf(), "18:00",
				"draft-transfer")).statusCode()).isEqualTo(404);
	}

	@Test
	void otherKindsUseTheCarPricePlusTheZoneExtraPerLeg() throws Exception {
		Client visitor = client();
		JsonNode one = ok(visitor.post(quote(), trip("airport", "oneWay", airport(), address(31.70, -8.0), null,
				"rak-airport")));
		// Only the product's cars; fixed price (no km, no airport fee) + zone 5.
		assertThat(one.get("vehicles").size()).isEqualTo(2);
		JsonNode sedan = car(one, this.sedan).get("price");
		assertThat(sedan.get("outbound").get("base").decimalValue()).isEqualByComparingTo("30");
		assertThat(sedan.get("outbound").get("zone").decimalValue()).isEqualByComparingTo("5");
		assertThat(sedan.get("outbound").get("airportFee").decimalValue()).isEqualByComparingTo("0");
		assertThat(sedan.get("total").decimalValue()).isEqualByComparingTo("35");
		assertThat(car(one, this.van).get("price").get("total").decimalValue()).isEqualByComparingTo("55");

		// Round trip at night (the product has no night extra): the sedan one way x 2 (no global discount since
		// 2026-12-31), the van its own round-trip price split in two; the zone is added on each leg.
		JsonNode round = ok(visitor.post(quote(), trip("airport", "roundTrip", airport(), address(31.70, -8.0),
				"23:00", "rak-airport")));
		JsonNode s = car(round, this.sedan).get("price");
		assertThat(s.get("discount").decimalValue()).isEqualByComparingTo("0");
		assertThat(s.get("return").get("night").decimalValue()).isEqualByComparingTo("0");
		assertThat(s.get("total").decimalValue()).isEqualByComparingTo("70");
		JsonNode v = car(round, this.van).get("price");
		assertThat(v.get("outbound").get("base").decimalValue()).isEqualByComparingTo("45");
		assertThat(v.get("total").decimalValue()).isEqualByComparingTo("100");

		// Outside every zone: not served.
		assertReason(visitor.post(quote(), trip("airport", "oneWay", airport(), address(31.75, -8.0), null,
				"rak-airport")), "to", "outside_area");

		// The request prices it the same and keeps a copy of the product.
		String body = trip("airport", "oneWay", airport(), address(31.70, -8.0), null, "rak-airport");
		body = body.substring(0, body.lastIndexOf('}')) + """
				,"vehicleClassId":"%s","flight":"AT 800",
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","note":null,"website":"","startedAt":"%s"}"""
			.formatted(this.sedan, Instant.now().minusSeconds(60));
		HttpResponse<String> sent = visitor.post("/api/public/transfer/requests?brand=" + BRAND, body);
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		assertThat(this.jdbc.queryForObject("SELECT total FROM bookings WHERE reference = ?", BigDecimal.class,
				reference)).isEqualByComparingTo("35");
		assertThat(this.jdbc.queryForObject("SELECT transfer -> 'product' ->> 'slug' FROM bookings WHERE reference = ?",
				String.class, reference)).isEqualTo("rak-airport");
		assertThat(this.jdbc.queryForObject(
				"SELECT transfer -> 'priceLines' ->> 'zone' FROM bookings WHERE reference = ?", String.class, reference))
			.isEqualTo("5.00");

		// Without a product: as before (distance pricing, every settings car, the airport fee).
		JsonNode plain = ok(visitor.post(quote(), trip("airport", "oneWay", airport(), address(31.70, -8.0), null,
				null)));
		assertThat(car(plain, this.sedan).get("price").get("outbound").get("airportFee").decimalValue())
			.isEqualByComparingTo("5");
	}

	@Test
	void inTheCityTheHigherZoneCountsBothWays() throws Exception {
		Client visitor = client();
		String medina = address(31.70, -8.0);
		String hivernage = address(31.655, -8.0);
		// Owner, 2026-12-27: the higher of the two zones, whatever the direction (Medina 0 → Hivernage 5 = 20).
		for (String[] ends : new String[][] { { medina, hivernage }, { hivernage, medina } }) {
			JsonNode price = car(ok(visitor.post(quote(), trip("inCity", "oneWay", ends[0], ends[1], null,
					"city-ride"))), this.sedan).get("price");
			assertThat(price.get("outbound").get("zone").decimalValue()).isEqualByComparingTo("5");
			assertThat(price.get("outbound").get("zoneName").asString()).isEqualTo("Hivernage");
			assertThat(price.get("total").decimalValue()).isEqualByComparingTo("20");
		}
		// The same zone twice: its extra once.
		JsonNode same = car(ok(visitor.post(quote(), trip("inCity", "oneWay", address(31.66, -8.01),
				address(31.65, -7.99), null, "city-ride"))), this.sedan).get("price");
		assertThat(same.get("outbound").get("zone").decimalValue()).isEqualByComparingTo("5");
		assertThat(same.get("total").decimalValue()).isEqualByComparingTo("20");
		JsonNode inMedina = car(ok(visitor.post(quote(), trip("inCity", "oneWay", address(31.69, -8.01),
				address(31.71, -7.99), null, "city-ride"))), this.sedan).get("price");
		assertThat(inMedina.get("outbound").get("zone").decimalValue()).isEqualByComparingTo("0");
		// No extra (0): no zone to name.
		assertThat(inMedina.get("outbound").get("zoneName").isNull()).isTrue();
		// Both ends must be in a zone.
		assertReason(visitor.post(quote(), trip("inCity", "oneWay", medina, address(31.60, -8.0), null, "city-ride")),
				"to", "outside_area");
		// A round trip: per leg, so both legs equal (15 + 5 each).
		String round = trip("inCity", "roundTrip", medina, hivernage, "18:00", "city-ride");
		JsonNode r = car(ok(visitor.post(quote(), round)), this.sedan).get("price");
		assertThat(r.get("outbound").get("total").decimalValue()).isEqualByComparingTo("20");
		assertThat(r.get("return").get("total").decimalValue()).isEqualByComparingTo("20");
		assertThat(r.get("return").get("zoneName").asString()).isEqualTo("Hivernage");
		assertThat(r.get("total").decimalValue()).isEqualByComparingTo("40");

		// The hold keeps that price, and the request saves it with the zone's name.
		String withCar = round.substring(0, round.lastIndexOf('}')) + ",\"vehicleClassId\":\"" + this.sedan + "\"}";
		HttpResponse<String> held = visitor.post("/api/public/transfer/holds?brand=" + BRAND, withCar);
		assertThat(held.statusCode()).as(held.body()).isEqualTo(201);
		JsonNode hold = JSON.readTree(held.body());
		assertThat(hold.get("price").get("total").decimalValue()).isEqualByComparingTo("40");
		this.jdbc.update("""
				UPDATE products SET transfer = jsonb_set(transfer, '{zones,polygons,1,price}', '9') WHERE slug = 'city-ride'""");
		String body = withCar.substring(0, withCar.lastIndexOf('}')) + """
				,"holdToken":"%s",
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","note":null,"website":"","startedAt":"%s"}"""
			.formatted(hold.get("token").asString(), Instant.now().minusSeconds(60));
		HttpResponse<String> sent = visitor.post("/api/public/transfer/requests?brand=" + BRAND, body);
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForList("SELECT total || ' ' || (transfer -> 'priceLines' ->> 'zoneName') "
				+ "FROM bookings ORDER BY start_time", String.class))
			.containsExactly("20.00 Hivernage", "20.00 Hivernage");
		// Without the hold, the new price (9) is quoted.
		assertThat(car(ok(visitor.post(quote(), round)), this.sedan).get("price").get("total").decimalValue())
			.isEqualByComparingTo("48");
	}

}
