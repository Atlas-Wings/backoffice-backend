package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Batch 25: transfer products (design/transfer-product/backend-contract.md). */
class TransferProductsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 1 };

	private static final String AIRPORT = "7a000000-0000-4000-8000-0000000000a1";

	private static final String MARRAKECH = "7a000000-0000-4000-8000-0000000000b1";

	private static final String PALMERAIE = "7a000000-0000-4000-8000-0000000000b2";

	private static final String GOLF = "7a000000-0000-4000-8000-0000000000d1";

	private String original;

	private UUID category;

	private UUID sedan;

	private UUID van;

	@BeforeEach
	void setUp() {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
		matchTransferSwitch();
		clean();
		settings(false);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test transfers', 99, true, NULL, 'booking', now(), now())""", this.category);
		this.sedan = carClass("Test TP Sedan", 1, true);
		this.van = carClass("Test TP Van", 2, true);
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test transfers'");
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test TP %'");
		if (this.original != null) {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", this.original);
			matchTransferSwitch();
		}
	}

	private UUID carClass(String name, int order, boolean active) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, description, display_order, active, created_at, updated_at, capacity,
				                             max_bags)
				VALUES (?, ?, NULL, ?, ?, now(), now(), 4, 3)""", id, name, 90 + order, active);
		return id;
	}

	/** Transfer settings with one airport and two cities (written as stored, with fixed ids). */
	private void settings(boolean formActive) {
		this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", """
				{"version":1,
				 "general":{"active":%s,"offMessage":"Paused","types":{"airport":true,"cityToCity":true,"inCity":true,
				   "golf":true},"roundTrip":true,"roundTripDiscountPercent":10,"roundingStep":1},
				 "window":{"minNoticeHours":12,"maxMonthsAhead":12,"serviceHours":{"from":"00:00","to":"23:59"}},
				 "places":{"airports":[{"id":"%s","code":"RAK","name":"Marrakech Menara","lat":31.6,"lng":-8.0,"fee":0}],
				   "golfCourses":[{"id":"%s","name":"Royal Golf","lat":31.59,"lng":-7.95}],
				   "serviceArea":[{"id":"%s","name":"Marrakech","lat":31.65,"lng":-8.0,"radiusKm":40},
				                  {"id":"%s","name":"Palmeraie","lat":31.67,"lng":-7.98,"radiusKm":10}],
				   "inCityMaxKm":10},
				 "prices":[],
				 "night":{"enabled":true,"from":"22:00","to":"06:00","type":"percent","value":20},
				 "extras":[{"id":"7a000000-0000-4000-8000-0000000000c1","name":"Child seat","price":5,"maxQuantity":3,
				   "active":true}],
				 "rules":{"flightRequiredForAirportPickup":true,"freeCancellationHours":24},
				 "texts":{"trustLine":"","intro":"","infoBox":"","thankYou":"Thanks","termsLegalPageId":null}}"""
			.formatted(formActive, AIRPORT, GOLF, MARRAKECH, PALMERAIE));
		matchTransferSwitch();
	}

	private String body(String status, String route, String prices, String rules) {
		return """
				{"status":%s,"name":"Marrakech Airport ↔ Hotel transfer","kind":"AIRPORT","categoryId":"%s",
				 "shortDescription":"Private car between the airport and your hotel.","route":%s,"prices":%s,
				 "roundTripOn":true,"nightExtraOn":false,"rules":%s}"""
			.formatted((status != null) ? "\"" + status + "\"" : "null", this.category, route, prices, rules);
	}

	private String airportRoute(String... areas) {
		return "{\"airportId\":\"" + AIRPORT + "\",\"direction\":\"FROM_AIRPORT\",\"areaIds\":["
				+ ((areas.length == 0) ? "" : "\"" + String.join("\",\"", areas) + "\"") + "]}";
	}

	private String prices() {
		return """
				[{"vehicleClassId":"%s","active":true,"oneWay":25,"roundTrip":45},
				 {"vehicleClassId":"%s","active":false,"oneWay":40,"roundTrip":null}]""".formatted(this.sedan, this.van);
	}

	@Test
	void aTransferIsSavedAsADraftAndPublishedWhenComplete() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// The editor's settings, without the form-settings permission.
		JsonNode options = JSON.readTree(loggedIn("manager@example.com").get("/api/transfer-products/options").body());
		assertThat(options.get("kinds").toString()).isEqualTo("[\"AIRPORT\",\"CITY_TO_CITY\",\"IN_CITY\",\"GOLF\"]");
		assertThat(options.get("golfCourses").toString()).isEqualTo("[{\"id\":\"" + GOLF + "\",\"name\":\"Royal Golf\"}]");
		assertThat(options.get("formActive").asBoolean()).isFalse();
		assertThat(options.get("airports").get(0).get("code").asString()).isEqualTo("RAK");
		assertThat(options.get("areas").size()).isEqualTo(2);
		assertThat(options.get("defaults").get("minNoticeHours").asInt()).isEqualTo(12);
		assertThat(options.get("defaults").get("extras").get(0).get("name").asString()).isEqualTo("Child seat");
		assertThat(options.get("vehicleClasses").toString()).contains("Test TP Sedan");

		// A draft with an incomplete route and no prices is fine.
		HttpResponse<String> draft = owner.post("/api/transfer-products", body(null, airportRoute(), "[]", "null"));
		assertThat(draft.statusCode()).as(draft.body()).isEqualTo(201);
		JsonNode d = JSON.readTree(draft.body());
		String id = d.get("id").asString();
		assertThat(d.get("type").asString()).isEqualTo("TRANSFER");
		assertThat(d.get("status").asString()).isEqualTo("DRAFT");
		assertThat(d.get("slug").asString()).isEqualTo("marrakech-airport-hotel-transfer");
		assertThat(d.get("rules").get("flightRequired").asBoolean()).isTrue();
		assertThat(d.get("rules").get("minNoticeHours").isNull()).isTrue();
		assertThat(d.get("warnings").toString()).isEqualTo("[\"transfer_form_off\"]");

		// Publish: what is missing.
		HttpResponse<String> early = owner.post("/api/products/" + id + "/activate", "{}");
		assertThat(early.statusCode()).isEqualTo(400);
		assertThat(early.body()).contains("cannot_publish", "images: add a cover photo",
				"route: choose the airport and at least one city", "prices: turn on at least one car class with a price");

		// Completed: route, prices, own rules; then a cover photo and publish.
		HttpResponse<String> full = owner.put("/api/transfer-products/" + id, body(null,
				airportRoute(MARRAKECH, PALMERAIE), prices(),
				"{\"serviceHours\":{\"from\":\"06:00\",\"to\":\"23:00\"},\"minNoticeHours\":null,"
						+ "\"freeCancellation\":{\"hours\":null},\"flightRequired\":false}"));
		assertThat(full.statusCode()).as(full.body()).isEqualTo(200);
		JsonNode f = JSON.readTree(full.body());
		assertThat(f.get("route").get("direction").asString()).isEqualTo("FROM_AIRPORT");
		assertThat(f.get("route").get("areaIds").size()).isEqualTo(2);
		assertThat(f.get("prices").get(1).get("roundTrip").isNull()).isTrue();
		assertThat(f.get("rules").get("serviceHours").get("from").asString()).isEqualTo("06:00");
		assertThat(f.get("rules").get("freeCancellation").get("hours").isNull()).isTrue();
		assertThat(f.get("rules").get("flightRequired").asBoolean()).isFalse();
		assertThat(owner.postFile("/api/products/" + id + "/images", "a.png", PNG).statusCode()).isEqualTo(201);
		HttpResponse<String> published = owner.post("/api/products/" + id + "/activate", "{}");
		assertThat(published.statusCode()).as(published.body()).isEqualTo(200);
		assertThat(JSON.readTree(published.body()).get("status").asString()).isEqualTo("PUBLISHED");

		// The list: type filter, rows have type and the cheapest active one-way price.
		JsonNode list = JSON.readTree(owner.get("/api/products?type=TRANSFER").body());
		assertThat(list.get("totalItems").asLong()).isEqualTo(1);
		assertThat(list.get("items").get(0).get("type").asString()).isEqualTo("TRANSFER");
		assertThat(list.get("items").get(0).get("priceFrom").decimalValue()).isEqualByComparingTo("25");
		assertThat(JSON.readTree(owner.get("/api/products?type=DAY_TRIP").body()).get("totalItems").asLong()).isZero();
		assertThat(owner.get("/api/products?type=BUS").statusCode()).isEqualTo(400);

		// Day-trip calls refuse a transfer, and the other way round.
		assertThat(owner.get("/api/products/" + id).body()).contains("wrong_product_type");
		assertThat(owner.get("/api/products/" + id + "/calendar").statusCode()).isEqualTo(409);
		assertThat(owner.get("/api/transfer-products/" + UUID.randomUUID()).statusCode()).isEqualTo(404);
		// Not on the booking form.
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (gen_random_uuid(), 'brand_test_tp', 'TP', 'https://tp.example', true, now(), now())""");
		try {
			assertThat(client().get("/api/public/form?brand=brand_test_tp&product=" + id).statusCode()).isEqualTo(404);
		}
		finally {
			this.jdbc.update("DELETE FROM brands WHERE public_id = 'brand_test_tp'");
		}

		// The action log, a car class turned off, back to draft, delete.
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'PRODUCT_UPDATED' AND target_id = ?
				  AND new_value -> 'transfer' ->> 'kind' = 'AIRPORT'""", Integer.class, id)).isEqualTo(1);
		this.jdbc.update("UPDATE vehicle_classes SET active = false WHERE id = ?", this.sedan);
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + id).body()).get("missing").toString())
			.isEqualTo("[\"prices[0].vehicleClassId\"]");
		assertThat(JSON.readTree(owner.post("/api/products/" + id + "/deactivate", "{}").body()).get("status").asString())
			.isEqualTo("DRAFT");
		assertThat(owner.post("/api/products/" + id + "/activate", "{}").body())
			.contains("prices[0].vehicleClassId: this car class was removed or is off");
		assertThat(owner.delete("/api/products/" + id).statusCode()).isEqualTo(204);
	}

	@Test
	void theFieldsAreChecked() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/transfer-products", """
				{"status":"LIVE","name":"","kind":"BUS","categoryId":null,"shortDescription":"%s",
				 "prices":[{"vehicleClassId":"%s","oneWay":0},{"vehicleClassId":"%s","oneWay":10.555,"roundTrip":-1},
				           {"vehicleClassId":"%s","oneWay":5}],
				 "rules":{"serviceHours":{"from":"23:00","to":"06:00"},"minNoticeHours":721,
				          "freeCancellation":{"hours":0}}}"""
			.formatted("x".repeat(301), this.sedan, this.van, this.van));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_product", "status: DRAFT or PUBLISHED", "name: 1 to 80 characters",
				"kind: AIRPORT, CITY_TO_CITY, IN_CITY or GOLF", "categoryId: required", "shortDescription: 300 characters at most",
				"prices[0].oneWay: more than 0", "prices[1].oneWay: more than 0", "prices[1].roundTrip: null, or 0 to 100000",
				"prices[2].vehicleClassId: already used", "rules.serviceHours: from and to",
				"rules.minNoticeHours: 0 to 720", "rules.freeCancellation.hours: null (none) or 1 to 168");
		// City to city and in a city: their own route fields, ids from the settings.
		HttpResponse<String> city = owner.post("/api/transfer-products", body(null,
				"{\"fromAreaId\":\"" + MARRAKECH + "\",\"toAreaId\":\"" + MARRAKECH + "\"}", "[]", "null")
			.replace("\"AIRPORT\"", "\"CITY_TO_CITY\""));
		assertThat(city.body()).contains("route.toAreaId: another city than fromAreaId");
		HttpResponse<String> inCity = owner.post("/api/transfer-products", body(null,
				"{\"areaId\":\"" + UUID.randomUUID() + "\",\"airportId\":\"" + AIRPORT + "\"}", "[]", "null")
			.replace("\"AIRPORT\"", "\"IN_CITY\""));
		assertThat(inCity.body()).contains("route.areaId: not in the Transfer settings service area");
		HttpResponse<String> ok = owner.post("/api/transfer-products", body(null,
				"{\"areaId\":\"" + PALMERAIE + "\",\"airportId\":\"" + AIRPORT + "\"}", "[]", "null")
			.replace("\"AIRPORT\"", "\"IN_CITY\""));
		assertThat(ok.statusCode()).as(ok.body()).isEqualTo(201);
		JsonNode route = JSON.readTree(ok.body()).get("route");
		assertThat(route.get("areaId").asString()).isEqualTo(PALMERAIE);
		assertThat(route.get("airportId").isNull()).isTrue();
		// Published on create is checked too (no cover photo yet).
		assertThat(owner.post("/api/transfer-products", body("PUBLISHED", airportRoute(MARRAKECH), prices(), "null"))
			.body()).contains("cannot_publish", "images: add a cover photo");
		// A city turned off: not offered any more, shown as missing on the products that use it.
		this.jdbc.update("UPDATE transfer_settings SET settings = jsonb_set(settings, '{places,serviceArea,1,active}', "
				+ "'false') WHERE id = 1");
		String used = JSON.readTree(ok.body()).get("id").asString();
		JsonNode areas = JSON.readTree(owner.get("/api/transfer-products/options").body()).get("areas");
		assertThat(areas.size()).isEqualTo(1);
		assertThat(areas.get(0).get("name").asString()).isEqualTo("Marrakech");
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + used).body()).get("missing").toString())
			.isEqualTo("[\"route.areaId\"]");
		// A city removed from the settings shows as missing.
		this.jdbc.update("UPDATE transfer_settings SET settings = jsonb_set(settings, '{places,serviceArea}', "
				+ "'[]'::jsonb) WHERE id = 1");
		String id = JSON.readTree(ok.body()).get("id").asString();
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + id).body()).get("missing").toString())
			.isEqualTo("[\"route.areaId\"]");
		// A driver can't use them.
		user("driver@example.com", Role.FLEET);
		assertThat(loggedIn("driver@example.com").get("/api/transfer-products/options").statusCode()).isEqualTo(403);
	}

	private String transfer(String kind, String route, String zones) {
		return """
				{"name":"Zones %s","kind":"%s","categoryId":"%s","route":%s,"prices":%s,"zones":%s,"fixedPrice":%s}"""
			.formatted(kind, kind, this.category, route, prices(), zones, "GOLF".equals(kind) ? "120.5" : "99");
	}

	private static JsonNode zone(Client client, String path, double lat, double lng) throws Exception {
		HttpResponse<String> r = client.post(path, "{\"lat\":" + lat + ",\"lng\":" + lng + "}");
		assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
		return JSON.readTree(r.body());
	}

	@Test
	void golfHasOneFixedPriceAndRingsThatOnlyMarkThePickupArea() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String rings = """
				{"mode":"radius","center":{"lat":31.6295,"lng":-7.9811,"label":" Jemaa el-Fna "},
				 "rings":[{"radiusKm":5,"price":0},{"radiusKm":15}]}""";
		HttpResponse<String> made = owner.post("/api/transfer-products", transfer("GOLF", """
				{"fromAreaId":"%s","golfCourseId":"%s","toAreaId":"%s","airportId":"%s"}"""
			.formatted(MARRAKECH, GOLF, PALMERAIE, AIRPORT), rings));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode g = JSON.readTree(made.body());
		String id = g.get("id").asString();
		// Only the golf route fields are kept.
		assertThat(g.get("route").get("golfCourseId").asString()).isEqualTo(GOLF);
		assertThat(g.get("route").get("fromAreaId").asString()).isEqualTo(MARRAKECH);
		assertThat(g.get("route").get("bothWays").asBoolean()).isTrue();
		assertThat(g.get("route").get("toAreaId").isNull()).isTrue();
		assertThat(g.get("route").get("airportId").isNull()).isTrue();
		// One fixed price; car class prices are not used for golf.
		assertThat(g.get("fixedPrice").decimalValue()).isEqualByComparingTo("120.5");
		assertThat(g.get("prices").size()).isZero();
		assertThat(this.jdbc.queryForObject("SELECT price_from FROM products WHERE id = ?::uuid",
				java.math.BigDecimal.class, g.get("id").asString())).isEqualByComparingTo("120.5");
		JsonNode z = g.get("zones");
		assertThat(z.get("mode").asString()).isEqualTo("radius");
		assertThat(z.get("center").get("label").asString()).isEqualTo("Jemaa el-Fna");
		assertThat(z.get("polygons").isNull()).isTrue();
		assertThat(z.get("rings").get(1).get("id").isNull()).isFalse();
		assertThat(z.get("rings").get(0).get("price").isNull()).isTrue();
		String inner = z.get("rings").get(0).get("id").asString();
		String outer = z.get("rings").get(1).get("id").asString();

		// The smallest ring that reaches the point; outside the last one = not served.
		String path = "/api/transfer-products/" + id + "/zone";
		JsonNode near = zone(owner, path, 31.6495, -7.9811);
		assertThat(near.get("served").asBoolean()).isTrue();
		assertThat(near.get("zone").get("id").asString()).isEqualTo(inner);
		assertThat(near.get("zone").get("price").decimalValue()).isEqualByComparingTo("0");
		JsonNode mid = zone(owner, path, 31.7195, -7.9811);
		assertThat(mid.get("zone").get("id").asString()).isEqualTo(outer);
		assertThat(mid.get("zone").get("radiusKm").decimalValue()).isEqualByComparingTo("15");
		assertThat(mid.get("zone").get("price").decimalValue()).isEqualByComparingTo("0");
		JsonNode far = zone(owner, path, 32.2, -7.9811);
		assertThat(far.get("served").asBoolean()).isFalse();
		assertThat(far.get("zone").isNull()).isTrue();

		// Ids are kept on the next save; drawn zones are refused for golf.
		HttpResponse<String> again = owner.put("/api/transfer-products/" + id, transfer("GOLF", """
				{"fromAreaId":"%s","golfCourseId":"%s"}""".formatted(MARRAKECH, GOLF), JSON.writeValueAsString(z)));
		assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
		assertThat(JSON.readTree(again.body()).get("zones").get("rings").get(0).get("id").asString()).isEqualTo(inner);
		HttpResponse<String> wrong = owner.put("/api/transfer-products/" + id, transfer("GOLF", "null", """
				{"mode":"drawn","polygons":[]}"""));
		assertThat(wrong.statusCode()).isEqualTo(400);
		assertThat(wrong.body()).contains(
				"zones.mode: radius for CITY_TO_CITY and GOLF, drawn for AIRPORT and IN_CITY");
		HttpResponse<String> badRings = owner.post("/api/transfer-products", transfer("CITY_TO_CITY", "null", """
				{"mode":"radius","center":{"lat":95,"lng":-8},
				 "rings":[{"radiusKm":10,"price":-1},{"radiusKm":10},{"radiusKm":301}]}"""));
		assertThat(badRings.statusCode()).isEqualTo(400);
		assertThat(badRings.body()).contains("zones.center.lat: -90 to 90",
				"zones.rings[0].price: 0 to 100000 EUR, 2 decimals at most",
				"zones.rings[1].radiusKm: must be bigger than the ring before",
				"zones.rings[2].radiusKm: more than 0 and 300 km at most, 1 decimal at most");
		assertThat(owner.post("/api/transfer-products", transfer("GOLF", """
				{"fromAreaId":"%s","golfCourseId":"%s"}""".formatted(MARRAKECH, MARRAKECH), """
				{"mode":"radius","center":{"lat":31.6,"lng":-8},"rings":[{"radiusKm":5,"price":10}]}""")).body())
			.contains("route.golfCourseId: not in Transfer settings",
					"zones.rings[0].price: golf rings have no price (leave it out)");
		assertThat(owner.post("/api/transfer-products", transfer("GOLF", "null", "null").replace("120.5", "0"))
			.body()).contains("fixedPrice: more than 0, at most 100000, 2 decimals");

		// Publish needs both places; a golf course turned off shows as missing.
		HttpResponse<String> half = owner.post("/api/transfer-products", transfer("GOLF", """
				{"fromAreaId":"%s"}""".formatted(MARRAKECH), "null").replace("120.5", "null"));
		String halfId = JSON.readTree(half.body()).get("id").asString();
		assertThat(owner.postFile("/api/products/" + halfId + "/images", "a.png", PNG).statusCode()).isEqualTo(201);
		assertThat(owner.post("/api/products/" + halfId + "/activate", "{}").body())
			.contains("route: choose the city and the golf course", "fixedPrice: set the golf price")
			.doesNotContain("prices: turn on");
		this.jdbc.update("UPDATE transfer_settings SET settings = jsonb_set(settings, '{places,golfCourses,0,active}', "
				+ "'false') WHERE id = 1");
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + id).body()).get("missing").toString())
			.isEqualTo("[\"route.golfCourseId\"]");
		assertThat(JSON.readTree(owner.get("/api/transfer-products/options").body()).get("golfCourses").size())
			.isZero();
		// The database refuses an unknown kind.
		assertThatThrownBy(() -> this.jdbc.update(
				"UPDATE products SET transfer = jsonb_set(transfer, '{kind}', '\"BUS\"') WHERE id = ?::uuid", id))
			.hasMessageContaining("products_transfer_kind_check");
	}

	@Test
	void airportsUseDrawnZonesAndTheFirstOneWins() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// The public zone check needs the transfer form on (form-off, 2026-12-30); clean() restores it.
		this.jdbc.update("UPDATE booking_forms SET active = TRUE WHERE key = 'transfer'");
		String drawn = """
				{"mode":"drawn","polygons":[
				 {"name":"Medina","price":0,"points":[{"lat":31.60,"lng":-8.02},{"lat":31.64,"lng":-8.02},
				   {"lat":31.64,"lng":-7.97},{"lat":31.60,"lng":-7.97}]},
				 {"name":"Palmeraie","price":15.5,"points":[{"lat":31.62,"lng":-8.00},{"lat":31.68,"lng":-8.00},
				   {"lat":31.68,"lng":-7.93},{"lat":31.62,"lng":-7.93}]}]}""";
		HttpResponse<String> made = owner.post("/api/transfer-products",
				transfer("AIRPORT", airportRoute(MARRAKECH), drawn));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String id = p.get("id").asString();
		String slug = p.get("slug").asString();
		JsonNode polygons = p.get("zones").get("polygons");
		assertThat(polygons.get(0).get("points").size()).isEqualTo(4);
		assertThat(p.get("zones").get("rings").isNull()).isTrue();
		// fixedPrice is for golf only.
		assertThat(p.get("fixedPrice").isNull()).isTrue();
		String medina = polygons.get(0).get("id").asString();
		String palmeraie = polygons.get(1).get("id").asString();

		String path = "/api/transfer-products/" + id + "/zone";
		// In both: the first in the owner's order.
		JsonNode both = zone(owner, path, 31.63, -7.99);
		assertThat(both.get("zone").get("id").asString()).isEqualTo(medina);
		assertThat(both.get("zone").get("name").asString()).isEqualTo("Medina");
		assertThat(both.get("zone").get("radiusKm").isNull()).isTrue();
		JsonNode second = zone(owner, path, 31.66, -7.95);
		assertThat(second.get("zone").get("id").asString()).isEqualTo(palmeraie);
		assertThat(second.get("zone").get("price").decimalValue()).isEqualByComparingTo("15.5");
		assertThat(zone(owner, path, 31.70, -7.95).get("served").asBoolean()).isFalse();
		HttpResponse<String> badPoint = owner.post(path, "{\"lat\":91,\"lng\":null}");
		assertThat(badPoint.statusCode()).isEqualTo(400);
		assertThat(badPoint.body()).contains("invalid_request", "lat: -90 to 90", "lng: -180 to 180");

		// The checks.
		HttpResponse<String> bad = owner.post("/api/transfer-products", transfer("IN_CITY", "null", """
				{"mode":"drawn","polygons":[{"name":"A","points":[{"lat":31.6,"lng":-8.0},{"lat":31.7,"lng":-8.0}]},
				 {"name":" a ","price":1.234,"points":[{"lat":31.6,"lng":-8.0},{"lat":31.7,"lng":-8.0},
				   {"lat":31.7,"lng":181}]},{"name":"","points":null}]}"""));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("zones.polygons[0].points: 3 to 100 points",
				"zones.polygons[1].name: already used", "zones.polygons[1].price: 0 to 100000 EUR, 2 decimals at most",
				"zones.polygons[1].points[2].lng: -180 to 180", "zones.polygons[2].name: 1 to 80 characters",
				"zones.polygons[2].points: 3 to 100 points");
		assertThat(owner.post("/api/transfer-products", transfer("AIRPORT", "null", """
				{"mode":"radius","center":{"lat":31.6,"lng":-8},"rings":[{"radiusKm":5}]}""")).body())
			.contains("zones.mode: radius for CITY_TO_CITY and GOLF");

		// Public: published transfers only.
		String publicPath = "/api/public/transfer/products/" + slug + "/zone";
		assertThat(client().post(publicPath, "{\"lat\":31.63,\"lng\":-7.99}").statusCode()).isEqualTo(404);
		assertThat(owner.postFile("/api/products/" + id + "/images", "a.png", PNG).statusCode()).isEqualTo(201);
		HttpResponse<String> published = owner.post("/api/products/" + id + "/activate", "{}");
		assertThat(published.statusCode()).as(published.body()).isEqualTo(200);
		JsonNode pub = zone(client(), publicPath, 31.66, -7.95);
		assertThat(pub.get("zone").get("name").asString()).isEqualTo("Palmeraie");
		assertThat(client().post("/api/public/transfer/products/nope/zone", "{\"lat\":1,\"lng\":1}").statusCode())
			.isEqualTo(404);

		// No zones: served everywhere.
		HttpResponse<String> none = owner.post("/api/transfer-products", transfer("IN_CITY", "null", "null"));
		JsonNode free = zone(owner, "/api/transfer-products/" + JSON.readTree(none.body()).get("id").asString() + "/zone",
				0, 0);
		assertThat(free.get("served").asBoolean()).isTrue();
		assertThat(free.get("zone").isNull()).isTrue();
	}

	@Test
	void thePhotoCanBeLeftOffTheForm() throws Exception {
		// Owner, 2026-12-30: show the cover photo on the transfer form or not; the photos stay (websites later).
		Client owner = loggedIn("owner@example.com");
		String body = transfer("IN_CITY", "null", "null");
		java.util.function.Function<String, String> with = (more) -> body.substring(0, body.lastIndexOf('}')) + more
				+ "}";
		HttpResponse<String> made = owner.post("/api/transfer-products", body);
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		String id = JSON.readTree(made.body()).get("id").asString();
		assertThat(JSON.readTree(made.body()).get("showPhotoOnForm").asBoolean()).isTrue();
		this.jdbc.update("""
				INSERT INTO product_images (id, product_id, position, content_type, size_bytes, storage_key, created_at)
				VALUES (gen_random_uuid(), ?::uuid, 0, 'image/png', 1, 'test/cover.png', now())""", id);
		JsonNode off = JSON.readTree(owner.put("/api/transfer-products/" + id, with.apply(",\"showPhotoOnForm\":false"))
			.body());
		assertThat(off.get("showPhotoOnForm").asBoolean()).isFalse();
		// The hub still gets the photo.
		assertThat(off.get("images")).hasSize(1);
		// Left out = kept; true turns it back on; not a boolean = refused.
		assertThat(JSON.readTree(owner.put("/api/transfer-products/" + id, body).body()).get("showPhotoOnForm")
			.asBoolean()).isFalse();
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + id).body()).get("showPhotoOnForm").asBoolean())
			.isFalse();
		assertThat(JSON.readTree(owner.put("/api/transfer-products/" + id, with.apply(",\"showPhotoOnForm\":true"))
			.body()).get("showPhotoOnForm").asBoolean()).isTrue();
		assertThat(owner.put("/api/transfer-products/" + id, with.apply(",\"showPhotoOnForm\":\"maybe\"")).statusCode())
			.isEqualTo(400);
		// Stored before (no field): true.
		this.jdbc.update("UPDATE products SET transfer = transfer - 'showPhotoOnForm' WHERE id = ?::uuid", id);
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + id).body()).get("showPhotoOnForm").asBoolean())
			.isTrue();
	}

	@Test
	void eachTransferHasItsOwnInfoBox() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String body = transfer("IN_CITY", "null", "null");
		HttpResponse<String> made = owner.post("/api/transfer-products",
				body.substring(0, body.lastIndexOf('}')) + ",\"infoBox\":\"  Meet your driver at the riad door.  \"}");
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		assertThat(p.get("infoBox").asString()).isEqualTo("Meet your driver at the riad door.");
		String id = p.get("id").asString();
		assertThat(JSON.readTree(owner.get("/api/transfer-products/" + id).body()).get("infoBox").asString())
			.isEqualTo("Meet your driver at the riad door.");
		// Blank = none; too long = refused.
		JsonNode blank = JSON.readTree(owner.put("/api/transfer-products/" + id,
				body.substring(0, body.lastIndexOf('}')) + ",\"infoBox\":\"   \"}").body());
		assertThat(blank.get("infoBox").isNull()).isTrue();
		HttpResponse<String> tooLong = owner.post("/api/transfer-products",
				body.substring(0, body.lastIndexOf('}')) + ",\"infoBox\":\"" + "x".repeat(1001) + "\"}");
		assertThat(tooLong.statusCode()).isEqualTo(400);
		assertThat(tooLong.body()).contains("infoBox: 1000 characters at most");
	}

}
