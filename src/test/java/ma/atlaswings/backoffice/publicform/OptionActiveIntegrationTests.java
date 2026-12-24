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

/** Batch 17: an option can be turned off; the booking form leaves it out, the back office keeps it. */
class OptionActiveIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testoptoff";

	@Autowired
	private PublicFormController form;

	@Autowired
	private ma.atlaswings.backoffice.promo.PublicPromoController promoChecks;

	private UUID category;

	private LocalDate day;

	@BeforeEach
	void setUp() {
		clean();
		this.form.clearLimits();
		this.promoChecks.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test optoff', 95, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Off Tours', 'https://off-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM booking_holds");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test optoff'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void anOptionTurnedOffIsNotOnTheForm() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product(true, false)));
		String id = product.get("id").asString();
		String morning = product.get("options").get(0).get("id").asString();
		String evening = product.get("options").get(1).get("id").asString();
		// The back office keeps both, with their switch.
		JsonNode staff = ok(owner.get("/api/products/" + id));
		assertThat(staff.get("options").get(0).get("active").asBoolean()).isTrue();
		assertThat(staff.get("options").get(1).get("active").asBoolean()).isFalse();

		// The form: only Morning, in the product and in the day prices.
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		assertThat(form.get("options")).hasSize(1);
		assertThat(form.get("options").get(0).get("id").asString()).isEqualTo(morning);
		JsonNode availability = ok(client().get("/api/public/availability?brand=" + BRAND + "&product=" + id + "&month="
				+ java.time.YearMonth.from(this.day)));
		assertThat(availability.toString()).contains(morning).doesNotContain(evening);

		// A request, a hold or a promo check for Evening: optionId "inactive".
		HttpResponse<String> request = client().post("/api/public/requests", request(id, evening));
		assertThat(request.statusCode()).isEqualTo(400);
		assertThat(JSON.readTree(request.body()).get("reasons").get("optionId").asString()).isEqualTo("inactive");
		HttpResponse<String> hold = client().post("/api/public/holds?brand=" + BRAND, """
				{"productId":"%s","optionId":"%s","date":"%s","time":"18:00","tickets":{"traveler":1}}"""
			.formatted(id, evening, this.day));
		assertThat(hold.statusCode()).isEqualTo(400);
		assertThat(JSON.readTree(hold.body()).get("reasons").get("optionId").asString()).isEqualTo("inactive");
		HttpResponse<String> promo = client().post("/api/public/promo/check?brand=" + BRAND, """
				{"code":"ANY-CODE","kind":"booking","productId":"%s","optionId":"%s","total":20}""".formatted(id, evening));
		assertThat(promo.statusCode()).isEqualTo(400);
		assertThat(JSON.readTree(promo.body()).get("reasons").get("optionId").asString()).isEqualTo("inactive");
		// Morning books as usual.
		assertThat(client().post("/api/public/requests", request(id, morning)).statusCode()).isEqualTo(201);

		// All options off: the form answers like an inactive product.
		JsonNode allOff = created(owner.post("/api/products", product(false, false).replace("Two times", "All off")));
		HttpResponse<String> gone = client().get("/api/public/form?brand=" + BRAND + "&product="
				+ allOff.get("id").asString());
		assertThat(gone.statusCode()).isEqualTo(410);
		assertThat(gone.body()).contains("product_inactive");
	}

	@Test
	void theV66MigrationTurnsEveryOptionOn() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/products", product(true, true))).get("id").asString();
		// Options saved before batch 17 have no "active".
		this.jdbc.update("""
				UPDATE products SET options = (SELECT jsonb_agg(o - 'active') FROM jsonb_array_elements(options) o)
				WHERE id = ?::uuid""", id);
		String sql = new org.springframework.core.io.ClassPathResource("db/migration/V66__option_active.sql")
			.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
		this.jdbc.execute(sql);
		assertThat(this.jdbc.queryForList(
				"SELECT o ->> 'active' FROM products p, jsonb_array_elements(p.options) o WHERE p.id = ?::uuid",
				String.class, id)).containsExactly("true", "true");
	}

	private String product(boolean morningOn, boolean eveningOn) {
		return """
				{"name":"Two times","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"active":%s,
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}},
				            {"name":"Evening","tier":"CLASSIC","privacy":"shared","startTimes":["18:00"],"active":%s,
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":30}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}"""
			.formatted(this.category, morningOn, eveningOn);
	}

	private String request(String productId, String optionId) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":1},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(productId, BRAND, optionId, this.day, Instant.now().minusSeconds(60));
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
