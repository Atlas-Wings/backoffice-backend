package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.FakeRouteClient;
import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.routing.Polyline;
import ma.atlaswings.backoffice.routing.RouteClient.Point;
import ma.atlaswings.backoffice.routing.RoutingService;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Option privacy, product accessibility and option itinerary (road route with OSRM faked). */
class PrivacyAccessibilityItineraryIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testpai01";

	private static final String STOPS = """
			[{"name":"Marrakech","lat":31.6295,"lng":-7.9811,"activity":"Pickup","admission":null},
			 {"name":"Ourika Valley","lat":31.33,"lng":-7.78,"activity":"Visit a Berber house, tea and bread",
			  "durationMinutes":45,"admission":"included"},
			 {"name":"Setti Fatma","lat":31.22,"lng":-7.68,"durationMinutes":90,"admission":"free"}]""";

	@Autowired
	private FakeRouteClient router;

	@Autowired
	private RoutingService routing;

	@Autowired
	private PublicFormController form;

	private String categoryId;

	@BeforeEach
	void setUp() {
		clean();
		this.router.reset();
		this.routing.clearCache();
		this.form.clearLimits();
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Tours', 1, true, NULL, now(), now())""", category);
		this.categoryId = category.toString();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Pai Tours', 'https://pai-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	// ---------------------------------------------------------------- privacy

	@Test
	void privacyIsRequiredShownOnTheFormAndCopiedOnBookings() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> missing = owner.post("/api/products", product(option(null, null), null));
		assertError(missing, 400, "invalid_product");
		assertThat(missing.body()).contains("options[0].privacy: private, shared or both");
		assertThat(owner.post("/api/products", product(option("\"secret\"", null), null)).body())
			.contains("options[0].privacy: private, shared or both");

		JsonNode created = created(owner.post("/api/products", product(option("\"private\"", null), null)));
		String id = created.get("id").asString();
		String optionId = created.get("options").get(0).get("id").asString();
		assertThat(created.get("options").get(0).get("privacy").asString()).isEqualTo("private");
		JsonNode publicOption = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options")
			.get(0);
		assertThat(publicOption.get("privacy").asString()).isEqualTo("private");

		// The booking keeps the privacy it had when booked.
		JsonNode booking = created(owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":1},
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(id, optionId,
				LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(5))));
		assertThat(booking.get("optionPrivacy").asString()).isEqualTo("private");
		this.jdbc.update("UPDATE products SET options = jsonb_set(options, '{0,privacy}', '\"both\"')");
		assertThat(ok(owner.get("/api/bookings/" + booking.get("id").asString())).get("optionPrivacy").asString())
			.isEqualTo("private");

		// V38: an option without the key gets null; the product reads null, and saving it again needs a value.
		this.jdbc.update("UPDATE products SET options = (SELECT jsonb_agg(o - 'privacy') FROM jsonb_array_elements(options) o)");
		this.jdbc.execute(sql("V38__option_privacy.sql").replaceAll("(?s)ALTER TABLE.*", ""));
		assertThat(this.jdbc.queryForObject("SELECT options -> 0 ? 'privacy' FROM products", Boolean.class)).isTrue();
		assertThat(ok(owner.get("/api/products/" + id)).get("options").get(0).get("privacy").isNull()).isTrue();
		assertThat(owner.put("/api/products/" + id, product(option(null, null), null)).body())
			.contains("options[0].privacy: private, shared or both");
	}

	// ---------------------------------------------------------------- accessibility

	@Test
	void accessibilityIsOptionalCheckedKeptAndPublic() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode plain = created(owner.post("/api/products", product(option("\"shared\"", null), null)));
		assertThat(plain.get("accessibility").toString()).isEqualTo("{\"wheelchair\":null,\"allSurfacesAccessible\":null,"
				+ "\"stroller\":null,\"serviceAnimals\":null,\"notSuitableFor\":{\"babiesUnderAge\":null,"
				+ "\"backProblems\":false,\"pregnant\":false,\"heartProblems\":false},\"difficulty\":null}");
		String id = plain.get("id").asString();

		HttpResponse<String> bad = owner.put("/api/products/" + id, product(option("\"shared\"", null), """
				{"wheelchair":false,"allSurfacesAccessible":true,"notSuitableFor":{"babiesUnderAge":18},
				 "difficulty":"extreme"}"""));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("accessibility.allSurfacesAccessible: only when wheelchair accessible",
				"accessibility.notSuitableFor.babiesUnderAge: 0 to 17",
				"accessibility.difficulty: easy, moderate or challenging");

		JsonNode saved = ok(owner.put("/api/products/" + id, product(option("\"shared\"", null), """
				{"wheelchair":true,"allSurfacesAccessible":false,"stroller":true,"serviceAnimals":null,
				 "notSuitableFor":{"babiesUnderAge":2,"backProblems":true,"pregnant":true,"heartProblems":null},
				 "difficulty":"moderate"}""")));
		assertThat(saved.get("accessibility").toString()).isEqualTo("{\"wheelchair\":true,\"allSurfacesAccessible\":false,"
				+ "\"stroller\":true,\"serviceAnimals\":null,\"notSuitableFor\":{\"babiesUnderAge\":2,"
				+ "\"backProblems\":true,\"pregnant\":true,\"heartProblems\":false},\"difficulty\":\"moderate\"}");
		// Left out on edit: unchanged.
		JsonNode kept = ok(owner.put("/api/products/" + id, product(option("\"shared\"", null), null)));
		assertThat(kept.get("accessibility")).isEqualTo(saved.get("accessibility"));
		JsonNode publicBlock = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("accessibility");
		assertThat(publicBlock).isEqualTo(saved.get("accessibility"));
	}

	// ---------------------------------------------------------------- itinerary

	@Test
	void theRoadRouteIsMadeAtSaveOnlyWhenTheStopsMove() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode created = created(owner.post("/api/products", product(option("\"shared\"", STOPS.replace(
				"\"name\":\"Marrakech\"", "\"name\":\" Marrakech \"")), null)));
		String id = created.get("id").asString();
		String optionId = created.get("options").get(0).get("id").asString();
		JsonNode itinerary = created.get("options").get(0).get("itinerary");
		assertThat(itinerary.get("stops")).hasSize(3);
		assertThat(itinerary.get("stops").get(0).get("name").asString()).isEqualTo("Marrakech");
		assertThat(itinerary.get("stops").get(1).get("id").isNull()).isFalse();
		assertThat(itinerary.get("stops").get(1).get("admission").asString()).isEqualTo("included");
		JsonNode route = itinerary.get("route");
		assertThat(route.get("source").asString()).isEqualTo("osrm");
		assertThat(Polyline.decode(route.get("geometry").asString())).hasSize(5); // 3 stops + 2 midpoints
		assertThat(route.get("distanceKm").decimalValue()).isPositive();
		assertThat(route.get("durationMinutes").asInt()).isPositive();
		assertThat(this.router.calls).hasSize(1);
		assertThat(this.router.calls.get(0).get(1)).isEqualTo(new Point(31.33, -7.78));

		// Same points, other texts (and a route sent by the client): no new call, the stored route stays.
		String sameStops = STOPS.replace("Visit a Berber house", "Visit a house");
		JsonNode same = ok(owner.put("/api/products/" + id, product(option("\"shared\"", sameStops).replace(
				"\"itinerary\":{", "\"itinerary\":{\"route\":{\"geometry\":\"x\",\"source\":\"osrm\"},"), null)));
		assertThat(this.router.calls).hasSize(1);
		assertThat(same.get("options").get(0).get("itinerary").get("route")).isEqualTo(route);

		// A stop moves: a new route. OSRM down: straight lines, no duration, saved anyway.
		this.router.down = true;
		JsonNode moved = ok(owner.put("/api/products/" + id,
				product(option("\"shared\"", STOPS.replace("31.22", "31.20")), null)));
		JsonNode straight = moved.get("options").get(0).get("itinerary").get("route");
		assertThat(straight.get("source").asString()).isEqualTo("straight");
		assertThat(straight.get("durationMinutes").isNull()).isTrue();
		assertThat(Polyline.decode(straight.get("geometry").asString())).hasSize(3);
		assertThat(straight.get("distanceKm").decimalValue()).isGreaterThan(java.math.BigDecimal.TEN);

		// Retry: OSRM is back. (A save without option ids gives the option a new id.)
		this.router.down = false;
		String currentOption = moved.get("options").get(0).get("id").asString();
		assertThat(currentOption).isNotEqualTo(optionId);
		JsonNode retried = ok(owner.post("/api/products/" + id + "/options/" + currentOption + "/itinerary/route",
				"{}"));
		assertThat(retried.get("route").get("source").asString()).isEqualTo("osrm");
		assertThat(ok(owner.get("/api/products/" + id)).get("options").get(0).get("itinerary").get("route")
			.get("source").asString()).isEqualTo("osrm");
		assertError(owner.post("/api/products/" + id + "/options/" + UUID.randomUUID() + "/itinerary/route", "{}"),
				404, "option_not_found");

		// The public form reads the stored route (no router call).
		int calls = this.router.calls.size();
		JsonNode publicItinerary = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id))
			.get("product").get("options").get(0).get("itinerary");
		assertThat(publicItinerary.get("route").get("source").asString()).isEqualTo("osrm");
		assertThat(publicItinerary.get("stops")).hasSize(3);
		assertThat(this.router.calls).hasSize(calls);

		// One stop: no route.
		JsonNode one = ok(owner.put("/api/products/" + id, product(option("\"shared\"",
				"[{\"name\":\"Marrakech\",\"lat\":31.6,\"lng\":-7.9}]"), null)));
		assertThat(one.get("options").get(0).get("itinerary").get("route").isNull()).isTrue();
	}

	@Autowired
	private ma.atlaswings.backoffice.routing.ItineraryRepair repair;

	@Test
	void straightRoutesAreRepairedInTheBackground() throws Exception {
		// Owner, 2026-12-31 (real roads): saved while OSRM was down (straight lines, tried twice) ...
		Client owner = loggedIn("owner@example.com");
		this.router.down = true;
		JsonNode created = created(owner.post("/api/products", product(option("\"shared\"", STOPS), null)));
		String id = created.get("id").asString();
		assertThat(created.get("options").get(0).get("itinerary").get("route").get("source").asString())
			.isEqualTo("straight");
		assertThat(this.router.calls).hasSize(2);
		// ... the repair finds it and saves the road once OSRM answers; good routes are left alone.
		this.router.down = false;
		assertThat(this.repair.repair(10, 0)).isEqualTo(1);
		JsonNode route = ok(owner.get("/api/products/" + id)).get("options").get(0).get("itinerary").get("route");
		assertThat(route.get("source").asString()).isEqualTo("osrm");
		assertThat(Polyline.decode(route.get("geometry").asString())).hasSize(5);
		assertThat(this.repair.repair(10, 0)).isZero();
		// A save with the same stops keeps a road, but asks again for a straight one.
		this.router.down = true;
		this.jdbc.update("UPDATE products SET options = jsonb_set(options, '{0,itinerary,route,source}', '\"straight\"')"
				+ " WHERE id = ?::uuid", id);
		this.router.down = false;
		JsonNode saved = ok(owner.put("/api/products/" + id, product(option("\"shared\"", STOPS), null)));
		assertThat(saved.get("options").get(0).get("itinerary").get("route").get("source").asString())
			.isEqualTo("osrm");
	}

	@Test
	void badStopsGiveReasonsWithTheirPath() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/products", product(option("\"shared\"", """
				[{"name":"","lat":91,"lng":-7.9,"activity":"%s","durationMinutes":1441,"admission":"maybe"}]"""
			.formatted("a".repeat(1001))), null));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("options[0].itinerary.stops[0].name: 1 to 80 characters",
				"options[0].itinerary.stops[0].lat: -90 to 90",
				"options[0].itinerary.stops[0].activity: 1000 characters at most",
				"options[0].itinerary.stops[0].durationMinutes: 0 to 1440",
				"options[0].itinerary.stops[0].admission: included, free, notIncluded or null");
		StringBuilder many = new StringBuilder("[");
		for (int i = 0; i < 26; i++) {
			many.append((i > 0) ? "," : "").append("{\"name\":\"S").append(i).append("\",\"lat\":31,\"lng\":-7}");
		}
		assertThat(owner.post("/api/products", product(option("\"shared\"", many + "]"), null)).body())
			.contains("options[0].itinerary.stops: 25 stops at most");
		assertThat(this.router.calls).isEmpty();
	}

	@Test
	void previewIsCachedAndChecked() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String points = "{\"points\":[{\"lat\":31.6295,\"lng\":-7.9811},{\"lat\":31.33,\"lng\":-7.78}]}";
		JsonNode first = ok(owner.post("/api/routing/preview", points));
		assertThat(first.get("source").asString()).isEqualTo("osrm");
		JsonNode second = ok(owner.post("/api/routing/preview", points));
		assertThat(second).isEqualTo(first);
		assertThat(this.router.calls).hasSize(1);
		// A straight result is not cached: the next try asks OSRM again.
		this.router.down = true;
		String other = "{\"points\":[{\"lat\":31.6,\"lng\":-7.9},{\"lat\":31.2,\"lng\":-7.6}]}";
		assertThat(ok(owner.post("/api/routing/preview", other)).get("source").asString()).isEqualTo("straight");
		this.router.down = false;
		assertThat(ok(owner.post("/api/routing/preview", other)).get("source").asString()).isEqualTo("osrm");
		HttpResponse<String> bad = owner.post("/api/routing/preview", "{\"points\":[{\"lat\":31.6,\"lng\":-7.9}]}");
		assertError(bad, 400, "invalid_points");
		assertThat(bad.body()).contains("points: 2 to 25 points");
		assertThat(owner.post("/api/routing/preview", "{\"points\":[{\"lat\":91,\"lng\":0},{\"lat\":1,\"lng\":0}]}")
			.body()).contains("points[0]: lat -90 to 90 and lng -180 to 180");
		user("manager@example.com", Role.MANAGER);
		assertThat(loggedIn("manager@example.com").post("/api/routing/preview", points).statusCode()).isEqualTo(200);
		assertThat(client().post("/api/routing/preview", points).statusCode()).isIn(401, 403);
	}

	@Test
	void theV40MigrationGivesOldOptionsAnEmptyItinerary() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/products", product(option("\"shared\"", STOPS), null))).get("id")
			.asString();
		this.jdbc.update("UPDATE products SET options = (SELECT jsonb_agg(o - 'itinerary') FROM jsonb_array_elements(options) o)");
		assertThat(ok(owner.get("/api/products/" + id)).get("options").get(0).get("itinerary").toString())
			.isEqualTo("{\"stops\":[],\"route\":null}");
		this.jdbc.execute(sql("V40__option_itinerary.sql"));
		assertThat(this.jdbc.queryForObject("SELECT options -> 0 -> 'itinerary' FROM products", String.class))
			.isEqualTo("{\"route\": null, \"stops\": []}");
	}

	// ---------------------------------------------------------------- helpers

	/** @param privacy JSON value or null (left out); @param stops JSON list or null (no itinerary) */
	private static String option(String privacy, String stops) {
		return """
				{"name":"Group tour",%s"startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":20}%s}""".formatted(
				(privacy != null) ? "\"tier\":\"CLASSIC\",\"privacy\":" + privacy + "," : "",
				(stops != null) ? ",\"itinerary\":{\"stops\":" + stops + "}" : "");
	}

	/** @param accessibility JSON object or null (left out) */
	private String product(String option, String accessibility) {
		return """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[%s]%s}""".formatted(this.categoryId, option,
				(accessibility != null) ? ",\"accessibility\":" + accessibility : "");
	}

	private static String sql(String file) throws Exception {
		return Files.readString(Path.of("src/main/resources/db/migration/" + file));
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
