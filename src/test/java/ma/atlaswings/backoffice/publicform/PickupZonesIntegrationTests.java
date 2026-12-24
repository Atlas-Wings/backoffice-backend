package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pickup zones per option (design/pickup-zones): the product editor shape, the public form, the
 * zone check on a booking (form and back office) and the copy kept on the booking.
 */
class PickupZonesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testzone1";

	@Autowired
	private PublicFormController controller;

	private LocalDate day;

	private String categoryId;

	private String productId;

	/** Places: Medina (free), Airport (50). */
	private String placesOption;

	/** Radius from 31.63, -8.0: 5 km free, 8 km 100. */
	private String radiusOption;

	/** No pickup zones. */
	private String plainOption;

	private String medinaId;

	private String airportId;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.controller.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(7);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Zone Tours', 'https://zone-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Tours', 1, true, NULL, now(), now())""", category);
		this.categoryId = category.toString();
		user("owner@example.com", Role.OWNER);
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", product(OPTIONS)));
		this.productId = product.get("id").asString();
		this.placesOption = product.get("options").get(0).get("id").asString();
		this.radiusOption = product.get("options").get(1).get("id").asString();
		this.plainOption = product.get("options").get(2).get("id").asString();
		JsonNode places = product.get("options").get(0).get("pickup").get("places");
		this.medinaId = places.get(0).get("id").asString();
		this.airportId = places.get(1).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void theProductKeepsEachOptionsZonesAndTheOldPickupPassesThrough() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = ok(owner.get("/api/products/" + this.productId));
		JsonNode places = product.get("options").get(0).get("pickup");
		assertThat(places.get("mode").asString()).isEqualTo("places");
		assertThat(places.get("note").asString()).isEqualTo("We wait at the gate");
		assertThat(places.get("places")).hasSize(2);
		assertThat(places.get("places").get(0).get("name").asString()).isEqualTo("Medina");
		assertThat(places.get("places").get(0).get("price").isNull()).isTrue();
		assertThat(places.get("places").get(1).get("price").decimalValue()).isEqualByComparingTo("50");
		assertThat(places.get("center").isNull()).isTrue();
		assertThat(places.get("rings")).isEmpty();
		JsonNode radius = product.get("options").get(1).get("pickup");
		assertThat(radius.get("mode").asString()).isEqualTo("radius");
		assertThat(radius.get("center").get("label").asString()).isEqualTo("Hotel X");
		assertThat(radius.get("rings").get(0).get("radiusKm").decimalValue()).isEqualByComparingTo("5");
		assertThat(radius.get("rings").get(1).get("id").isNull()).isFalse();
		assertThat(radius.get("places")).isEmpty();
		// Mode none: what was sent with it is dropped.
		JsonNode none = product.get("options").get(2).get("pickup");
		assertThat(none.get("mode").asString()).isEqualTo("none");
		assertThat(none.get("places")).isEmpty();
		assertThat(none.get("center").isNull()).isTrue();
		// The old product-level pickup is unchanged.
		assertThat(product.get("pickup").get("available").asBoolean()).isTrue();
		assertThat(product.get("pickup").get("note").asString()).isEqualTo("Old note");

		// Saving again with the same ids keeps them.
		String again = product(OPTIONS.replace("\"name\":\"Medina\"",
				"\"id\":\"" + this.medinaId + "\",\"name\":\"Medina\""));
		JsonNode saved = ok(owner.put("/api/products/" + this.productId, again));
		assertThat(saved.get("options").get(0).get("pickup").get("places").get(0).get("id").asString())
			.isEqualTo(this.medinaId);

		// An option stored before V31 (no "pickup" key) reads as mode none.
		this.jdbc.update("UPDATE products SET options = jsonb_build_array((options -> 0) - 'pickup')");
		JsonNode old = ok(owner.get("/api/products/" + this.productId));
		assertThat(old.get("options").get(0).get("pickup").get("mode").asString()).isEqualTo("none");
	}

	@Test
	void badZonesGiveReasonsWithTheirPath() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/products", product("""
				[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "pickup":{"mode":"radius","center":{"lat":31.63,"lng":-8.0},
				            "rings":[{"radiusKm":5},{"radiusKm":5},{"radiusKm":0},{"radiusKm":8,"price":10.555}]}},
				 {"name":"Private","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "pickup":{"mode":"places","places":[{"name":"","lat":100,"lng":-8.0}]}}]"""));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("options[0].pickup.rings[1].radiusKm: must be bigger than the ring before",
				"options[0].pickup.rings[2].radiusKm: more than 0 and 300 km at most, 1 decimal at most",
				"options[0].pickup.rings[3].price: 0 to 1000000 EUR, 2 decimals at most",
				"options[1].pickup.places[0].name: 1 to 80 characters", "options[1].pickup.places[0].lat: -90 to 90");
	}

	@Test
	void thePublicFormShowsTheZonesAndChecksThePickupPoint() throws Exception {
		Client visitor = client();
		JsonNode form = ok(visitor.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId));
		JsonNode options = form.get("product").get("options");
		assertThat(options.get(0).get("pickup").get("places").get(1).get("name").asString()).isEqualTo("Airport");
		assertThat(options.get(1).get("pickup").get("rings")).hasSize(2);
		assertThat(options.get(2).get("pickup").get("mode").asString()).isEqualTo("none");

		// Places: the place price is added to the total and copied on the booking.
		String airport = reference(visitor.post("/api/public/requests", request(this.placesOption,
				"{\"placeId\":\"" + this.airportId + "\",\"address\":\"Terminal 1\"}")));
		JsonNode booking = booking(airport);
		assertThat(booking.get("total").decimalValue()).isEqualByComparingTo("90"); // 2 x 20 + 50
		assertThat(booking.get("price").get("pickupPrice").decimalValue()).isEqualByComparingTo("50");
		assertThat(booking.get("pickupAddress").asString()).isEqualTo("Terminal 1");
		JsonNode zone = booking.get("pickupZone");
		assertThat(zone.get("mode").asString()).isEqualTo("places");
		assertThat(zone.get("zone").asString()).isEqualTo("Airport");
		assertThat(zone.get("placeId").asString()).isEqualTo(this.airportId);
		assertThat(zone.get("lat").asDouble()).isEqualTo(31.6069);
		assertThat(booking.get("cardText").asString()).contains("Pickup zone: Airport (50.00 EUR)");

		// Radius: 6.7 km from the center → ring 2 (8 km, 100).
		JsonNode ring2 = booking(reference(visitor.post("/api/public/requests",
				request(this.radiusOption, "{\"lat\":31.69,\"lng\":-8.0}"))));
		assertThat(ring2.get("total").decimalValue()).isEqualByComparingTo("140");
		assertThat(ring2.get("pickupZone").get("ringKm").decimalValue()).isEqualByComparingTo("8");
		assertThat(ring2.get("pickupZone").get("lat").asDouble()).isEqualTo(31.69);
		// 3.3 km → ring 1, free.
		JsonNode ring1 = booking(reference(visitor.post("/api/public/requests",
				request(this.radiusOption, "{\"lat\":31.66,\"lng\":-8.0}"))));
		assertThat(ring1.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(ring1.get("pickupZone").get("price").decimalValue()).isEqualByComparingTo("0");
		assertThat(ring1.get("cardText").asString()).contains("Pickup zone: within 5.0 km (free)");

		// 11 km → outside every ring: nothing saved.
		int before = this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class);
		HttpResponse<String> outside = visitor.post("/api/public/requests",
				request(this.radiusOption, "{\"lat\":31.73,\"lng\":-8.0}"));
		assertError(outside, 400, "pickup_out_of_zone");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isEqualTo(before);

		// Left out, unknown place, bad point.
		assertThat(reasons(visitor.post("/api/public/requests", request(this.radiusOption, null))).get("pickup")
			.asString()).isEqualTo("required");
		assertThat(reasons(visitor.post("/api/public/requests",
				request(this.placesOption, "{\"placeId\":\"" + UUID.randomUUID() + "\"}"))).get("pickup").asString())
			.isEqualTo("invalid");
		assertThat(reasons(visitor.post("/api/public/requests",
				request(this.radiusOption, "{\"lat\":95,\"lng\":-8.0}"))).get("pickup").asString()).isEqualTo("invalid");
		this.controller.clearLimits();

		// An option without zones: a pickup point is ignored; the old pickupAddress still works.
		JsonNode plain = booking(reference(visitor.post("/api/public/requests",
				request(this.plainOption, "{\"lat\":10,\"lng\":10}").replace("\"website\"",
						"\"pickupAddress\":\"Riad Yasmine\",\"website\""))));
		assertThat(plain.get("pickupZone").isNull()).isTrue();
		assertThat(plain.get("price").get("pickupPrice").isNull()).isTrue();
		assertThat(plain.get("pickupAddress").asString()).isEqualTo("Riad Yasmine");
		assertThat(plain.get("total").decimalValue()).isEqualByComparingTo("40");
	}

	@Test
	void backOfficeBookingsCheckTheZoneAndKeepItOnEdit() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// No point: allowed for a manual booking (no zone, no pickup price).
		JsonNode none = created(owner.post("/api/bookings", manual(this.radiusOption, null)));
		assertThat(none.get("pickupZone").isNull()).isTrue();
		assertThat(none.get("total").decimalValue()).isEqualByComparingTo("40");

		HttpResponse<String> outside = owner.post("/api/bookings", manual(this.radiusOption,
				"{\"lat\":31.73,\"lng\":-8.0}"));
		assertError(outside, 400, "invalid_booking");
		assertThat(outside.body()).contains("pickup: outside every pickup zone");

		JsonNode quote = ok(owner.post("/api/bookings/quote", manual(this.radiusOption, "{\"lat\":31.69,\"lng\":-8.0}")));
		assertThat(quote.get("price").get("pickupPrice").decimalValue()).isEqualByComparingTo("100");
		assertThat(quote.get("price").get("total").decimalValue()).isEqualByComparingTo("140");

		JsonNode booking = created(owner.post("/api/bookings", manual(this.radiusOption,
				"{\"lat\":31.69,\"lng\":-8.0}")));
		String id = booking.get("id").asString();
		assertThat(booking.get("total").decimalValue()).isEqualByComparingTo("140");

		// The zone price changes later: the booking keeps its copy when edited without a point.
		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(options, '{1,pickup,rings,1,price}', '300')""");
		JsonNode edited = ok(owner.put("/api/bookings/" + id, manual(this.radiusOption, null)
			.replace("\"adult\":2", "\"adult\":3")));
		assertThat(edited.get("pickupZone").get("price").decimalValue()).isEqualByComparingTo("100");
		assertThat(edited.get("total").decimalValue()).isEqualByComparingTo("160"); // 3 x 20 + 100

		// Another option without zones: the zone goes.
		JsonNode moved = ok(owner.put("/api/bookings/" + id, manual(this.plainOption, null)));
		assertThat(moved.get("pickupZone").isNull()).isTrue();
		assertThat(moved.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(this.jdbc.queryForObject("SELECT pickup_zone IS NULL FROM bookings WHERE id = ?::uuid",
				Boolean.class, id)).isTrue();
	}

	@Test
	void dropoffZonesByRadiusPriceTheRingAndKeepThePoint() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// The rules: the same as pickup radius, with the dropoff path.
		HttpResponse<String> bad = owner.post("/api/products", product("""
				[{"name":"Bad","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "dropoff":{"mode":"radius","center":{"lat":91,"lng":-8.0},"rings":[{"radiusKm":10},{"radiusKm":5}]}},
				 {"name":"No center","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "dropoff":{"mode":"radius","rings":[]}},
				 {"name":"Odd","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "dropoff":{"mode":"circle"}}]""").replace("Ourika valley", "Bad drops"));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].dropoff.center.lat: -90 to 90",
				"options[0].dropoff.rings[1].radiusKm: must be bigger than the ring before",
				"options[1].dropoff.center: required", "options[1].dropoff.rings: 1 to 10 rings",
				"options[2].dropoff.mode: none, samePickup, other or radius");

		// Center 31.63, -8.0: up to 5 km free, up to 10 km 8 EUR.
		JsonNode product = created(owner.post("/api/products", product("""
				[{"name":"Drop tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "dropoff":{"mode":"radius","center":{"lat":31.63,"lng":-8.0,"label":"Jemaa el-Fna"},
				             "rings":[{"radiusKm":5,"price":0},{"radiusKm":10,"price":8}]}}]""").replace("Ourika valley",
				"Drop tour")));
		String id = product.get("id").asString();
		String option = product.get("options").get(0).get("id").asString();
		JsonNode saved = product.get("options").get(0).get("dropoff");
		assertThat(saved.get("mode").asString()).isEqualTo("radius");
		assertThat(saved.get("center").get("label").asString()).isEqualTo("Jemaa el-Fna");
		assertThat(saved.get("rings")).hasSize(2);
		assertThat(saved.get("rings").get(1).get("id").isNull()).isFalse();
		// Other modes have no center or rings.
		assertThat(ok(owner.get("/api/products/" + this.productId)).get("options").get(0).get("dropoff").has("rings"))
			.isFalse();

		// The public form shows the center and rings.
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		JsonNode formDropoff = form.get("options").get(0).get("dropoff");
		assertThat(formDropoff.get("mode").asString()).isEqualTo("radius");
		assertThat(formDropoff.get("rings").get(1).get("price").decimalValue()).isEqualByComparingTo("8");

		// Public requests: required, invalid, too long, out of zone.
		String base = request(option, null).replace(this.productId, id);
		assertThat(reasons(client().post("/api/public/requests", base)).get("dropoff").asString()).isEqualTo("required");
		assertThat(reasons(client().post("/api/public/requests", withDropoff(base, "{\"lat\":95,\"lng\":-8.0}")))
			.get("dropoff").asString()).isEqualTo("invalid");
		assertThat(reasons(client().post("/api/public/requests", withDropoff(base,
				"{\"lat\":31.65,\"lng\":-8.0,\"address\":\"" + "a".repeat(201) + "\"}"))).get("dropoff").asString())
			.isEqualTo("too_long");
		assertThat(reasons(client().post("/api/public/requests", withDropoff(base, "{\"lat\":31.73,\"lng\":-8.0}")))
			.get("dropoff").asString()).isEqualTo("out_of_zone");
		// In the 10 km ring: 2 x 20 + 8 = 48; the point, ring and address are kept.
		JsonNode booked = booking(reference(client().post("/api/public/requests", withDropoff(base,
				"{\"lat\":31.69,\"lng\":-8.0,\"address\":\" Riad Yasmine \"}"))));
		assertThat(booked.get("total").decimalValue()).isEqualByComparingTo("48");
		assertThat(booked.get("price").get("dropoffPrice").decimalValue()).isEqualByComparingTo("8");
		JsonNode zone = booked.get("dropoffZone");
		assertThat(zone.get("ringKm").decimalValue()).isEqualByComparingTo("10");
		assertThat(zone.get("lat").asDouble()).isEqualTo(31.69);
		assertThat(zone.get("zone").asString()).isEqualTo("Riad Yasmine");
		assertThat(booked.get("dropoff").get("mode").asString()).isEqualTo("radius");
		assertThat(booked.get("dropoff").get("address").asString()).isEqualTo("Riad Yasmine");
		assertThat(booked.get("cardText").asString()).contains("Drop-off: Riad Yasmine",
				"Drop-off zone: within 10.0 km (8.00 EUR)");

		// Back office: the smallest ring (free inside 5 km), the errors, and the zone kept on edit.
		String manual = manual(option, null).replace(this.productId, id);
		JsonNode quote = ok(owner.post("/api/bookings/quote", withDropoff(manual, "{\"lat\":31.65,\"lng\":-8.0}")));
		assertThat(quote.get("price").get("dropoffPrice").decimalValue()).isEqualByComparingTo("0");
		assertThat(quote.get("price").get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(owner.post("/api/bookings", manual).body()).contains("dropoff: lat and lng required");
		assertThat(owner.post("/api/bookings", withDropoff(manual, "{\"lat\":31.73,\"lng\":-8.0}")).body())
			.contains("dropoff: outside the drop-off zones");
		JsonNode created = created(owner.post("/api/bookings", withDropoff(manual, "{\"lat\":31.69,\"lng\":-8.0}")));
		assertThat(created.get("total").decimalValue()).isEqualByComparingTo("48");
		this.jdbc.update("UPDATE products SET options = jsonb_set(options, '{0,dropoff,rings,1,price}', '30') "
				+ "WHERE id = ?::uuid", id);
		JsonNode edited = ok(owner.put("/api/bookings/" + created.get("id").asString(), manual.replace("\"adult\":2",
				"\"adult\":3")));
		assertThat(edited.get("dropoffZone").get("price").decimalValue()).isEqualByComparingTo("8");
		assertThat(edited.get("total").decimalValue()).isEqualByComparingTo("68"); // 3 x 20 + 8
		assertThat(this.jdbc.queryForObject("SELECT dropoff_zone ->> 'ringKm' FROM bookings WHERE id = ?::uuid",
				String.class, created.get("id").asString())).isEqualTo("10.0");
	}

	/** Adds "dropoff": json to a request or booking body. */
	private static String withDropoff(String body, String dropoff) {
		return body.replaceFirst("\\{", "{\"dropoff\":" + java.util.regex.Matcher.quoteReplacement(dropoff) + ",");
	}

	// ---------------------------------------------------------------- helpers

	private static final String OPTIONS = """
			[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
			  "pickup":{"mode":"places","note":" We wait at the gate ",
			            "places":[{"name":"Medina","lat":31.6258,"lng":-7.9892},
			                      {"name":"Airport","lat":31.6069,"lng":-8.0363,"price":50}],
			            "rings":[{"radiusKm":5}]}},
			 {"name":"Private tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
			  "pickup":{"mode":"radius","center":{"lat":31.63,"lng":-8.0,"label":"Hotel X"},
			            "rings":[{"radiusKm":5,"price":null},{"radiusKm":8,"price":100}]}},
			 {"name":"Self drive","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
			  "pickup":{"mode":"none","places":[{"name":"X","lat":1,"lng":1}],"center":{"lat":1,"lng":1}}}]""";

	private String product(String options) {
		return """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":%s,"pickup":{"available":true,"note":"Old note"},
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":50}}""".formatted(this.categoryId, options);
	}

	/** Two adults; @param pickup the pickup JSON, or null to leave it out. */
	private String request(String optionId, String pickup) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":2},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, optionId, this.day, (pickup != null) ? "\"pickup\":" + pickup + "," : "",
					Instant.now().minusSeconds(60));
	}

	private String manual(String optionId, String pickup) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":2},
				 %s"customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(this.productId,
				optionId, this.day, (pickup != null) ? "\"pickup\":" + pickup + "," : "");
	}

	private JsonNode booking(String reference) throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode list = ok(owner.get("/api/bookings?search=" + reference));
		return ok(owner.get("/api/bookings/" + list.get("items").get(0).get("id").asString()));
	}

	private static String reference(HttpResponse<String> response) {
		return created(response).get("reference").asString();
	}

	private static JsonNode reasons(HttpResponse<String> response) {
		assertError(response, 400, "invalid_request");
		return JSON.readTree(response.body()).get("reasons");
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
