package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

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

	private String original;

	private UUID category;

	private UUID sedan;

	private UUID van;

	@BeforeEach
	void setUp() {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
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
				   "golfCourses":[],
				   "serviceArea":[{"id":"%s","name":"Marrakech","lat":31.65,"lng":-8.0,"radiusKm":40},
				                  {"id":"%s","name":"Palmeraie","lat":31.67,"lng":-7.98,"radiusKm":10}],
				   "inCityMaxKm":10},
				 "prices":[],
				 "night":{"enabled":true,"from":"22:00","to":"06:00","type":"percent","value":20},
				 "extras":[{"id":"7a000000-0000-4000-8000-0000000000c1","name":"Child seat","price":5,"maxQuantity":3,
				   "active":true}],
				 "rules":{"flightRequiredForAirportPickup":true,"freeCancellationHours":24},
				 "texts":{"trustLine":"","intro":"","infoBox":"","thankYou":"Thanks","termsLegalPageId":null}}"""
			.formatted(formActive, AIRPORT, MARRAKECH, PALMERAIE));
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
		assertThat(options.get("kinds").toString()).isEqualTo("[\"AIRPORT\",\"CITY_TO_CITY\",\"IN_CITY\"]");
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
				"kind: AIRPORT, CITY_TO_CITY or IN_CITY", "categoryId: required", "shortDescription: 300 characters at most",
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

}
