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

/** V70: pickup "Decide later" on the form. */
class PickupLaterIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testlater";

	@Autowired
	private PublicFormController form;

	private UUID category;

	private LocalDate day;

	@BeforeEach
	void setUp() {
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test later', 97, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Safe Tours', 'https://safe-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test later'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void theClientMayDecideThePickupLater() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode withPickup = created(owner.post("/api/products", product(true)));
		JsonNode without = created(owner.post("/api/products", product(false)));
		String id = withPickup.get("id").asString();
		String optionId = withPickup.get("options").get(0).get("id").asString();

		// Another mode = invalid; no pickup on the product = not_offered.
		assertThat(reason(client().post("/api/public/requests", request(id, optionId, "soon", "e1@"))))
			.isEqualTo("invalid");
		assertThat(reason(client().post("/api/public/requests", request(without.get("id").asString(),
				without.get("options").get(0).get("id").asString(), "later", "e2@")))).isEqualTo("not_offered");

		// Accepted, no charge (2 x 20 = 40).
		HttpResponse<String> sent = client().post("/api/public/requests", request(id, optionId, "later", "emma@"));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String bookingId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				JSON.readTree(sent.body()).get("reference").asString());
		JsonNode booking = ok(owner.get("/api/bookings/" + bookingId));
		assertThat(booking.get("pickupLater").asBoolean()).isTrue();
		assertThat(booking.get("price").get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(booking.get("cardText").asString()).contains("Pickup: decide later");

		// The list: the row says so, and the filter gives the right page and count.
		created(owner.post("/api/bookings", manual(id, optionId, "")));
		JsonNode page = ok(owner.get("/api/bookings?pickupLater=true"));
		assertThat(page.get("totalItems").asLong()).isEqualTo(1);
		assertThat(page.get("items").get(0).get("pickupLater").asBoolean()).isTrue();
		assertThat(ok(owner.get("/api/bookings")).get("totalItems").asLong()).isEqualTo(2);

		// A staff edit that sets the address clears it.
		JsonNode edited = ok(owner.put("/api/bookings/" + bookingId,
				manual(id, optionId, "\"pickupAddress\":\"Hotel Atlas\",")));
		assertThat(edited.get("pickupLater").asBoolean()).isFalse();
		assertThat(ok(owner.get("/api/bookings?pickupLater=true")).get("totalItems").asLong()).isZero();
	}

	@Test
	void decideLaterWorksOnAnOptionWithPickupZones() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode zoned = created(owner.post("/api/products", product(false).replace("\"people\":{\"mode\":\"travelers\"},",
				"\"people\":{\"mode\":\"travelers\"},\"pickup\":{\"mode\":\"radius\",\"center\":{\"lat\":31.63,\"lng\":-8.0},"
						+ "\"rings\":[{\"radiusKm\":5,\"price\":10}]},")));
		String id = zoned.get("id").asString();
		String optionId = zoned.get("options").get(0).get("id").asString();
		// Also with lat/lng sent as null next to the mode.
		HttpResponse<String> sent = client().post("/api/public/requests", request(id, optionId, "later", "z1@")
			.replace("\"pickup\":{\"mode\":\"later\"}", "\"pickup\":{\"mode\":\"later\",\"lat\":null,\"lng\":null}"));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		JsonNode booking = ok(owner.get("/api/bookings/" + this.jdbc.queryForObject(
				"SELECT id::text FROM bookings WHERE reference = ?", String.class,
				JSON.readTree(sent.body()).get("reference").asString())));
		assertThat(booking.get("pickupLater").asBoolean()).isTrue();
		assertThat(booking.get("price").get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(booking.get("price").get("pickupPrice").isNull()).isTrue();
		// A zone pickup: an edit with pickupAddress null and no point keeps the zone and its address.
		HttpResponse<String> placed = client().post("/api/public/requests", request(id, optionId, "later", "z3@")
			.replace("\"pickup\":{\"mode\":\"later\"}",
					"\"pickup\":{\"lat\":31.631,\"lng\":-8.001,\"address\":\"Riad Atlas\"}"));
		assertThat(placed.statusCode()).as(placed.body()).isEqualTo(201);
		String placedId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				JSON.readTree(placed.body()).get("reference").asString());
		JsonNode edited = ok(owner.put("/api/bookings/" + placedId, manual(id, optionId, "\"pickupAddress\":null,")));
		assertThat(edited.get("pickupAddress").asString()).isEqualTo("Riad Atlas");
		assertThat(edited.get("pickupZone").isNull()).isFalse();
		assertThat(edited.get("price").get("pickupPrice").decimalValue()).isEqualByComparingTo("10");
		// Without the mode a zones option still needs the point.
		assertThat(reason(client().post("/api/public/requests", request(id, optionId, "later", "z2@")
			.replace("\"pickup\":{\"mode\":\"later\"},", "")))).isEqualTo("required");
	}

	private String manual(String productId, String optionId, String more) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":2},
				 %s"customer":{"fullName":"Phone client","phone":"+33 6 12 34 56 78"}}"""
			.formatted(productId, optionId, this.day, more);
	}

	private static String reason(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
		return JSON.readTree(response.body()).get("reasons").get("pickup").asString();
	}

	private String product(boolean pickup) {
		return """
				{"name":"Family tour","categoryId":"%s",%s
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}"""
			.formatted(this.category, pickup ? "\"pickup\":{\"available\":true}," : "");
	}

	private String request(String productId, String optionId, String mode, String email) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":2},
				 "pickup":{"mode":"%s"},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"%sexample.com",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(productId, BRAND, optionId, this.day, mode, email, Instant.now().minusSeconds(60));
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

}
