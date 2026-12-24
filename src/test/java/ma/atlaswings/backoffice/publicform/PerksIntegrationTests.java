package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Perks (design/perks): the catalog (types and items), pricing included / perPerson / perGroup,
 * the rules, the public form, booking prices and the V45 migration of meal perks.
 */
class PerksIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testperk1";

	@Autowired
	private PublicFormController form;

	private String categoryId;

	private LocalDate day;

	@BeforeEach
	void setUp() {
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
				VALUES (?, ?, 'Perk Tours', 'https://perk-tours.example', true, now(), now())""", UUID.randomUUID(),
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

	@Test
	void theOptionsEndpointGivesTheCatalog() throws Exception {
		JsonNode options = ok(loggedIn("owner@example.com").get("/api/products/options"));
		JsonNode types = options.get("perkTypes");
		assertThat(types).hasSize(6);
		assertThat(types.get(0).get("code").asString()).isEqualTo("food_drinks");
		assertThat(types.get(0).get("label").asString()).isEqualTo("Food & drinks");
		assertThat(types.get(0).get("items")).hasSize(7);
		assertThat(types.get(0).get("items").get(3).toString()).isEqualTo("{\"code\":\"lunch\",\"label\":\"Lunch\"}");
		assertThat(types.get(5).get("code").asString()).isEqualTo("other");
		assertThat(types.get(5).get("items")).isEmpty();
		assertThat(options.get("perkPricings").toString()).isEqualTo("[\"included\",\"perPerson\",\"perGroup\"]");
	}

	@Test
	void perksAreSavedWithTheirCatalogLabel() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product(PERKS)));
		JsonNode extras = product.get("extras");
		assertThat(extras).hasSize(3);
		// Included: no price; the name comes from the catalog.
		assertThat(extras.get(0).get("type").asString()).isEqualTo("food_drinks");
		assertThat(extras.get(0).get("item").asString()).isEqualTo("lunch");
		assertThat(extras.get(0).get("name").asString()).isEqualTo("Lunch");
		assertThat(extras.get(0).get("pricing").asString()).isEqualTo("included");
		assertThat(extras.get(0).get("price").isNull()).isTrue();
		assertThat(extras.get(1).get("name").asString()).isEqualTo("Air-conditioned vehicle");
		assertThat(extras.get(1).get("price").decimalValue()).isEqualByComparingTo("3");
		// Other: the free name, no item.
		assertThat(extras.get(2).get("name").asString()).isEqualTo("Henna tattoo");
		assertThat(extras.get(2).get("item").isNull()).isTrue();

		// The public form: the perks and the catalog labels.
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + product.get("id").asString()))
			.get("product");
		assertThat(form.get("extras").get(0).get("pricing").asString()).isEqualTo("included");
		assertThat(form.get("perkTypes")).hasSize(6);
		assertThat(form.get("perkTypes").get(1).get("label").asString()).isEqualTo("Hotel & accommodation");
	}

	@Test
	void badPerksGiveReasons() throws Exception {
		HttpResponse<String> bad = loggedIn("owner@example.com").post("/api/products", product("""
				[{"type":"meal","name":"Lunch","pricing":"perPerson","price":10},
				 {"type":"food_drinks","pricing":"perPerson","price":10},
				 {"type":"food_drinks","item":"quad","pricing":"perPerson","price":10},
				 {"type":"experience","item":"quad","pricing":"perGroup","price":10},
				 {"type":"experience","item":"quad","pricing":"included"},
				 {"type":"other","pricing":"perGroup","price":10},
				 {"type":"other","name":"Henna","pricing":"perGroup","price":10},
				 {"type":"other","name":" henna ","pricing":"free"},
				 {"type":"fees","item":"gratuities","pricing":"perPerson"}]"""));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains(
				"extras[0].type: one of food_drinks, accommodation, transport, experience, fees, other",
				"extras[1].item: one of coffee_tea, breakfast, brunch, lunch, dinner, snacks, bottled_water",
				"extras[2].item: one of coffee_tea", "extras[4].item: already in the list",
				"extras[5].name: 1 to 80 characters", "extras[7].name: already in the list",
				"extras[7].pricing: included, perPerson or perGroup",
				"extras[8].price: 0 to 1000000 EUR, 2 decimals at most");
		assertThat(bad.body()).doesNotContain("extras[3]", "extras[6]");
	}

	@Test
	void aRequiredAddOnIsAlwaysAddedToAPublicBooking() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Required: per person / per group only; an included one is saved as not required.
		JsonNode product = created(owner.post("/api/products", product("""
				[{"type":"food_drinks","item":"lunch","pricing":"included","required":true},
				 {"type":"transport","item":"ac_vehicle","pricing":"perPerson","price":3,"required":true},
				 {"type":"other","name":"Henna tattoo","pricing":"perGroup","price":20}]""")));
		JsonNode extras = product.get("extras");
		assertThat(extras.get(0).get("required").asBoolean()).isFalse();
		assertThat(extras.get(1).get("required").asBoolean()).isTrue();
		assertThat(extras.get(2).get("required").asBoolean()).isFalse();
		String productId = product.get("id").asString();
		String optionId = product.get("options").get(0).get("id").asString();
		assertThat(ok(owner.get("/api/products/" + productId)).get("extras").get(1).get("required").asBoolean())
			.isTrue();
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)).get("product");
		assertThat(form.get("extras").get(1).get("required").asBoolean()).isTrue();
		assertThat(form.get("extras").get(2).get("required").asBoolean()).isFalse();

		// The client sends no add-on: the required one is added and priced (2 x 20 + 3 x 2 = 46).
		HttpResponse<String> sent = client().post("/api/public/requests", """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":2},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}""".formatted(productId, BRAND, optionId, this.day,
				java.time.Instant.now().minusSeconds(60)));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT total FROM bookings WHERE source = 'FORM'", java.math.BigDecimal.class))
			.isEqualByComparingTo("46");
		assertThat(this.jdbc.queryForObject("SELECT extras::text FROM bookings WHERE source = 'FORM'", String.class))
			.contains(extras.get(1).get("id").asString())
			.doesNotContain(extras.get(2).get("id").asString());
	}

	@Test
	void addOnsKeepTheSavedOrderEverywhere() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Not by name, price, type or pricing: the order sent.
		JsonNode product = created(owner.post("/api/products", product("""
				[{"type":"other","name":"Zebra ride","pricing":"perGroup","price":5},
				 {"type":"transport","item":"ac_vehicle","pricing":"perPerson","price":30,"required":true},
				 {"type":"food_drinks","item":"lunch","pricing":"included"},
				 {"type":"other","name":"Apple tea","pricing":"perPerson","price":1}]""")));
		String productId = product.get("id").asString();
		assertThat(names(product.get("extras"))).containsExactly("Zebra ride", "Air-conditioned vehicle", "Lunch",
				"Apple tea");
		List<String> ids = new java.util.ArrayList<>();
		product.get("extras").forEach((e) -> ids.add(e.get("id").asString()));

		// Drag and drop: a new order (same ids), and an option offering 3 of them sent in another order.
		String reordered = product("""
				[{"id":"%s","type":"other","name":"Apple tea","pricing":"perPerson","price":1},
				 {"id":"%s","type":"food_drinks","item":"lunch","pricing":"included"},
				 {"id":"%s","type":"other","name":"Zebra ride","pricing":"perGroup","price":5},
				 {"id":"%s","type":"transport","item":"ac_vehicle","pricing":"perPerson","price":30,"required":true}]"""
			.formatted(ids.get(3), ids.get(2), ids.get(0), ids.get(1)))
			.replace("\"capacity\":{\"minPeople\":1", "\"perkIds\":[\"%s\",\"%s\",\"%s\"],\"capacity\":{\"minPeople\":1"
				.formatted(ids.get(1), ids.get(0), ids.get(3)));
		JsonNode saved = ok(owner.put("/api/products/" + productId, reordered));
		List<String> order = List.of("Apple tea", "Lunch", "Zebra ride", "Air-conditioned vehicle");
		assertThat(names(saved.get("extras"))).containsExactlyElementsOf(order);
		assertThat(names(ok(owner.get("/api/products/" + productId)).get("extras"))).containsExactlyElementsOf(order);
		assertThat(this.jdbc.queryForObject("SELECT extras::text FROM products WHERE id = ?::uuid", String.class,
				productId)).containsSubsequence("Apple tea", "Lunch", "Zebra ride", "Air-conditioned vehicle");
		// Owner, 2026-12-23: the option keeps the order sent (each option its own add-on order).
		List<String> optionPerks = new java.util.ArrayList<>();
		saved.get("options").get(0).get("perkIds").forEach((id) -> optionPerks.add(id.asString()));
		assertThat(optionPerks).containsExactly(ids.get(1), ids.get(0), ids.get(3));

		// The public form: the same order, also per option and with the required one.
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)).get("product");
		assertThat(names(form.get("extras"))).containsExactlyElementsOf(order);
		assertThat(form.get("extras").get(3).get("required").asBoolean()).isTrue();
		List<String> formPerks = new java.util.ArrayList<>();
		form.get("options").get(0).get("perkIds").forEach((id) -> formPerks.add(id.asString()));
		assertThat(formPerks).containsExactly(ids.get(1), ids.get(0), ids.get(3));
	}

	private static List<String> names(JsonNode extras) {
		List<String> names = new java.util.ArrayList<>();
		extras.forEach((e) -> names.add(e.get("name").asString()));
		return names;
	}

	@Test
	void anIncludedPerkAddsNothingToTheBooking() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product(PERKS)));
		String productId = product.get("id").asString();
		String optionId = product.get("options").get(0).get("id").asString();
		String lunch = product.get("extras").get(0).get("id").asString();
		String ac = product.get("extras").get(1).get("id").asString();
		String henna = product.get("extras").get(2).get("id").asString();
		JsonNode quote = ok(owner.post("/api/bookings/quote", booking(productId, optionId,
				"[{\"id\":\"%s\"},{\"id\":\"%s\"},{\"id\":\"%s\",\"quantity\":2}]".formatted(lunch, ac, henna))));
		assertThat(quote.get("ok").asBoolean()).as(quote.toString()).isTrue();
		JsonNode lines = quote.get("price").get("extras");
		assertThat(lines.get(0).get("amount").decimalValue()).isEqualByComparingTo("0");
		assertThat(lines.get(0).get("pricing").asString()).isEqualTo("included");
		assertThat(lines.get(1).get("amount").decimalValue()).isEqualByComparingTo("6"); // 3 x 2 people
		assertThat(lines.get(2).get("amount").decimalValue()).isEqualByComparingTo("40"); // 20 x 2
		assertThat(quote.get("price").get("total").decimalValue()).isEqualByComparingTo("86"); // 2 x 20 + 6 + 40
		// Included: quantity 1 only.
		assertThat(owner.post("/api/bookings/quote", booking(productId, optionId,
				"[{\"id\":\"%s\",\"quantity\":2}]".formatted(lunch))).body())
			.contains("extras[0].quantity: 1 for a per person or included extra");
	}

	@Test
	void theV45MigrationMovesMealPerksToFoodAndDrinksLunch() throws Exception {
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", product(PERKS)));
		this.jdbc.update("""
				UPDATE products SET extras = '[
				  {"id":"6f1e0c2a-5555-4555-8555-555555555555","name":"Snack","type":"meal","pricing":"perGroup",
				   "price":4.00,"peopleTypePrices":null},
				  {"id":"6f1e0c2a-6666-4666-8666-666666666666","name":"Quad","type":"other","pricing":"perPerson",
				   "price":25.00,"peopleTypePrices":null}]'::jsonb WHERE id = ?::uuid""", product.get("id").asString());
		String sql = new ClassPathResource("db/migration/V45__perks_catalog.sql").getContentAsString(StandardCharsets.UTF_8);
		this.jdbc.execute(sql);
		JsonNode extras = ok(loggedIn("owner@example.com").get("/api/products/" + product.get("id").asString()))
			.get("extras");
		assertThat(extras.get(0).get("id").asString()).isEqualTo("6f1e0c2a-5555-4555-8555-555555555555");
		assertThat(extras.get(0).get("type").asString()).isEqualTo("food_drinks");
		assertThat(extras.get(0).get("item").asString()).isEqualTo("lunch");
		assertThat(extras.get(0).get("name").asString()).isEqualTo("Snack");
		assertThat(extras.get(0).get("pricing").asString()).isEqualTo("perGroup");
		assertThat(extras.get(0).get("price").decimalValue()).isEqualByComparingTo("4");
		assertThat(extras.get(1).get("type").asString()).isEqualTo("other");
		assertThat(extras.get(1).get("item").isNull()).isTrue();
		assertThat(extras.get(1).get("name").asString()).isEqualTo("Quad");
		assertThat(extras.get(1).get("price").decimalValue()).isEqualByComparingTo("25");
		// Running it again changes nothing.
		String before = this.jdbc.queryForObject("SELECT extras::text FROM products", String.class);
		this.jdbc.execute(sql);
		assertThat(this.jdbc.queryForObject("SELECT extras::text FROM products", String.class)).isEqualTo(before);
	}

	// ---------------------------------------------------------------- helpers

	private static final String PERKS = """
			[{"type":"food_drinks","item":"lunch","name":"ignored","pricing":"included","price":5},
			 {"type":"transport","item":"ac_vehicle","pricing":"perPerson","price":3},
			 {"type":"other","name":" Henna tattoo ","pricing":"perGroup","price":20}]""";

	private String product(String extras) {
		return """
				{"name":"Agafay dinner","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Shared","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "prices":[{"peopleType":"adult","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":30}}],
				 "extras":%s,"faqs":[]}""".formatted(this.categoryId, extras);
	}

	private String booking(String productId, String optionId, String extras) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":2},
				 "extras":%s,"customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}"""
			.formatted(productId, optionId, this.day, extras);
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
