package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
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

/** The public booking form API: no login, real product, open days, requests, spam, limits, CORS. */
class PublicFormIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_test0001";

	@Autowired
	private PublicFormController controller;

	private LocalDate today;

	private UUID brandId;

	private String productId;

	private String groupOption;

	private String privateOption;

	private String categoryId;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.controller.clearLimits();
		this.today = LocalDate.now(ZoneId.of("Africa/Casablanca"));
		this.brandId = brand(BRAND, true);
		user("manager@example.com", Role.MANAGER);
		product(loggedIn("manager@example.com"), 6);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM calendar_rules");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id LIKE 'brand_test%'");
		this.jdbc.update("DELETE FROM channels WHERE NOT built_in");
	}

	@Test
	void formGivesTheBrandTheSettingsAndTheRealProductWithoutPrivateData() throws Exception {
		Client visitor = client();
		JsonNode form = ok(visitor.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId));
		assertThat(form.get("brand").get("id").asString()).isEqualTo(BRAND);
		assertThat(form.get("brand").get("name").asString()).isEqualTo("Test Tours");
		assertThat(form.get("brand").get("logoUrl").asString()).isEqualTo("/api/public/brands/" + BRAND + "/logo");
		assertThat(form.get("brand").get("websiteUrl").asString()).isEqualTo("https://test-tours.example");
		JsonNode settings = form.get("formSettings");
		assertThat(settings.get("dates").get("minNoticeHours").asInt()).isEqualTo(24);
		assertThat(settings.get("tickets").get("maxPerBooking").asInt()).isEqualTo(15);
		assertThat(settings.get("messagingApps")).hasSize(4);
		JsonNode product = form.get("product");
		assertThat(product.get("ref").asString()).isEqualTo(this.productId);
		assertThat(product.get("name").asString()).isEqualTo("Ourika valley day trip");
		assertThat(product.get("verified").asBoolean()).isTrue();
		assertThat(product.get("category").get("name").asString()).isEqualTo("Tours");
		assertThat(product.get("subCategory").get("name").asString()).isEqualTo("Day trips");
		assertThat(product.get("currency").asString()).isEqualTo("EUR");
		assertThat(product.get("priceFrom").decimalValue()).isEqualByComparingTo("20");
		assertThat(product.get("options")).hasSize(2);
		assertThat(product.get("options").get(0).get("tier").asString()).isEqualTo("CLASSIC");
		assertThat(product.get("options").get(0).get("startTimes").toString()).isEqualTo("[\"08:00\",\"09:30\"]");
		assertThat(product.get("options").get(0).get("prices").get(0).get("price").decimalValue())
			.isEqualByComparingTo("20");
		assertThat(product.get("peopleTypes")).hasSize(2);
		assertThat(product.get("peopleTypes").get(0).get("label").asString()).isEqualTo("Adult");
		assertThat(product.get("capacity").get("maxPeople").asInt()).isEqualTo(6);
		assertThat(product.get("extras")).hasSize(1);
		assertThat(product.get("payment").get("depositType").asString()).isEqualTo("percent");
		assertThat(product.get("pickup").get("available").asBoolean()).isTrue();
		assertThat(product.get("trustSignals")).isEmpty();
		// The product's trust signals: display order, label and description (unknown codes left out).
		this.jdbc.update("""
				UPDATE products SET trust_signals = '["local_guide","hotel_pickup","private_licensed","gone"]'::jsonb""");
		JsonNode signals = ok(visitor.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("product")
			.get("trustSignals");
		assertThat(signals.toString()).isEqualTo("[{\"code\":\"private_licensed\",\"label\":\"Private & Licensed\","
				+ "\"description\":\"Atlas Wings licensed private tours, no shared vehicles.\"},"
				+ "{\"code\":\"local_guide\",\"label\":\"Licensed Tour Guide\","
				+ "\"description\":\"Certified local experts for safe, authentic tours.\"},"
				+ "{\"code\":\"hotel_pickup\",\"label\":\"Door-to-Door\","
				+ "\"description\":\"Pickup and drop-off at your Marrakech hotel or riad.\"}]");
		// V37: the 3 removed codes are dropped from products, the rest stay in place.
		this.jdbc.update("""
				UPDATE products SET trust_signals = '["licensed_driver","local_guide","air_conditioned","small_group"]'::jsonb""");
		this.jdbc.execute(new String(java.nio.file.Files.readAllBytes(
				java.nio.file.Path.of("src/main/resources/db/migration/V37__remove_old_trust_signals.sql"))));
		assertThat(this.jdbc.queryForObject("SELECT trust_signals::text FROM products", String.class))
			.isEqualTo("[\"local_guide\"]");
		// Nothing private: no seats, no counts, no users, no update info.
		for (String key : new String[] { "seatsPerDay", "requestCount", "updatedBy", "updatedAt", "active",
				"highlights" }) {
			assertThat(form.toString()).as(key).doesNotContain("\"" + key + "\"");
		}
		// No session is made for a visitor.
		assertThat(visitor.cookie("SESSION")).isNull();
	}

	@Test
	void unknownMissingAndTurnedOffBrandsAndProductsGetTheRight4xx() throws Exception {
		Client visitor = client();
		assertError(visitor.get("/api/public/form?product=" + this.productId), 400, "brand_required");
		assertError(visitor.get("/api/public/form?brand=brand_nope&product=" + this.productId), 404,
				"brand_not_found");
		brand("brand_test0002", false);
		assertError(visitor.get("/api/public/form?brand=brand_test0002&product=" + this.productId), 410,
				"brand_inactive");

		assertError(visitor.get("/api/public/form?brand=" + BRAND), 400, "product_required");
		HttpResponse<String> unknown = visitor.get("/api/public/form?brand=" + BRAND + "&product=" + UUID.randomUUID());
		assertError(unknown, 404, "product_not_found");
		// The brand comes with product errors, so the form can still show it.
		assertThat(JSON.readTree(unknown.body()).get("brand").get("id").asString()).isEqualTo(BRAND);
		assertError(visitor.get("/api/public/form?brand=" + BRAND + "&product=not-a-uuid"), 404, "product_not_found");

		this.jdbc.update("UPDATE categories SET active = false WHERE parent_id IS NULL");
		assertError(visitor.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId), 410,
				"product_inactive");
		this.jdbc.update("UPDATE categories SET active = true");
		this.jdbc.update("UPDATE products SET active = false");
		assertError(visitor.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId), 410,
				"product_inactive");
		assertError(visitor.get("/api/public/availability?product=" + this.productId), 410, "product_inactive");
		assertError(visitor.post("/api/public/requests", request(this.today.plusDays(5), "09:30", "{\"adult\":2}")), 410,
				"product_inactive");
	}

	@Test
	void availabilityUsesTheSameRulesAsTheCalendars() throws Exception {
		LocalDate day = this.today.plusDays(10);
		LocalDate stopped = day.plusDays(1);
		LocalDate brandStopped = day.plusDays(2);
		LocalDate full = day.plusDays(3);
		LocalDate dayOff = day.plusDays(4);
		Client manager = loggedIn("manager@example.com");
		// Module 5: a 10% raise on day, a product stop, a brand stop. Day override: +5 EUR on day, one day off.
		rule("RAISE", "ALL", null, day, day, "percent", "10");
		rule("STOP", "PRODUCT", UUID.fromString(this.productId), stopped, stopped, null, null);
		rule("STOP", "BRAND", this.brandId, brandStopped, brandStopped, null, null);
		ok(manager.put("/api/products/" + this.productId + "/calendar/days",
				"{\"dates\":[\"" + day + "\"],\"price\":{\"direction\":\"raise\",\"type\":\"amount\",\"value\":5}}"));
		ok(manager.put("/api/products/" + this.productId + "/calendar/days",
				"{\"dates\":[\"" + dayOff + "\"],\"active\":false}"));
		// 6 seats a day per option (V34): manual bookings take them all in both options.
		for (String option : java.util.List.of(this.groupOption, this.privateOption)) {
			assertThat(manager.post("/api/bookings", """
					{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"08:00","people":{"adult":6},
					 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(this.productId,
					option, full)).statusCode()).isEqualTo(201);
		}

		Client visitor = client();
		String withBrand = "/api/public/availability?brand=" + BRAND + "&product=" + this.productId;
		String withoutBrand = "/api/public/availability?product=" + this.productId;
		assertThat(ok(visitor.get(withBrand)).get("currency").asString()).isEqualTo("EUR");
		assertThat(status(visitor, withBrand, this.today)).isEqualTo("closed"); // under 24 hours' notice
		JsonNode raised = day(visitor, withBrand, day);
		assertThat(raised.get("status").asString()).isEqualTo("open");
		// Adult 20: +10% = 22, then the day override +5 = 27. Child 10 -> 11 -> 16. Private adult 60 -> 66 -> 71.
		assertThat(raised.get("priceFrom").decimalValue()).isEqualByComparingTo("27");
		assertThat(raised.get("prices").get(this.groupOption).get("adult").decimalValue()).isEqualByComparingTo("27");
		assertThat(raised.get("prices").get(this.groupOption).get("child").decimalValue()).isEqualByComparingTo("16");
		assertThat(raised.get("prices").get(this.privateOption).get("adult").decimalValue())
			.isEqualByComparingTo("71");
		assertThat(status(visitor, withBrand, stopped)).isEqualTo("closed");
		assertThat(status(visitor, withBrand, brandStopped)).isEqualTo("closed");
		assertThat(status(visitor, withBrand, full)).isEqualTo("full");
		assertThat(status(visitor, withBrand, dayOff)).isEqualTo("closed");
		assertThat(day(visitor, withBrand, full).get("prices").isNull()).isTrue();
		assertThat(day(visitor, withBrand, full).get("options").get(this.groupOption).get("status").asString())
			.isEqualTo("full");
		// One option full, the other open: the day is open, with the open option's prices only.
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE option_id = ?::uuid", this.privateOption);
		JsonNode half = day(visitor, withBrand, full);
		assertThat(half.get("status").asString()).isEqualTo("open");
		assertThat(half.get("options").get(this.groupOption).get("status").asString()).isEqualTo("full");
		assertThat(half.get("options").get(this.privateOption).get("seatsLeft").asInt()).isEqualTo(6);
		assertThat(half.get("prices").has(this.groupOption)).isFalse();
		// Without the brand, its stop does not count.
		assertThat(status(visitor, withoutBrand, brandStopped)).isEqualTo("open");
		assertThat(ok(visitor.get(withoutBrand + "&month=" + YearMonth.from(full))).toString())
			.doesNotContain("seatsTaken", "seatsLimit");

		assertError(visitor.get("/api/public/availability?product=" + this.productId + "&month=2020-01"), 400,
				"invalid_month");
		assertError(visitor.get("/api/public/availability?product=" + this.productId + "&month="
				+ YearMonth.from(this.today).plusMonths(12)), 400, "invalid_month");
		assertError(visitor.get("/api/public/availability?product=" + this.productId + "&month=june"), 400,
				"invalid_month");
	}

	@Test
	void aRequestIsANewFormBookingPricedByTheServer() throws Exception {
		LocalDate day = this.today.plusDays(7);
		rule("RAISE", "ALL", null, day, day, "percent", "10");
		channel("Instagram", "instagram");
		Client visitor = client();
		// A price in the body is ignored.
		HttpResponse<String> sent = visitor.post("/api/public/requests", """
				{"productRef":"%s","productName":"Ourika (from the link)","brandId":"%s","optionId":"%s",
				 "channel":{"utm_source":"instagram","utm_medium":"instagram","utm_campaign":"summer",
				            "firstSeenAt":"2026-12-01T10:00:00Z","evil":"x"},
				 "date":"%s","time":"09:30","tickets":{"adult":2,"child":1,"infant":0},"total":1,
				 "fullName":"  Emma   Laurent ","phone":{"country":"FR","e164":"+33612345678"},
				 "email":" Emma@Example.com ","confirmEmail":"emma@example.com",
				 "messaging":{"app":"telegram","handle":"@emma"},"language":"fr",
				 "browser":{"language":"fr-FR","timeZone":"Europe/Paris"},
				 "website":"","startedAt":"%s"}""".formatted(this.productId, BRAND, this.groupOption, day,
				Instant.now().minusSeconds(60)));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		assertThat(reference).matches("AW-[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{5}");
		// No online payment asked: {reference, payment: null} (batch 11).
		assertThat(JSON.readTree(sent.body()).size()).isEqualTo(2);
		assertThat(JSON.readTree(sent.body()).get("payment").isNull()).isTrue();

		Client manager = loggedIn("manager@example.com");
		JsonNode list = ok(manager.get("/api/bookings?search=" + reference));
		assertThat(list.get("items")).hasSize(1);
		assertThat(list.get("items").get(0).get("seen").asBoolean()).isFalse();
		JsonNode booking = ok(manager.get("/api/bookings/" + list.get("items").get(0).get("id").asString()));
		assertThat(booking.get("status").asString()).isEqualTo("NEW");
		assertThat(booking.get("source").asString()).isEqualTo("FORM");
		assertThat(booking.path("createdBy").isNull() || booking.path("createdBy").isMissingNode()).isTrue();
		assertThat(booking.get("brand").get("name").asString()).isEqualTo("Test Tours");
		assertThat(booking.get("channel").get("name").asString()).isEqualTo("Instagram");
		assertThat(booking.get("customerName").asString()).isEqualTo("Emma Laurent");
		assertThat(booking.get("customer").get("email").asString()).isEqualTo("emma@example.com");
		// Adult 20 +10% = 22 x 2 = 44, child 11 = 55. Deposit 30% = 16.50.
		assertThat(booking.get("total").decimalValue()).isEqualByComparingTo("55");
		assertThat(booking.get("price").get("depositDue").decimalValue()).isEqualByComparingTo("16.50");
		assertThat(booking.get("startTime").asString()).isEqualTo("09:30");
		JsonNode details = booking.get("formDetails");
		assertThat(details.get("messaging").get("app").asString()).isEqualTo("telegram");
		assertThat(details.get("messaging").get("handle").asString()).isEqualTo("@emma");
		assertThat(details.get("language").asString()).isEqualTo("fr");
		assertThat(details.get("productName").asString()).isEqualTo("Ourika (from the link)");
		assertThat(details.get("tracking").get("utm_campaign").asString()).isEqualTo("summer");
		assertThat(details.get("tracking").has("evil")).isFalse();
		assertThat(details.get("browser").get("timeZone").asString()).isEqualTo("Europe/Paris");
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'BOOKING_CREATED' AND actor_id IS NULL AND target_id = ?",
				Integer.class, booking.get("id").asString()))
			.isEqualTo(1);

		// One option only: optionId may be left out. No tracking = Direct.
		this.jdbc.update("""
				UPDATE products SET options = jsonb_build_array(options -> 0)""");
		HttpResponse<String> direct = visitor.post("/api/public/requests",
				request(day, "08:00", "{\"adult\":1}").replace(",\"optionId\":\"" + this.groupOption + "\"", ""));
		assertThat(direct.statusCode()).as(direct.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("""
				SELECT c.code FROM bookings b JOIN channels c ON c.id = b.channel_id
				WHERE b.reference = ?""", String.class, JSON.readTree(direct.body()).get("reference").asString()))
			.isEqualTo("direct");
	}

	@Test
	void messagingIsOptionalButCheckedWhenSent() throws Exception {
		Client visitor = client();
		LocalDate day = this.today.plusDays(5);
		String withApp = request(day, "08:00", "{\"adult\":1}");
		String[] bodies = { withApp.replace("\"messaging\":{\"app\":\"whatsapp\",\"handle\":\"\"},", ""),
				withApp.replace("{\"app\":\"whatsapp\",\"handle\":\"\"}", "null"),
				withApp.replace("{\"app\":\"whatsapp\",\"handle\":\"\"}", "{\"app\":\"\",\"handle\":\"@emma\"}") };
		for (int i = 0; i < bodies.length; i++) {
			// Another email each time: no messaging and messaging null are the same request (one booking in 60 s).
			String body = bodies[i].replace("emma@example.com", "emma" + i + "@example.com");
			HttpResponse<String> sent = visitor.post("/api/public/requests", body);
			assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
			String details = this.jdbc.queryForObject("SELECT form_details::text FROM bookings WHERE reference = ?",
					String.class, JSON.readTree(sent.body()).get("reference").asString());
			assertThat(details).doesNotContain("messaging").contains("\"language\": \"en\"");
		}
		// The back office details still open, without a messaging app.
		Client manager = loggedIn("manager@example.com");
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings LIMIT 1", String.class);
		JsonNode booking = ok(manager.get("/api/bookings/" + id));
		assertThat(booking.get("formDetails").has("messaging")).isFalse();
		// When an app is sent, it is checked as before.
		assertThat(reasons(visitor.post("/api/public/requests",
				withApp.replace("\"app\":\"whatsapp\"", "\"app\":\"pigeon\""))).get("messaging").asString())
			.isEqualTo("invalid_app");
		assertThat(reasons(visitor.post("/api/public/requests",
				withApp.replace("\"app\":\"whatsapp\"", "\"app\":\"other\""))).get("messaging").asString())
			.isEqualTo("handle_required");
	}

	@Test
	void theMainImageIsPublicWithTheFormChecks() throws Exception {
		byte[] png = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 1 };
		byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F' };
		Client visitor = client();
		String form = "/api/public/form?brand=" + BRAND + "&product=" + this.productId;
		assertThat(ok(visitor.get(form)).get("product").get("imageUrl").isNull()).isTrue();
		String base = "/api/public/products/" + this.productId + "/image?brand=" + BRAND;
		assertError(visitor.get(base), 404, "image_not_found");

		Client manager = loggedIn("manager@example.com");
		created(manager.postFile("/api/products/" + this.productId + "/images", "main.png", png));
		created(manager.postFile("/api/products/" + this.productId + "/images", "second.jpg", jpeg));
		String imageUrl = ok(visitor.get(form)).get("product").get("imageUrl").asString();
		assertThat(imageUrl).startsWith(base + "&v=");
		HttpResponse<byte[]> image = visitor.getBytes(imageUrl);
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.body()).isEqualTo(png);
		assertThat(image.headers().firstValue("Content-Type")).hasValue("image/png");
		assertThat(image.headers().firstValue("Cache-Control").orElseThrow()).contains("public", "max-age=86400");
		assertThat(visitor.cookie("SESSION")).isNull();

		// The same checks as the form: brand required and active, product active.
		assertError(visitor.get("/api/public/products/" + this.productId + "/image"), 400, "brand_required");
		assertError(visitor.get("/api/public/products/" + this.productId + "/image?brand=brand_nope"), 404,
				"brand_not_found");
		assertError(visitor.get("/api/public/products/" + UUID.randomUUID() + "/image?brand=" + BRAND), 404,
				"product_not_found");
		this.jdbc.update("UPDATE products SET active = false");
		assertError(visitor.get(base), 410, "product_inactive");
		// The other images stay behind login.
		String other = this.jdbc.queryForObject(
				"SELECT id::text FROM product_images WHERE product_id = ?::uuid ORDER BY position DESC LIMIT 1",
				String.class, this.productId);
		assertThat(visitor.get("/api/products/" + this.productId + "/images/" + other).statusCode()).isEqualTo(401);
	}

	@Test
	void wrongAnswersGetOneCodePerField() throws Exception {
		Client visitor = client();
		JsonNode reasons = reasons(visitor.post("/api/public/requests", """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"10:00",
				 "tickets":{"adult":20},"fullName":" ","phone":{"e164":"12"},"email":"nope",
				 "messaging":{"app":"other"},"language":"de"}""".formatted(this.productId, BRAND, this.groupOption,
				this.today.plusDays(5))));
		assertThat(reasons.get("time").asString()).isEqualTo("not_offered");
		assertThat(reasons.get("tickets").asString()).isEqualTo("over_max");
		assertThat(reasons.get("fullName").asString()).isEqualTo("required");
		assertThat(reasons.get("phone").asString()).isEqualTo("invalid");
		assertThat(reasons.get("email").asString()).isEqualTo("invalid");
		assertThat(reasons.get("messaging").asString()).isEqualTo("handle_required");
		assertThat(reasons.get("language").asString()).isEqualTo("not_offered");

		assertThat(reasons(visitor.post("/api/public/requests", request(this.today.plusYears(2), "08:00",
				"{\"adult\":1}"))).get("date").asString()).isEqualTo("too_far");
		assertThat(reasons(visitor.post("/api/public/requests", request(this.today, "08:00", "{\"adult\":1}")))
			.get("date").asString()).isEqualTo("too_soon");
		assertThat(reasons(visitor.post("/api/public/requests", request(this.today.plusDays(5), "08:00", "{}")))
			.get("tickets").asString()).isEqualTo("none");
		assertThat(reasons(visitor.post("/api/public/requests", request(this.today.plusDays(5), "08:00",
				"{\"senior\":1}"))).get("tickets").asString()).isEqualTo("invalid");
		assertThat(reasons(visitor.post("/api/public/requests", request(this.today.plusDays(5), "08:00",
				"{\"adult\":1.5}"))).get("tickets").asString()).isEqualTo("invalid");
		assertThat(reasons(visitor.post("/api/public/requests", request(this.today.plusDays(5), "08:00",
				"{\"adult\":1}").replace(this.groupOption, UUID.randomUUID().toString()))).get("optionId").asString())
			.isEqualTo("invalid");
		assertError(visitor.post("/api/public/requests", request(this.today.plusDays(5), "08:00", "{\"adult\":1}")
			.replace(BRAND, "brand_nope")), 404, "brand_not_found");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isZero();
	}

	@Test
	void seatsStopsAndTheBrandStopAreChecked() throws Exception {
		Client visitor = client();
		LocalDate day = this.today.plusDays(6);
		assertThat(visitor.post("/api/public/requests", request(day, "08:00", "{\"adult\":4}")).statusCode())
			.isEqualTo(201);
		// 6 seats: 2 left.
		HttpResponse<String> tooMany = visitor.post("/api/public/requests", request(day, "08:00", "{\"adult\":3}"));
		assertThat(reasons(tooMany).get("tickets").asString()).isEqualTo("not_enough_seats");
		assertThat(visitor.post("/api/public/requests", request(day, "09:30", "{\"adult\":2}")).statusCode())
			.isEqualTo(201);
		assertThat(reasons(visitor.post("/api/public/requests", request(day, "08:00", "{\"adult\":1}"))).get("date")
			.asString()).isEqualTo("full");

		LocalDate other = day.plusDays(1);
		rule("STOP", "BRAND", this.brandId, other, other, null, null);
		assertThat(reasons(visitor.post("/api/public/requests", request(other, "08:00", "{\"adult\":1}"))).get("date")
			.asString()).isEqualTo("closed");
		rule("STOP", "CATEGORY", UUID.fromString(this.categoryId), other.plusDays(1), other.plusDays(1), null, null);
		assertThat(reasons(visitor.post("/api/public/requests", request(other.plusDays(1), "08:00",
				"{\"adult\":1}"))).get("date").asString()).isEqualTo("closed");
		assertThat(this.jdbc.queryForObject("SELECT sum(seats) FROM bookings", Integer.class)).isEqualTo(6);
	}

	@Test
	void spamGetsAFakeReferenceAndSendsAreLimitedPerIp() throws Exception {
		Client visitor = client().header("X-Forwarded-For", "203.0.113.7");
		String honeypot = request(this.today.plusDays(5), "08:00", "{\"adult\":1}").replace("\"website\":\"\"",
				"\"website\":\"http://spam.example\"");
		HttpResponse<String> fake = visitor.post("/api/public/requests", honeypot);
		assertThat(fake.statusCode()).isEqualTo(201);
		assertThat(JSON.readTree(fake.body()).get("reference").asString()).matches("AW-[0-9A-Z]{5}");
		String tooFast = request(this.today.plusDays(5), "08:00", "{\"adult\":1}").replaceAll("\"startedAt\":\"[^\"]+\"",
				"\"startedAt\":\"" + Instant.now() + "\"");
		assertThat(visitor.post("/api/public/requests", tooFast).statusCode()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isZero();

		for (int i = 2; i < PublicFormController.SENDS; i++) {
			visitor.post("/api/public/requests", "{}");
		}
		HttpResponse<String> limited = visitor.post("/api/public/requests", "{}");
		assertError(limited, 429, "too_many_requests");
		assertThat(Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow())).isPositive();
		assertThat(JSON.readTree(limited.body()).get("retryAfterSeconds").asLong()).isPositive();
		// Another IP is not limited.
		Client other = client().header("X-Forwarded-For", "203.0.113.8");
		assertThat(other.post("/api/public/requests", request(this.today.plusDays(5), "08:00", "{\"adult\":1}"))
			.statusCode()).isEqualTo(201);
	}

	@Test
	void corsOnlyForTheFormSitesAndOnlyOnPublicPaths() throws Exception {
		HttpResponse<String> allowed = preflight("/api/public/requests", "https://book.atlaswings.ma");
		assertThat(allowed.statusCode()).isEqualTo(200);
		assertThat(allowed.headers().firstValue("Access-Control-Allow-Origin")).hasValue("https://book.atlaswings.ma");
		assertThat(allowed.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
		// The form sends Idempotency-Key (one booking per click); local dev calls the API from another origin.
		HttpResponse<String> keyed = HttpClient.newHttpClient()
			.send(HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + "/api/public/requests"))
				.method("OPTIONS", HttpRequest.BodyPublishers.noBody())
				.header("Origin", "http://localhost:4321")
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "content-type,idempotency-key")
				.build(), HttpResponse.BodyHandlers.ofString());
		assertThat(keyed.statusCode()).isEqualTo(200);
		assertThat(keyed.headers().firstValue("Access-Control-Allow-Headers").orElse("").toLowerCase())
			.contains("idempotency-key");
		assertThat(preflight("/api/public/form", "http://localhost:4321").headers()
			.firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:4321");
		assertThat(preflight("/api/public/requests", "https://evil.example").statusCode()).isEqualTo(403);
		// The back office itself (app.base-url, here http://localhost:3000) for "Try a price", and dev ports.
		HttpResponse<String> backOffice = preflight("/api/public/transfer/quote", "http://localhost:3000");
		assertThat(backOffice.statusCode()).isEqualTo(200);
		assertThat(backOffice.headers().firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:3000");
		assertThat(preflight("/api/public/transfer/quote", "http://localhost:3005").headers()
			.firstValue("Access-Control-Allow-Origin")).hasValue("http://localhost:3005");
		assertThat(preflight("/api/public/transfer/quote", "https://evil.example").statusCode()).isEqualTo(403);
		assertThat(preflight("/api/bookings", "https://book.atlaswings.ma").headers()
			.firstValue("Access-Control-Allow-Origin")).isEmpty();
	}

	// ---------------------------------------------------------------- helpers

	private HttpResponse<String> preflight(String path, String origin) throws Exception {
		return HttpClient.newHttpClient()
			.send(HttpRequest.newBuilder(URI.create("http://localhost:" + this.port + path))
				.method("OPTIONS", HttpRequest.BodyPublishers.noBody())
				.header("Origin", origin)
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "content-type")
				.build(), HttpResponse.BodyHandlers.ofString());
	}

	private String request(LocalDate day, String time, String tickets) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"%s","tickets":%s,
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "messaging":{"app":"whatsapp","handle":""},"language":"en","website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.groupOption, day, time, tickets, Instant.now().minusSeconds(60));
	}

	/** Adult 20 / child 10 (group, 08:00 and 09:30), 60 / 30 (private), a guide, 6 seats a day. */
	private void product(Client client, int seats) throws Exception {
		String tours = category("Tours", null);
		this.categoryId = category("Day trips", tours);
		JsonNode product = created(client.post("/api/products", """
				{"name":"Ourika valley day trip","categoryId":"%s","description":"Internal text",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99,"minCount":1,"maxCount":16},
				                {"code":"child","enabled":true,"minAge":10,"maxAge":17}],
				 "options":[
				   {"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["08:00","09:30"],
				    "prices":[{"peopleType":"adult","price":20},{"peopleType":"child","price":10}]},
				   {"name":"Private tour","tier":"CLASSIC","privacy":"shared","startTimes":["08:00"],
				    "prices":[{"peopleType":"adult","price":60},{"peopleType":"child","price":30}]}],
				 "pickup":{"available":true},
				 "capacity":{"minPeople":1,"maxPeople":%d,"seatsPerDay":%d},
				 "payment":{"depositType":"percent","depositValue":30,"allowFullPayment":true},
				 "extras":[{"name":"Guide","type":"other","pricing":"perGroup","price":30}]}""".formatted(this.categoryId,
				seats, seats)));
		this.productId = product.get("id").asString();
		this.groupOption = product.get("options").get(0).get("id").asString();
		this.privateOption = product.get("options").get(1).get("id").asString();
	}

	private String category(String name, String parentId) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, ?, 1, true, ?::uuid, now(), now())""", id, name, parentId);
		return id.toString();
	}

	private UUID brand(String publicId, boolean active) {
		UUID id = UUID.randomUUID();
		String name = active ? "Test Tours" : "Old Tours";
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, now(), now())""", id, publicId, name,
				"https://" + name.toLowerCase().replace(' ', '-') + ".example", active);
		return id;
	}

	private void rule(String kind, String scope, UUID scopeId, LocalDate from, LocalDate to, String type,
			String value) {
		this.jdbc.update("""
				INSERT INTO calendar_rules (id, kind, scope, scope_id, date_from, date_to, price_change_type,
				       price_change_value, created_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?::numeric, now())""", UUID.randomUUID(), kind, scope, scopeId,
				java.sql.Date.valueOf(from), java.sql.Date.valueOf(to), type, value);
	}

	private void channel(String name, String code) {
		this.jdbc.update("""
				INSERT INTO channels (id, name, code, active, built_in, created_at, updated_at)
				VALUES (?, ?, ?, true, false, now(), now())""", UUID.randomUUID(), name, code);
	}

	/** The day, from GET availability for its month. */
	private static JsonNode day(Client visitor, String path, LocalDate date) throws Exception {
		JsonNode availability = ok(visitor.get(path + "&month=" + YearMonth.from(date)));
		for (JsonNode day : availability.get("days")) {
			if (day.get("date").asString().equals(date.toString())) {
				return day;
			}
		}
		throw new AssertionError("No day " + date);
	}

	private static String status(Client visitor, String path, LocalDate date) throws Exception {
		return day(visitor, path, date).get("status").asString();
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
