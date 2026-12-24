package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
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
 * Unlimited seats per day (design/option-capacity-guide-dropoff, Update 3): {@code capacity.seatsPerDay}
 * null = unlimited. Never full, seatsLimit / seatsLeft null, no daily seat check, a day override may
 * still set a limit, the products list sum is null.
 */
class UnlimitedSeatsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testunl01";

	@Autowired
	private PublicFormController form;

	private String categoryId;

	private LocalDate day;

	private String productId;

	/** "Open bus": unlimited seats, 1 to 6 people per booking. */
	private String open;

	/** "Small group": 3 seats a day. */
	private String small;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(7);
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Tours', 1, true, NULL, now(), now())""", category);
		this.categoryId = category.toString();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Unl Tours', 'https://unl-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		user("owner@example.com", Role.OWNER);
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", product(OPTIONS)));
		this.productId = product.get("id").asString();
		this.open = product.get("options").get(0).get("id").asString();
		this.small = product.get("options").get(1).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void nullSeatsPerDayIsSavedAsUnlimited() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = ok(owner.get("/api/products/" + this.productId));
		assertThat(product.get("options").get(0).get("capacity").toString())
			.isEqualTo("{\"minPeople\":1,\"maxPeople\":6,\"seatsPerDay\":null}");
		assertThat(product.get("options").get(1).get("capacity").get("seatsPerDay").asInt()).isEqualTo(3);
		// The product-level copy (the first option's) is unlimited too.
		assertThat(product.get("capacity").get("seatsPerDay").isNull()).isTrue();
		assertThat(this.jdbc.queryForObject("SELECT seats_per_day FROM products", Integer.class)).isNull();
		// The list sum: null when any option is unlimited.
		JsonNode list = ok(owner.get("/api/products"));
		assertThat(list.get("items").get(0).get("seatsPerDay").isNull()).isTrue();
		// Only limited: the sum as before.
		ok(owner.put("/api/products/" + this.productId,
				product(OPTIONS.replace("\"seatsPerDay\":null", "\"seatsPerDay\":4"))));
		assertThat(ok(owner.get("/api/products")).get("items").get(0).get("seatsPerDay").asInt()).isEqualTo(7);
		// A number is still checked; min people only against a number.
		HttpResponse<String> bad = owner.post("/api/products",
				product(OPTIONS.replace("\"seatsPerDay\":null", "\"seatsPerDay\":0")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].capacity.seatsPerDay: 1 to 10000");
		HttpResponse<String> min = owner.post("/api/products", product(OPTIONS
			.replace("\"minPeople\":1,\"maxPeople\":6,\"seatsPerDay\":null", "\"minPeople\":5,\"maxPeople\":6"))
			.replace("Open bus tour", "Open bus tour two"));
		assertThat(min.statusCode()).as(min.body()).isEqualTo(201);
	}

	@Test
	void anUnlimitedOptionIsNeverFull() throws Exception {
		Client owner = loggedIn("owner@example.com");
		for (int i = 0; i < 5; i++) {
			created(owner.post("/api/bookings", manual(this.open, 6)));
		}
		// The quote: no limit, no seats left number.
		JsonNode quote = ok(owner.post("/api/bookings/quote", manual(this.open, 6)));
		assertThat(quote.get("ok").asBoolean()).as(quote.toString()).isTrue();
		assertThat(quote.get("seatsLeft").isNull()).isTrue();
		assertThat(quote.get("seatsThatDay").get("taken").asInt()).isEqualTo(30);
		assertThat(quote.get("seatsThatDay").get("limit").isNull()).isTrue();
		// People per booking still count.
		assertThat(owner.post("/api/bookings/quote", manual(this.open, 7)).body()).contains("people: at most 6 people");

		// Product calendar.
		JsonNode calendar = ok(owner.get("/api/products/" + this.productId + "/calendar?optionId=" + this.open
				+ "&from=" + this.day + "&to=" + this.day));
		assertThat(calendar.get("seatsPerDay").isNull()).isTrue();
		JsonNode day = calendar.get("days").get(0);
		assertThat(day.get("seatsTaken").asInt()).isEqualTo(30);
		assertThat(day.get("seatsLimit").isNull()).isTrue();
		assertThat(day.get("full").asBoolean()).isFalse();

		// Public availability: open, seatsLeft null; a request goes through.
		JsonNode available = availabilityDay();
		assertThat(available.get("status").asString()).isEqualTo("open");
		assertThat(available.get("options").get(this.open).get("status").asString()).isEqualTo("open");
		assertThat(available.get("options").get(this.open).get("seatsLeft").isNull()).isTrue();
		assertThat(available.get("options").get(this.small).get("seatsLeft").asInt()).isEqualTo(3);
		assertThat(available.get("prices").has(this.open)).isTrue();
		HttpResponse<String> request = client().post("/api/public/requests", request(this.open, 6));
		assertThat(request.statusCode()).as(request.body()).isEqualTo(201);

		// Main calendar: limit null, not full, not the busiest.
		JsonNode main = ok(owner.get("/api/calendar?from=" + this.day + "&to=" + this.day + "&productId="
				+ this.productId));
		JsonNode lines = main.get("days").get(0).get("products");
		assertThat(lines.get(0).get("optionId").asString()).isEqualTo(this.open);
		assertThat(lines.get(0).get("seatsTaken").asInt()).isEqualTo(36);
		assertThat(lines.get(0).get("seatsLimit").isNull()).isTrue();
		assertThat(lines.get(0).get("full").asBoolean()).isFalse();
		assertThat(main.get("days").get(0).get("fullProducts").asInt()).isZero();
		assertThat(main.get("days").get(0).get("busiest").isNull()).isTrue();
	}

	@Test
	void aDayOverrideCanLimitAnUnlimitedOption() throws Exception {
		Client owner = loggedIn("owner@example.com");
		created(owner.post("/api/bookings", manual(this.open, 6)));
		created(owner.post("/api/bookings", manual(this.open, 4)));
		ok(owner.put("/api/products/" + this.productId + "/calendar/days", """
				{"dates":["%s"],"seatsLimit":10,"optionIds":["%s"]}""".formatted(this.day, this.open)));
		JsonNode day = ok(owner.get("/api/products/" + this.productId + "/calendar?optionId=" + this.open
				+ "&from=" + this.day + "&to=" + this.day)).get("days").get(0);
		assertThat(day.get("seatsLimit").asInt()).isEqualTo(10);
		assertThat(day.get("full").asBoolean()).isTrue();
		assertError(owner.post("/api/bookings", manual(this.open, 1)), 409, "not_enough_seats");
		assertThat(availabilityDay().get("options").get(this.open).get("status").asString()).isEqualTo("full");
		HttpResponse<String> request = client().post("/api/public/requests", request(this.open, 1));
		assertThat(request.statusCode()).isEqualTo(400);
		assertThat(request.body()).contains("full");
		// Reset the day: unlimited again.
		owner.delete("/api/products/" + this.productId + "/calendar/days",
				"{\"dates\":[\"%s\"],\"optionIds\":[\"%s\"]}".formatted(this.day, this.open));
		created(owner.post("/api/bookings", manual(this.open, 6)));
	}

	// ---------------------------------------------------------------- helpers

	private static final String OPTIONS = """
			[{"name":"Open bus","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
			  "capacity":{"minPeople":1,"maxPeople":6,"seatsPerDay":null}},
			 {"name":"Small group","tier":"CLASSIC","privacy":"private","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":50}],
			  "capacity":{"minPeople":1,"maxPeople":3,"seatsPerDay":3}}]""";

	private String product(String options) {
		return """
				{"name":"Open bus tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":%s,"faqs":[]}""".formatted(this.categoryId, options);
	}

	private String manual(String optionId, int adults) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":%d},
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(this.productId,
				optionId, this.day, adults);
	}

	private String request(String optionId, int adults) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, optionId, this.day, adults, Instant.now().minusSeconds(60));
	}

	private JsonNode availabilityDay() throws Exception {
		JsonNode availability = ok(client().get("/api/public/availability?brand=" + BRAND + "&product="
				+ this.productId + "&month=" + YearMonth.from(this.day)));
		for (JsonNode d : availability.get("days")) {
			if (d.get("date").asString().equals(this.day.toString())) {
				return d;
			}
		}
		throw new AssertionError("no day");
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
