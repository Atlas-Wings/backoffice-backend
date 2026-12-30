package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import javax.sql.DataSource;

import db.migration.V33__option_capacity_guide_dropoff;
import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.flywaydb.core.api.configuration.Configuration;
import org.flywaydb.core.api.migration.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Option capacity, guide and drop-off (design/option-capacity-guide-dropoff): the product shape and
 * rules, seats per option (calendars, availability, bookings), guide pricing, the booking copies and
 * the V33 data migration.
 */
class OptionCapacityGuideDropoffIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testopt01";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private PublicFormController form;

	private String categoryId;

	private LocalDate day;

	private String productId;

	/** "Small group": 2 seats a day, guide not included (30), drop-off by address. */
	private String small;

	/** "Big group": 5 seats a day, guide included (en, fr), drop-off same as pickup. */
	private String big;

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
				VALUES (?, ?, 'Opt Tours', 'https://opt-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		user("owner@example.com", Role.OWNER);
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", product(OPTIONS)));
		this.productId = product.get("id").asString();
		this.small = product.get("options").get(0).get("id").asString();
		this.big = product.get("options").get(1).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void eachOptionKeepsItsCapacityGuideAndDropoff() throws Exception {
		JsonNode product = ok(loggedIn("owner@example.com").get("/api/products/" + this.productId));
		JsonNode small = product.get("options").get(0);
		assertThat(small.get("capacity").toString()).isEqualTo("{\"minPeople\":1,\"maxPeople\":4,\"seatsPerDay\":2}");
		JsonNode guide = small.get("guide");
		assertThat(guide.get("provided").asBoolean()).isTrue();
		assertThat(guide.get("type").asString()).isEqualTo("local");
		assertThat(guide.get("languages").toString()).isEqualTo("[\"en\",\"other\"]");
		assertThat(guide.get("otherLanguage").asString()).isEqualTo("Tamazight");
		assertThat(guide.get("included").asBoolean()).isFalse();
		assertThat(guide.get("price").decimalValue()).isEqualByComparingTo("30");
		assertThat(small.get("dropoff").toString())
			.isEqualTo("{\"mode\":\"other\",\"place\":null,\"address\":\"Riad Yasmine, Medina\"}");
		JsonNode big = product.get("options").get(1);
		assertThat(big.get("capacity").get("seatsPerDay").asInt()).isEqualTo(5);
		assertThat(big.get("guide").get("included").asBoolean()).isTrue();
		assertThat(big.get("guide").get("price").isNull()).isTrue();
		assertThat(big.get("dropoff").get("mode").asString()).isEqualTo("samePickup");
		// The product-level capacity is passed through; left out = the first option's.
		assertThat(product.get("capacity").get("seatsPerDay").asInt()).isEqualTo(2);
		// The list shows the seats of all options together.
		JsonNode list = ok(loggedIn("owner@example.com").get("/api/products"));
		assertThat(list.get("items").get(0).get("seatsPerDay").asInt()).isEqualTo(7);
	}

	@Test
	void badCapacityGuideAndDropoffGiveReasonsWithTheirPath() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/products", product("""
				[{"name":"A tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "capacity":{"minPeople":3,"maxPeople":2,"seatsPerDay":1},
				  "guide":{"provided":true,"type":"pilot","languages":["en","other","de"],"included":false},
				  "dropoff":{"mode":"samePickup"}},
				 {"name":"B tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "capacity":{"minPeople":1,"maxPeople":1000,"seatsPerDay":10001},
				  "guide":{"provided":true,"type":"driver","languages":[],"included":null},
				  "dropoff":{"mode":"other","address":"Here","place":{"name":"There","lat":1,"lng":1}}},
				 {"name":"C tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "guide":{"provided":true,"type":"certified","languages":["other"],"included":true},
				  "dropoff":{"mode":"other","place":{"name":"","lat":95,"lng":1}}}]"""));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("options[0].capacity.maxPeople: at least minPeople",
				"options[0].capacity.seatsPerDay: at least minPeople",
				"options[0].guide.type: one of driver, local, certified, cookingInstructor",
				"options[0].guide.languages: each one of en, fr, es, it, ar, other",
				"options[0].guide.price: required when the guide is not included (0 or more)",
				"options[0].dropoff.mode: pickup is off", "options[1].capacity.maxPeople: 1 to 999",
				"options[1].capacity.seatsPerDay: 1 to 10000", "options[1].guide.languages: at least one",
				"options[1].guide.included: true or false",
				"options[1].dropoff: a map place or an address (one, not both)", "options[2].capacity: required",
				"options[2].guide.otherLanguage: 1 to 40 characters", "options[2].dropoff.place.name: 1 to 80 characters",
				"options[2].dropoff.place.lat: -90 to 90");
		// The guide extra type is gone.
		HttpResponse<String> extra = owner.post("/api/products", product(OPTIONS).replace("\"faqs\":[]",
				"\"extras\":[{\"name\":\"Guide\",\"type\":\"guide\",\"pricing\":\"perGroup\",\"price\":30}]"));
		assertThat(extra.body()).contains("extras[0].type: one of food_drinks, accommodation, transport, experience, fees, other");
		// Not provided: the rest is dropped.
		JsonNode none = created(owner.post("/api/products", product("""
				[{"name":"A tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
				  "capacity":{"minPeople":1,"maxPeople":2,"seatsPerDay":3},
				  "guide":{"provided":false,"type":"local","languages":["en"],"included":false,"price":5}}]""")
			.replace("Ourika valley", "Other valley")));
		assertThat(none.get("options").get(0).get("guide").toString()).isEqualTo("{\"provided\":false,\"type\":null,"
				+ "\"languages\":[],\"otherLanguage\":null,\"included\":null,\"price\":null}");
		assertThat(none.get("options").get(0).get("dropoff").get("mode").asString()).isEqualTo("none");
	}

	@Test
	void seatsAreCountedPerOption() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Small group: 2 seats, both taken.
		created(owner.post("/api/bookings", manual(this.small, 2, null)));
		JsonNode smallDay = calendarDay(owner, this.small);
		assertThat(smallDay.get("seatsTaken").asInt()).isEqualTo(2);
		assertThat(smallDay.get("seatsLimit").asInt()).isEqualTo(2);
		assertThat(smallDay.get("full").asBoolean()).isTrue();
		JsonNode bigDay = calendarDay(owner, this.big);
		assertThat(bigDay.get("seatsTaken").asInt()).isZero();
		assertThat(bigDay.get("seatsLimit").asInt()).isEqualTo(5);
		// The calendar answer says which option it is (left out = the first).
		JsonNode calendar = ok(owner.get("/api/products/" + this.productId + "/calendar?from=" + this.day + "&to="
				+ this.day));
		assertThat(calendar.get("optionId").asString()).isEqualTo(this.small);
		assertThat(calendar.get("seatsPerDay").asInt()).isEqualTo(2);
		assertError(owner.get("/api/products/" + this.productId + "/calendar?optionId=" + UUID.randomUUID()), 400,
				"invalid_range");

		// Bookings: the small group is full, the big group is not.
		assertError(owner.post("/api/bookings", manual(this.small, 1, null)), 409, "not_enough_seats");
		created(owner.post("/api/bookings", manual(this.big, 5, null)));
		// People per booking: the option's (small: 4 at most).
		HttpResponse<String> tooMany = owner.post("/api/bookings/quote", manual(this.small, 5, null));
		assertThat(tooMany.body()).contains("people: at most 4 people");

		// Public availability: per option status and seats left.
		JsonNode open = availabilityDay();
		assertThat(open.get("status").asString()).isEqualTo("full");
		assertThat(open.get("options").get(this.small).get("status").asString()).isEqualTo("full");
		assertThat(open.get("options").get(this.big).get("status").asString()).isEqualTo("full");
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE option_id = ?::uuid", this.big);
		JsonNode reopened = availabilityDay();
		assertThat(reopened.get("status").asString()).isEqualTo("open");
		assertThat(reopened.get("options").get(this.big).get("seatsLeft").asInt()).isEqualTo(5);
		assertThat(reopened.get("prices").has(this.big)).isTrue();
		assertThat(reopened.get("prices").has(this.small)).isFalse();

		// Main calendar: one line per option.
		JsonNode main = ok(owner.get("/api/calendar?from=" + this.day + "&to=" + this.day + "&productId="
				+ this.productId));
		JsonNode lines = main.get("days").get(0).get("products");
		assertThat(lines).hasSize(2);
		assertThat(lines.get(0).get("optionId").asString()).isEqualTo(this.small);
		assertThat(lines.get(0).get("optionName").asString()).isEqualTo("Small group");
		assertThat(lines.get(0).get("full").asBoolean()).isTrue();
		assertThat(lines.get(1).get("full").asBoolean()).isFalse();
		assertThat(main.get("days").get(0).get("fullProducts").asInt()).isEqualTo(1);
		assertThat(main.get("days").get(0).get("busiest").get("optionId").asString()).isEqualTo(this.small);
	}

	@Test
	void dayChangesArePerOption() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String path = "/api/products/" + this.productId + "/calendar/days";
		JsonNode changed = ok(owner.put(path, """
				{"dates":["%s"],"seatsLimit":9,"optionIds":["%s"]}""".formatted(this.day, this.big)));
		assertThat(changed.get("optionId").asString()).isEqualTo(this.big);
		assertThat(calendarDay(owner, this.big).get("seatsLimit").asInt()).isEqualTo(9);
		assertThat(calendarDay(owner, this.small).get("seatsLimit").asInt()).isEqualTo(2);
		// No optionIds: every option.
		ok(owner.put(path, "{\"dates\":[\"%s\"],\"active\":false}".formatted(this.day)));
		assertThat(calendarDay(owner, this.small).get("active").asBoolean()).isFalse();
		assertThat(calendarDay(owner, this.big).get("active").asBoolean()).isFalse();
		assertThat(calendarDay(owner, this.big).get("seatsLimit").asInt()).isEqualTo(9);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_day_overrides", Integer.class))
			.isEqualTo(2);
		// Reset one option.
		owner.delete(path, "{\"dates\":[\"%s\"],\"optionIds\":[\"%s\"]}".formatted(this.day, this.small));
		assertThat(calendarDay(owner, this.small).get("active").asBoolean()).isTrue();
		assertThat(calendarDay(owner, this.big).get("active").asBoolean()).isFalse();
		assertError(owner.put(path, "{\"dates\":[\"%s\"],\"active\":true,\"optionIds\":[\"%s\"]}"
			.formatted(this.day, UUID.randomUUID())), 400, "invalid_day_change");
	}

	@Test
	void theGuideIsAddedPerBookingAndCopiedWithTheDropoff() throws Exception {
		Client visitor = client();
		// Not included: added only when asked, +30 per booking.
		JsonNode withGuide = booking(reference(visitor.post("/api/public/requests", request(this.small, 2, true))));
		assertThat(withGuide.get("total").decimalValue()).isEqualByComparingTo("70"); // 2 x 20 + 30
		assertThat(withGuide.get("price").get("guidePrice").decimalValue()).isEqualByComparingTo("30");
		assertThat(withGuide.get("guide").get("type").asString()).isEqualTo("local");
		assertThat(withGuide.get("guide").get("languages").toString()).isEqualTo("[\"en\",\"other\"]");
		assertThat(withGuide.get("dropoff").get("address").asString()).isEqualTo("Riad Yasmine, Medina");
		assertThat(withGuide.get("cardText").asString()).contains("Guide: Local guide (English, Tamazight), 30.00 EUR",
				"Drop-off: Riad Yasmine, Medina");
		this.jdbc.update("DELETE FROM bookings");
		JsonNode without = booking(reference(visitor.post("/api/public/requests", request(this.small, 2, null))));
		assertThat(without.get("guide").isNull()).isTrue();
		assertThat(without.get("price").get("guidePrice").isNull()).isTrue();
		assertThat(without.get("total").decimalValue()).isEqualByComparingTo("40");
		// Included: always copied, no price.
		JsonNode included = booking(reference(visitor.post("/api/public/requests", request(this.big, 1, null))));
		assertThat(included.get("guide").get("included").asBoolean()).isTrue();
		assertThat(included.get("guide").get("price").isNull()).isTrue();
		assertThat(included.get("total").decimalValue()).isEqualByComparingTo("20");
		assertThat(included.get("dropoff").get("mode").asString()).isEqualTo("samePickup");
		assertThat(included.get("cardText").asString()).contains("Guide: Certified guide (English, French), included",
				"Drop-off: Same as pickup");
		// The form's public option shows them.
		JsonNode options = ok(visitor.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("product")
			.get("options");
		assertThat(options.get(0).get("guide").get("price").decimalValue()).isEqualByComparingTo("30");
		assertThat(options.get(0).get("capacity").toString()).isEqualTo("{\"minPeople\":1,\"maxPeople\":4}");
		assertThat(options.get(1).get("dropoff").get("mode").asString()).isEqualTo("samePickup");

		// Edit in the back office: left out = the copy stays, even when the product changes.
		this.jdbc.update("DELETE FROM bookings");
		Client owner = loggedIn("owner@example.com");
		JsonNode manual = created(owner.post("/api/bookings", manual(this.small, 1, true)));
		String id = manual.get("id").asString();
		assertThat(manual.get("total").decimalValue()).isEqualByComparingTo("50");
		this.jdbc.update("UPDATE products SET options = jsonb_set(options, '{0,guides,0,price}', '99')");
		JsonNode edited = ok(owner.put("/api/bookings/" + id, manual(this.small, 2, null)));
		assertThat(edited.get("guide").get("price").decimalValue()).isEqualByComparingTo("30");
		assertThat(edited.get("total").decimalValue()).isEqualByComparingTo("70");
		JsonNode dropped = ok(owner.put("/api/bookings/" + id, manual(this.small, 2, false)));
		assertThat(dropped.get("guide").isNull()).isTrue();
		assertThat(dropped.get("total").decimalValue()).isEqualByComparingTo("40");
	}

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingService bookingService;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	private String requestWithGuide(String optionId, int adults, String guide) {
		return request(optionId, adults, null).replace("\"website\":\"\"", "\"guide\":" + guide + ",\"website\":\"\"");
	}

	@Test
	void theClientPicksOneGuideLanguage() throws Exception {
		Client visitor = client();
		// Paid guide: the chosen language (owner, 2026-12-30: one), its price once per booking.
		JsonNode paid = booking(reference(visitor.post("/api/public/requests",
				requestWithGuide(this.small, 2, "{\"languages\":[\"other\"]}"))));
		assertThat(paid.get("guide").get("languages").toString()).isEqualTo("[\"other\"]");
		assertThat(paid.get("guide").get("otherLanguage").asString()).isEqualTo("Tamazight");
		assertThat(paid.get("price").get("guidePrice").decimalValue()).isEqualByComparingTo("30");
		assertThat(paid.get("total").decimalValue()).isEqualByComparingTo("70");
		// The emails show "Local guide: ...".
		String text = ma.atlaswings.backoffice.booking.ReceiptEmail.text(this.bookingEmails
			.receipt(this.bookingService.forEmail(UUID.fromString(paid.get("id").asString())), false));
		assertThat(text).contains("Local guide: Tamazight");
		String html = ma.atlaswings.backoffice.booking.ReceiptEmail.html(this.bookingEmails
			.receipt(this.bookingService.forEmail(UUID.fromString(paid.get("id").asString())), true));
		assertThat(html).contains("Local guide: Tamazight");
		this.jdbc.update("DELETE FROM bookings");
		JsonNode one = booking(reference(visitor.post("/api/public/requests",
				requestWithGuide(this.small, 1, "{\"languages\":[\"en\"]}"))));
		assertThat(one.get("guide").get("languages").toString()).isEqualTo("[\"en\"]");
		assertThat(one.get("guide").get("otherLanguage").isNull()).isTrue();
		assertThat(one.get("cardText").asString()).contains("Guide: Local guide (English), 30.00 EUR");

		// Included guide: the chosen language, no price.
		this.jdbc.update("DELETE FROM bookings");
		JsonNode included = booking(reference(visitor.post("/api/public/requests",
				requestWithGuide(this.big, 1, "{\"languages\":[\"fr\"]}"))));
		assertThat(included.get("guide").get("languages").toString()).isEqualTo("[\"fr\"]");
		assertThat(included.get("guide").get("included").asBoolean()).isTrue();
		assertThat(included.get("total").decimalValue()).isEqualByComparingTo("20");

		// One, offered; two are refused (owner, 2026-12-30); an option without a guide refuses it.
		this.form.clearLimits();
		for (String wrong : new String[] { "{\"languages\":[]}", "{\"languages\":[\"en\",\"other\"]}",
				"{\"languages\":[\"en\",\"other\",\"fr\"]}",
				"{\"languages\":[\"de\"]}", "{\"languages\":[\"fr\"]}" }) {
			HttpResponse<String> bad = visitor.post("/api/public/requests", requestWithGuide(this.small, 1, wrong));
			assertError(bad, 400, "invalid_request");
			assertThat(JSON.readTree(bad.body()).get("reasons").get("guide").asString()).as(wrong)
				.isEqualTo("invalid_languages");
		}
		HttpResponse<String> junk = visitor.post("/api/public/requests", requestWithGuide(this.small, 1, "\"yes\""));
		assertThat(JSON.readTree(junk.body()).get("reasons").get("guide").asString()).isEqualTo("invalid");

		// The back office takes guideLanguages too.
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> staffBad = owner.post("/api/bookings", manual(this.small, 1, null)
			.replace("\"customer\"", "\"guideLanguages\":[\"it\"],\"customer\""));
		assertError(staffBad, 400, "invalid_booking");
		assertThat(staffBad.body()).contains("guideLanguages: each one of en, other");
		JsonNode staff = created(owner.post("/api/bookings", manual(this.small, 1, null)
			.replace("\"customer\"", "\"guideLanguages\":[\"en\"],\"customer\"")));
		assertThat(staff.get("guide").get("languages").toString()).isEqualTo("[\"en\"]");
		assertThat(staff.get("total").decimalValue()).isEqualByComparingTo("50");

		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(jsonb_set(options, '{0,guide}', '{"provided":false,"languages":[]}'),
				  '{0,guides}', '[]')""");
		HttpResponse<String> none = visitor.post("/api/public/requests",
				requestWithGuide(this.small, 1, "{\"languages\":[\"en\"]}"));
		assertThat(JSON.readTree(none.body()).get("reasons").get("guide").asString()).isEqualTo("not_offered");
	}

	@Test
	void aGuideCanOnlyBeAddedWhenTheOptionHasOne() throws Exception {
		Client owner = loggedIn("owner@example.com");
		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(jsonb_set(options, '{0,guide}', '{"provided":false,"languages":[]}'),
				  '{0,guides}', '[]')""");
		HttpResponse<String> bad = owner.post("/api/bookings", manual(this.small, 1, true));
		assertError(bad, 400, "invalid_booking");
		assertThat(bad.body()).contains("guide: this option has no guide");
		HttpResponse<String> form = client().post("/api/public/requests", request(this.small, 1, true));
		assertError(form, 400, "invalid_request");
		assertThat(JSON.readTree(form.body()).get("reasons").get("guide").asString()).isEqualTo("not_offered");
	}

	@Test
	void theV33MigrationMovesCapacityAndTheGuideExtraIntoEachOption() throws Exception {
		// Make the product look like before V33: no option capacity/guide/dropoff, a guide extra.
		this.jdbc.update("""
				UPDATE products SET min_people = 2, max_people = 6, seats_per_day = 12,
				  options = (SELECT jsonb_agg(o - 'capacity' - 'guide' - 'guides' - 'dropoff') FROM jsonb_array_elements(options) o),
				  extras = '[{"id":"6f1e0c2a-1111-4111-8111-111111111111","name":"Guide","type":"guide",
				              "pricing":"perGroup","price":45.5,"peopleTypePrices":null},
				             {"id":"6f1e0c2a-2222-4222-8222-222222222222","name":"Quad","type":"other",
				              "pricing":"perPerson","price":25,"peopleTypePrices":null}]'::jsonb""");
		try (Connection connection = this.dataSource.getConnection()) {
			new V33__option_capacity_guide_dropoff().migrate(new Context() {

				@Override
				public Configuration getConfiguration() {
					return null;
				}

				@Override
				public Connection getConnection() {
					return connection;
				}

			});
		}
		JsonNode product = ok(loggedIn("owner@example.com").get("/api/products/" + this.productId));
		for (JsonNode option : product.get("options")) {
			assertThat(option.get("capacity").toString())
				.isEqualTo("{\"minPeople\":2,\"maxPeople\":6,\"seatsPerDay\":12}");
			JsonNode guide = option.get("guide");
			assertThat(guide.get("provided").asBoolean()).isTrue();
			assertThat(guide.get("type").asString()).isEqualTo("local");
			assertThat(guide.get("languages")).isEmpty();
			assertThat(guide.get("included").asBoolean()).isFalse();
			assertThat(guide.get("price").decimalValue()).isEqualByComparingTo("45.5");
			assertThat(option.get("dropoff").get("mode").asString()).isEqualTo("none");
		}
		assertThat(product.get("extras")).hasSize(1);
		assertThat(product.get("extras").get(0).get("name").asString()).isEqualTo("Quad");
		// Running it again changes nothing.
		String before = this.jdbc.queryForObject("SELECT options::text FROM products", String.class);
		try (Connection connection = this.dataSource.getConnection()) {
			new V33__option_capacity_guide_dropoff().migrate(new Context() {

				@Override
				public Configuration getConfiguration() {
					return null;
				}

				@Override
				public Connection getConnection() {
					return connection;
				}

			});
		}
		assertThat(this.jdbc.queryForObject("SELECT options::text FROM products", String.class)).isEqualTo(before);
	}

	// ---------------------------------------------------------------- helpers

	private static final String OPTIONS = """
			[{"name":"Small group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
			  "capacity":{"minPeople":1,"maxPeople":4,"seatsPerDay":2},
			  "guide":{"provided":true,"type":"local","languages":["other","en","en"],"otherLanguage":" Tamazight ",
			           "included":false,"price":30},
			  "dropoff":{"mode":"other","address":" Riad Yasmine, Medina "}},
			 {"name":"Big group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}],
			  "capacity":{"minPeople":1,"maxPeople":5,"seatsPerDay":5},
			  "guide":{"provided":true,"type":"certified","languages":["fr","en"],"included":true,"price":10},
			  "pickup":{"mode":"places","places":[{"name":"Medina","lat":31.6258,"lng":-7.9892}]},
			  "dropoff":{"mode":"samePickup"}}]""";

	private String product(String options) {
		return """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":%s,"faqs":[]}""".formatted(this.categoryId, options);
	}

	private String manual(String optionId, int adults, Boolean guide) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":%d},
				 %s"customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(this.productId,
				optionId, this.day, adults, (guide != null) ? "\"guide\":" + guide + "," : "");
	}

	private String request(String optionId, int adults, Boolean guide) {
		String pickup = optionId.equals(this.big) ? "\"pickup\":{\"placeId\":\"" + placeId() + "\"}," : "";
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, optionId, this.day, adults, pickup,
					(guide != null) ? "\"guide\":" + guide + "," : "", Instant.now().minusSeconds(60));
	}

	private String placeId() {
		return this.jdbc.queryForObject("SELECT options -> 1 -> 'pickup' -> 'places' -> 0 ->> 'id' FROM products",
				String.class);
	}

	private JsonNode calendarDay(Client client, String optionId) throws Exception {
		return ok(client.get("/api/products/" + this.productId + "/calendar?optionId=" + optionId + "&from=" + this.day
				+ "&to=" + this.day)).get("days").get(0);
	}

	private JsonNode availabilityDay() throws Exception {
		JsonNode availability = ok(client().get("/api/public/availability?brand=" + BRAND + "&product="
				+ this.productId + "&month=" + java.time.YearMonth.from(this.day)));
		for (JsonNode d : availability.get("days")) {
			if (d.get("date").asString().equals(this.day.toString())) {
				return d;
			}
		}
		throw new AssertionError("no day");
	}

	private JsonNode booking(String reference) throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode list = ok(owner.get("/api/bookings?search=" + reference));
		return ok(owner.get("/api/bookings/" + list.get("items").get(0).get("id").asString()));
	}

	private static String reference(HttpResponse<String> response) {
		return created(response).get("reference").asString();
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
