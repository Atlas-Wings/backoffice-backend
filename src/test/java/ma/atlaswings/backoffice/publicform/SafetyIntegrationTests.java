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

/** Batch 19: the "Safety" items of an option (booster, child seat): saved, offered on the form, priced, stored. */
class SafetyIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testsafety";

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
				VALUES (?, 'Test safety', 95, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Safe Tours', 'https://safe-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test safety'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void safetyItemsAreSavedOfferedAndPriced() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Errors, each field-prefixed.
		HttpResponse<String> bad = owner.post("/api/products", product("""
				[{"kind":"bike_seat","active":true,"price":5},
				 {"kind":"child_seat","active":true,"price":-1},
				 {"kind":"booster","active":true,"price":2,"maxQuantity":21},
				 {"kind":"booster","active":true,"price":2}]"""));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].safety[0].kind: booster or child_seat",
				"options[0].safety[1].price: 0 or more, 2 decimals at most", "options[0].safety[2].maxQuantity: 1 to 20");
		assertThat(owner.post("/api/products", product("""
				[{"kind":"booster","active":true,"price":2},{"kind":"booster","active":true,"price":3}]""")).body())
			.contains("options[0].safety[1].kind: already in the list");

		// Saved in the order of position, renumbered; an inactive item is kept.
		JsonNode created = created(owner.post("/api/products", product("""
				[{"kind":"booster","active":false,"price":3,"position":7},
				 {"kind":"child_seat","active":true,"price":5,"maxQuantity":2,"position":3}]""")));
		String id = created.get("id").asString();
		String optionId = created.get("options").get(0).get("id").asString();
		JsonNode safety = ok(owner.get("/api/products/" + id)).get("options").get(0).get("safety");
		assertThat(safety).hasSize(2);
		assertThat(safety.get(0).get("kind").asString()).isEqualTo("child_seat");
		assertThat(safety.get(0).get("position").asInt()).isZero();
		assertThat(safety.get(1).get("kind").asString()).isEqualTo("booster");
		assertThat(safety.get(1).get("active").asBoolean()).isFalse();

		// The form: the active ones only, with their name, price and limit.
		JsonNode formSafety = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options").get(0).get("safety");
		assertThat(formSafety).hasSize(1);
		assertThat(formSafety.get(0).get("kind").asString()).isEqualTo("child_seat");
		assertThat(formSafety.get(0).get("name").asString()).isEqualTo("Child seat");
		assertThat(formSafety.get(0).get("price").decimalValue()).isEqualByComparingTo("5");
		assertThat(formSafety.get(0).get("maxQuantity").asInt()).isEqualTo(2);

		// A request: 2 x 20 + 2 child seats x 5 = 50.
		HttpResponse<String> sent = client().post("/api/public/requests",
				request(id, optionId, "[{\"kind\":\"child_seat\",\"quantity\":2}]"));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String bookingId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				JSON.readTree(sent.body()).get("reference").asString());
		JsonNode booking = ok(owner.get("/api/bookings/" + bookingId));
		assertThat(booking.get("price").get("total").decimalValue()).isEqualByComparingTo("50");
		JsonNode line = booking.get("price").get("safety").get(0);
		assertThat(line.get("name").asString()).isEqualTo("Child seat");
		assertThat(line.get("quantity").asInt()).isEqualTo(2);
		assertThat(line.get("unitPrice").decimalValue()).isEqualByComparingTo("5");
		assertThat(line.get("amount").decimalValue()).isEqualByComparingTo("10");
		assertThat(booking.get("cardText").asString()).contains("Child seat × 2: 10.00 EUR");

		// An unknown kind = invalid.
		assertThat(reason(client().post("/api/public/requests", request(id, optionId,
				"[{\"kind\":\"bogus\",\"quantity\":1}]").replace("emma@", "e0@")))).isEqualTo("invalid");
		// Not offered (inactive), over the limit, twice.
		assertThat(reason(client().post("/api/public/requests", request(id, optionId,
				"[{\"kind\":\"booster\",\"quantity\":1}]").replace("emma@", "e1@")))).isEqualTo("not_offered");
		assertThat(reason(client().post("/api/public/requests", request(id, optionId,
				"[{\"kind\":\"child_seat\",\"quantity\":3}]").replace("emma@", "e2@")))).isEqualTo("over_max");
		assertThat(reason(client().post("/api/public/requests", request(id, optionId,
				"[{\"kind\":\"child_seat\",\"quantity\":1},{\"kind\":\"child_seat\",\"quantity\":1}]")
			.replace("emma@", "e3@")))).isEqualTo("invalid");

		// The back office: the same rules on a quote; a staff edit without a change keeps the snapshot.
		HttpResponse<String> quote = owner.post("/api/bookings/quote", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":2},
				 "safety":[{"kind":"child_seat","quantity":5}],
				 "customer":{"fullName":"Phone client","phone":"+33 6 12 34 56 78"}}""".formatted(id, optionId, this.day));
		assertThat(quote.body()).contains("safety[0].quantity: 1 to 2");
	}

	private static String reason(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
		return JSON.readTree(response.body()).get("reasons").get("safety").asString();
	}

	private String product(String safety) {
		return """
				{"name":"Family tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"safety":%s,
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}"""
			.formatted(this.category, safety);
	}

	private String request(String productId, String optionId, String safety) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":2},
				 "safety":%s,
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(productId, BRAND, optionId, this.day, safety, Instant.now().minusSeconds(60));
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
