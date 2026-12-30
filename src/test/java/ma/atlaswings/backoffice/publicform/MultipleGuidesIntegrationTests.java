package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.product.OptionDefaults;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Several guides per option (owner, 2026-12-30, design/multiple-guides): the hub's list, old data and the hub and
 * form of before, the client's pick, prices, the booking's copy, the staff pick and the texts.
 */
class MultipleGuidesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testguides";

	@Autowired
	private PublicFormController form;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingService bookingService;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	private String categoryId;

	private LocalDate day;

	private String productId;

	private String optionId;

	/** One option, the guide of before: local, en + fr, 30 per booking. */
	private static final String OLD_GUIDE = """
			"guide":{"provided":true,"type":"local","languages":["en","fr"],"included":false,"price":30}""";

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
				VALUES (?, ?, 'Guide Tours', 'https://guide-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		user("owner@example.com", Role.OWNER);
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", product(option(null, OLD_GUIDE))));
		this.productId = product.get("id").asString();
		this.optionId = product.get("options").get(0).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void theGuideOfBeforeIsOneGuideWithAFixedId() throws Exception {
		String fixed = OptionDefaults.oldGuideId(UUID.fromString(this.optionId)).toString();
		JsonNode option = hubOption();
		assertThat(option.get("guides").toString()).isEqualTo("[{\"id\":\"" + fixed + "\",\"active\":true,\"name\":null,"
				+ "\"type\":\"local\",\"languages\":[\"en\",\"fr\"],\"otherLanguage\":null,\"included\":false,"
				+ "\"price\":30.0,\"extra\":null}]");
		assertThat(option.get("guide").get("provided").asBoolean()).isTrue();
		// Stored before (no "guides"): filled on read, the same id every time.
		this.jdbc.update("UPDATE products SET options = (SELECT jsonb_agg(o - 'guides') FROM jsonb_array_elements(options) o)");
		assertThat(this.jdbc.queryForObject("SELECT options -> 0 ? 'guides' FROM products", Boolean.class)).isFalse();
		assertThat(hubOption().get("guides").get(0).get("id").asString()).isEqualTo(fixed);
		assertThat(hubOption().get("guides").get(0).get("id").asString()).isEqualTo(fixed);
		JsonNode publicOption = publicOption();
		assertThat(publicOption.get("guides").toString()).isEqualTo("[{\"id\":\"" + fixed + "\",\"name\":null,"
				+ "\"type\":\"local\",\"languages\":[\"en\",\"fr\"],\"otherLanguage\":null,\"included\":false,"
				+ "\"price\":30.0,\"extra\":null}]");
		// The old public shapes still work on it.
		JsonNode booked = booking(reference(client().post("/api/public/requests", request("true"))));
		assertThat(booked.get("guide").get("id").asString()).isEqualTo(fixed);
		assertThat(booked.get("guide").get("languages").toString()).isEqualTo("[\"en\",\"fr\"]");
		assertThat(booked.get("total").decimalValue()).isEqualByComparingTo("70");
		// No guide at all: an empty list.
		ok(loggedIn("owner@example.com").put("/api/products/" + this.productId,
				product(option(this.optionId, "\"guides\":[{\"id\":\"" + fixed + "\",\"active\":false,"
						+ "\"type\":\"local\",\"languages\":[\"en\"],\"included\":true}]"))));
		assertThat(publicOption().get("guides").toString()).isEqualTo("[]");
		assertThat(publicOption().get("guide").get("provided").asBoolean()).isFalse();
	}

	@Test
	void theHubSavesTheListInOrderWithNoDelete() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String fixed = OptionDefaults.oldGuideId(UUID.fromString(this.optionId)).toString();
		JsonNode saved = ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, guides(fixed)))));
		JsonNode guides = saved.get("options").get(0).get("guides");
		assertThat(guides).hasSize(3);
		assertThat(guides.get(0).get("id").asString()).isEqualTo(fixed);
		assertThat(guides.get(1).get("name").asString()).isEqualTo("Salma");
		assertThat(guides.get(1).get("id").asString()).isNotBlank();
		assertThat(guides.get(2).get("extra").asString()).isEqualTo("Teaches you how to cook a tagine");
		assertThat(guides.get(2).get("price").isNull()).isTrue();
		// "guide" = the default: the first active included one (Youssef).
		JsonNode guide = saved.get("options").get(0).get("guide");
		assertThat(guide.get("type").asString()).isEqualTo("cookingInstructor");
		assertThat(guide.get("included").asBoolean()).isTrue();
		// The ids stay on the next save; a stored one left out is refused (turn it off instead).
		String salma = guides.get(1).get("id").asString();
		String youssef = guides.get(2).get("id").asString();
		String withIds = guides(fixed).replace("{\"active\":true,\"name\":\" Salma \"", "{\"id\":\"" + salma
				+ "\",\"active\":true,\"name\":\" Salma \"").replace("{\"name\":\"Youssef\"", "{\"id\":\"" + youssef
						+ "\",\"name\":\"Youssef\"");
		JsonNode again = ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, withIds))));
		assertThat(again.get("options").get(0).get("guides").toString()).isEqualTo(guides.toString());
		HttpResponse<String> missing = owner.put("/api/products/" + this.productId, product(option(this.optionId,
				"\"guides\":[{\"id\":\"" + fixed + "\",\"type\":\"local\",\"languages\":[\"en\"],\"included\":true}]")));
		assertError(missing, 400, "invalid_product");
		assertThat(missing.body()).contains("options[0].guides: guide " + salma + " is missing (turn it off instead)",
				"options[0].guides: guide " + youssef + " is missing");
		// The field rules, with their paths.
		HttpResponse<String> bad = owner.put("/api/products/" + this.productId, product(option(this.optionId, """
				"guides":[{"id":"%s","name":"%s","type":"pilot","languages":[],"included":false},
				  {"id":"%s","type":"local","languages":["en"],"included":true,"extra":"%s"},
				  {"id":"%s","type":"local","languages":["en"],"included":true},
				  {"id":"%s","type":"local","languages":["en"],"included":true}]"""
			.formatted(fixed, "n".repeat(61), salma, "e".repeat(81), youssef, salma))));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("options[0].guides[0].name: 60 characters at most",
				"options[0].guides[0].type: one of", "options[0].guides[0].languages: at least one",
				"options[0].guides[0].price: required when the guide is not included",
				"options[0].guides[1].extra: 80 characters at most", "options[0].guides[3].id: used twice");
		// The 3 stored ones + 8 new = 11.
		StringBuilder eleven = new StringBuilder("\"guides\":[");
		for (int i = 0; i < 11; i++) {
			String id = (i == 0) ? fixed : (i == 1) ? salma : (i == 2) ? youssef : null;
			eleven.append((i > 0) ? "," : "").append("{").append((id != null) ? "\"id\":\"" + id + "\"," : "")
				.append("\"type\":\"local\",\"languages\":[\"en\"],\"included\":true}");
		}
		assertThat(owner.put("/api/products/" + this.productId, product(option(this.optionId, eleven + "]"))).body())
			.contains("options[0].guides: at most 10");
		// Duplicating an option: its guides without ids get new ones.
		String duplicate = product(option(null, guides(null).replace("{\"id\":\"null\",", "{")))
			.replace("Ourika valley", "Ourika copy");
		JsonNode copy = created(owner.post("/api/products", duplicate));
		assertThat(copy.get("options").get(0).get("guides").get(1).get("id").asString()).isNotEqualTo(salma);
	}

	@Test
	void theHubOfBeforeChangesOnlyTheDefaultGuide() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String fixed = OptionDefaults.oldGuideId(UUID.fromString(this.optionId)).toString();
		JsonNode stored = ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, guides(fixed)))))
			.get("options").get(0).get("guides");
		// The live hub reads "guide" and saves it back with another edit: nothing changes on the guides.
		JsonNode read = hubOption();
		String old = "\"guide\":" + read.get("guide").toString();
		JsonNode back = ok(owner.put("/api/products/" + this.productId,
				product(option(this.optionId, old)).replace("Ourika valley", "Ourika valley tour")));
		assertThat(back.get("name").asString()).isEqualTo("Ourika valley tour");
		assertThat(back.get("options").get(0).get("guides")).isEqualTo(stored);
		// An old save of "guide" changes the default one (Youssef) only.
		ok(owner.put("/api/products/" + this.productId, product(option(this.optionId,
				"\"guide\":{\"provided\":true,\"type\":\"cookingInstructor\",\"languages\":[\"fr\"],\"included\":false,"
						+ "\"price\":55}"))));
		JsonNode changed = hubOption().get("guides");
		assertThat(changed.get(0)).isEqualTo(stored.get(0));
		assertThat(changed.get(1)).isEqualTo(stored.get(1));
		assertThat(changed.get(2).get("price").decimalValue()).isEqualByComparingTo("55");
		assertThat(changed.get(2).get("name").asString()).isEqualTo("Youssef");
		assertThat(changed.get(2).get("extra").asString()).isEqualTo("Teaches you how to cook a tagine");
		// Now none is included: the default = the first active (the fixed one). {provided:false} turns it off.
		ok(owner.put("/api/products/" + this.productId,
				product(option(this.optionId, "\"guide\":{\"provided\":false,\"languages\":[]}"))));
		JsonNode off = hubOption().get("guides");
		assertThat(off.get(0).get("active").asBoolean()).isFalse();
		assertThat(off.get(1).get("active").asBoolean()).isTrue();
		assertThat(off).hasSize(3);
		// With "guides", "guide" is not read.
		JsonNode both = ok(owner.put("/api/products/" + this.productId, product(option(this.optionId,
				"\"guide\":{\"provided\":false,\"languages\":[]}," + guides(fixed).replace("{\"active\":true,\"name\":\" Salma \"",
						"{\"id\":\"" + off.get(1).get("id").asString() + "\",\"active\":true,\"name\":\" Salma \"")
					.replace("{\"name\":\"Youssef\"", "{\"id\":\"" + off.get(2).get("id").asString() + "\",\"name\":\"Youssef\"")))));
		assertThat(both.get("options").get(0).get("guides").get(0).get("active").asBoolean()).isTrue();
	}

	@Test
	void theClientPicksOneGuideAndPaysItsPrice() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String fixed = OptionDefaults.oldGuideId(UUID.fromString(this.optionId)).toString();
		JsonNode guides = ok(owner.put("/api/products/" + this.productId, product(option(this.optionId,
				guides(fixed).replace("\"name\":\"Youssef\",\"type\":\"cookingInstructor\",\"languages\":[\"fr\",\"ar\"],"
						+ "\"included\":true", "\"name\":\"Youssef\",\"type\":\"cookingInstructor\",\"languages\":[\"fr\",\"ar\"],"
								+ "\"included\":true,\"active\":false")))))
			.get("options").get(0).get("guides");
		String salma = guides.get(1).get("id").asString();
		String youssef = guides.get(2).get("id").asString();
		// The form gets the active guides only.
		assertThat(publicOption().get("guides")).hasSize(2);
		// Salma: one language, her price (40) once per booking; name and extra copied.
		JsonNode booked = booking(reference(client().post("/api/public/requests",
				request("{\"id\":\"" + salma + "\",\"languages\":[\"es\"]}"))));
		assertThat(booked.get("guide").get("id").asString()).isEqualTo(salma);
		assertThat(booked.get("guide").get("name").asString()).isEqualTo("Salma");
		assertThat(booked.get("guide").get("languages").toString()).isEqualTo("[\"es\"]");
		assertThat(booked.get("price").get("guidePrice").decimalValue()).isEqualByComparingTo("40");
		assertThat(booked.get("total").decimalValue()).isEqualByComparingTo("80");
		assertThat(booked.get("cardText").asString()).contains("Guide: Salma (Spanish), 40.00 EUR");
		// The list rows carry the same copy (owner, 2026-12-30: the list and the export read it).
		JsonNode row = ok(owner.get("/api/bookings?search=" + booked.get("reference").asString())).get("items").get(0);
		assertThat(row.get("guide")).isEqualTo(booked.get("guide"));
		// Refused: two languages, a language she doesn't speak, an inactive guide, an unknown id.
		this.form.clearLimits();
		String[][] wrong = { { "{\"id\":\"" + salma + "\",\"languages\":[\"en\",\"fr\"]}", "invalid_languages" },
				{ "{\"id\":\"" + salma + "\",\"languages\":[\"it\"]}", "invalid_languages" },
				{ "{\"id\":\"" + youssef + "\",\"languages\":[\"fr\"]}", "not_offered" },
				{ "{\"id\":\"" + UUID.randomUUID() + "\"}", "not_offered" },
				{ "{\"id\":\"nope\"}", "not_offered" } };
		for (String[] w : wrong) {
			HttpResponse<String> refused = client().post("/api/public/requests", request(w[0]));
			assertError(refused, 400, "invalid_request");
			assertThat(JSON.readTree(refused.body()).get("reasons").get("guide").asString()).as(w[0]).isEqualTo(w[1]);
		}
		// Youssef on and included: no pick = Youssef, free; a paid pick costs its own price.
		this.jdbc.update("DELETE FROM bookings");
		this.form.clearLimits();
		ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, guides(fixed)
			.replace("{\"active\":true,\"name\":\" Salma \"", "{\"id\":\"" + salma + "\",\"active\":true,\"name\":\" Salma \"")
			.replace("{\"name\":\"Youssef\"", "{\"id\":\"" + youssef + "\",\"name\":\"Youssef\"")))));
		JsonNode free = booking(reference(client().post("/api/public/requests", request(null))));
		assertThat(free.get("guide").get("id").asString()).isEqualTo(youssef);
		assertThat(free.get("guide").get("included").asBoolean()).isTrue();
		assertThat(free.get("guide").get("extra").asString()).isEqualTo("Teaches you how to cook a tagine");
		assertThat(free.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(free.get("cardText").asString())
			.contains("Guide: Youssef (French, Arabic), included · Teaches you how to cook a tagine");
		// true (the form of before) = the default guide = Youssef too.
		JsonNode old = booking(reference(client().post("/api/public/requests",
				request("true").replace("emma@example.com", "paul@example.com"))));
		assertThat(old.get("guide").get("id").asString()).isEqualTo(youssef);
		JsonNode paid = booking(reference(client().post("/api/public/requests",
				request("{\"id\":\"" + fixed + "\"}").replace("emma@example.com", "ines@example.com"))));
		assertThat(paid.get("guide").get("id").asString()).isEqualTo(fixed);
		assertThat(paid.get("total").decimalValue()).isEqualByComparingTo("70");
		// No language sent: a guide with several = all of them, as before.
		assertThat(paid.get("guide").get("languages").toString()).isEqualTo("[\"en\",\"fr\"]");
		// A guide with ONE language needs none sent: it is filled in.
		ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, guides(fixed)
			.replace("{\"active\":true,\"name\":\" Salma \"", "{\"id\":\"" + salma + "\",\"active\":true,\"name\":\" Salma \"")
			.replace("{\"name\":\"Youssef\"", "{\"id\":\"" + youssef + "\",\"name\":\"Youssef\"")
			.replace("\"languages\":[\"fr\",\"ar\"]", "\"languages\":[\"fr\"]")))));
		this.form.clearLimits();
		JsonNode onlyFrench = booking(reference(client().post("/api/public/requests",
				request("{\"id\":\"" + youssef + "\"}").replace("emma@example.com", "zoe@example.com"))));
		assertThat(onlyFrench.get("guide").get("languages").toString()).isEqualTo("[\"fr\"]");

		// The booking keeps its copy when the guide changes or is turned off later.
		ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, guides(fixed)
			.replace("{\"active\":true,\"name\":\" Salma \"", "{\"id\":\"" + salma + "\",\"active\":false,\"name\":\" Salma \"")
			.replace("{\"name\":\"Youssef\"", "{\"id\":\"" + youssef + "\",\"name\":\"Youssef\"")
			.replace("\"price\":40", "\"price\":99")))));
		JsonNode again = ok(owner.get("/api/bookings/" + free.get("id").asString()));
		assertThat(again.get("guide")).isEqualTo(free.get("guide"));
	}

	@Test
	void staffPickAGuideByIdAndOldCopiesStay() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String fixed = OptionDefaults.oldGuideId(UUID.fromString(this.optionId)).toString();
		JsonNode guides = ok(owner.put("/api/products/" + this.productId, product(option(this.optionId,
				guides(fixed).replace("\"included\":true", "\"included\":true,\"active\":false")))))
			.get("options").get(0).get("guides");
		String salma = guides.get(1).get("id").asString();
		String youssef = guides.get(2).get("id").asString();
		JsonNode staff = created(owner.post("/api/bookings", manual(2, "\"guideId\":\"" + salma + "\",")));
		assertThat(staff.get("guide").get("name").asString()).isEqualTo("Salma");
		assertThat(staff.get("total").decimalValue()).isEqualByComparingTo("80");
		HttpResponse<String> off = owner.post("/api/bookings", manual(2, "\"guideId\":\"" + youssef + "\","));
		assertError(off, 400, "invalid_booking");
		assertThat(off.body()).contains("guideId: not one of this option's active guides");
		assertThat(owner.post("/api/bookings", manual(2, "\"guideId\":\"" + salma + "\",\"guideLanguages\":[\"en\",\"fr\"],"))
			.body()).contains("guideLanguages: choose 1 language");
		// An old copy with two languages (before 2026-12-30) stays on an edit that doesn't touch the guide.
		String id = staff.get("id").asString();
		this.jdbc.update("""
				UPDATE bookings SET guide = '{"type":"local","languages":["en","fr"],"otherLanguage":null,
				  "included":false,"price":30.00}'::jsonb WHERE id = ?::uuid""", id);
		JsonNode edited = ok(owner.put("/api/bookings/" + id, manual(3, "")));
		// A list row: the old copy, and null for a booking without a guide.
		assertThat(ok(owner.get("/api/bookings?search=" + edited.get("reference").asString())).get("items").get(0)
			.get("guide").get("languages").toString()).isEqualTo("[\"en\",\"fr\"]");
		JsonNode none = created(owner.post("/api/bookings", manual(1, "\"guide\":false,")));
		assertThat(ok(owner.get("/api/bookings?search=" + none.get("reference").asString())).get("items").get(0)
			.get("guide").isNull()).isTrue();
		assertThat(edited.get("guide").get("languages").toString()).isEqualTo("[\"en\",\"fr\"]");
		assertThat(edited.get("guide").get("name").isNull()).isTrue();
		assertThat(edited.get("cardText").asString()).contains("Guide: Local guide (English, French), 30.00 EUR");
		// The emails and the receipt show the name and the extra.
		JsonNode cook = created(owner.post("/api/bookings", manual(1, "\"guideId\":\"" + salma + "\",")));
		ok(owner.put("/api/products/" + this.productId, product(option(this.optionId, guides(fixed)
			.replace("{\"active\":true,\"name\":\" Salma \"", "{\"id\":\"" + salma + "\",\"active\":true,\"name\":\" Salma \"")
			.replace("{\"name\":\"Youssef\"", "{\"id\":\"" + youssef + "\",\"name\":\"Youssef\"")
			.replace("\"included\":true", "\"included\":false,\"price\":25")))));
		JsonNode chef = created(owner.post("/api/bookings", manual(1, "\"guideId\":\"" + youssef + "\",\"guideLanguages\":[\"ar\"],")));
		var receipt = this.bookingEmails.receipt(this.bookingService.forEmail(UUID.fromString(chef.get("id").asString())),
				false);
		String text = ma.atlaswings.backoffice.booking.ReceiptEmail.text(receipt);
		assertThat(text).contains("Youssef: Arabic · Teaches you how to cook a tagine");
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.html(receipt)).contains("Youssef: Arabic");
		assertThat(ok(owner.get("/api/bookings/" + cook.get("id").asString())).get("guide").get("name").asString())
			.isEqualTo("Salma");
	}

	// ---------------------------------------------------------------- helpers

	/** Three guides: the fixed one (unnamed local, 30), Salma (4 languages, 40), Youssef (included, an extra). */
	private static String guides(String fixed) {
		return """
				"guides":[{"id":"%s","type":"local","languages":["en","fr"],"included":false,"price":30},
				  {"active":true,"name":" Salma ","type":"certified","languages":["en","fr","es","ar"],"included":false,"price":40,"extra":""},
				  {"name":"Youssef","type":"cookingInstructor","languages":["fr","ar"],"included":true,"extra":"Teaches you how to cook a tagine"}]"""
			.formatted(fixed);
	}

	private static String option(String id, String guide) {
		return """
				[{%s"name":"Cooking day","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				  "prices":[{"peopleType":"adult","price":20}],"capacity":{"minPeople":1,"maxPeople":6,"seatsPerDay":20},
				  %s}]""".formatted((id != null) ? "\"id\":\"" + id + "\"," : "", guide);
	}

	private String product(String options) {
		return """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":%s,"faqs":[]}""".formatted(this.categoryId, options);
	}

	private JsonNode hubOption() throws Exception {
		return ok(loggedIn("owner@example.com").get("/api/products/" + this.productId)).get("options").get(0);
	}

	private JsonNode publicOption() throws Exception {
		return ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId)).get("product")
			.get("options")
			.get(0);
	}

	private String manual(int adults, String more) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":%d},
				 %s"customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(this.productId,
				this.optionId, this.day, adults, more);
	}

	private String request(String guide) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":2},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, (guide != null) ? "\"guide\":" + guide + "," : "",
					Instant.now().minusSeconds(60));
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
