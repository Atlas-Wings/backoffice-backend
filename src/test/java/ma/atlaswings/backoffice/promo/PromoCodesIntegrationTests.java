package ma.atlaswings.backoffice.promo;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batch 17 (design/batch-17/promo-codes-contract.md): the codes in the back office, the rules on the forms, the
 * discount on bookings (after a lower day price, before the deposit), uses counted from the bookings.
 */
class PromoCodesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testpromo";

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController form;

	@Autowired
	private PublicPromoController promoChecks;

	private String original;

	private String productId;

	private String optionId;

	private String otherProduct;

	private UUID category;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1", String.class);
		clean();
		this.form.clearLimits();
		this.promoChecks.clearLimits();
		// The transfer checks below need the transfer form on, whatever a class before left (the base puts it back).
		this.jdbc.update("UPDATE booking_forms SET active = TRUE WHERE key = 'transfer'");
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test promo', 95, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Promo Tours', 'https://promo-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		JsonNode p = created(owner.post("/api/products", product("Desert tour")));
		this.productId = p.get("id").asString();
		this.optionId = p.get("options").get(0).get("id").asString();
		this.otherProduct = created(owner.post("/api/products", product("City walk"))).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM payment_checkouts");
		this.jdbc.update("DELETE FROM promo_codes");
		this.jdbc.update("DELETE FROM calendar_rules");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test promo'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		if (this.original != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.original);
		}
	}

	@Test
	void theBackOfficeManagesCodes() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Fleet can't see codes; a manager can.
		assertThat(loggedIn("driver@example.com").get("/api/promo-codes").statusCode()).isEqualTo(403);
		assertThat(loggedIn("manager@example.com").get("/api/promo-codes").statusCode()).isEqualTo(200);
		// Errors, each on its field.
		HttpResponse<String> bad = owner.post("/api/promo-codes", """
				{"code":"a b","type":"percent","value":120,"appliesTo":"products","productIds":[],
				 "validFrom":"2027-02-01","validUntil":"2027-01-01","maxUses":0,"minTotal":-1}""");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_promo", "code: letters, numbers and -, 4 to 20", "value: 1 to 100 %",
				"productIds: choose at least one product", "validUntil: on or after validFrom", "maxUses: 1 or more",
				"minTotal: 0 or more");
		assertThat(owner.post("/api/promo-codes", body("ONLYNONE", "percent", 10, "none", "", false)).body())
			.contains("transfers: choose the transfer form when appliesTo is none");
		assertThat(owner.post("/api/promo-codes", body("FIXED0", "fixed", 0, "all", "", false)).body())
			.contains("value: more than 0 €");

		// Create (lower case is kept upper case), then a duplicate in other letters.
		JsonNode summer = created(owner.post("/api/promo-codes", body("summer10", "percent", 10, "all", "", true)));
		assertThat(summer.get("code").asString()).isEqualTo("SUMMER10");
		assertThat(summer.get("status").asString()).isEqualTo("active");
		assertThat(summer.get("uses").asInt()).isZero();
		assertThat(summer.get("updatedBy").get("id").asString()).isNotBlank();
		assertThat(owner.post("/api/promo-codes", body("Summer10", "fixed", 5, "all", "", false)).body())
			.contains("code: already used");
		JsonNode riad = created(owner.post("/api/promo-codes", body("RIAD5", "fixed", 5, "products",
				",\"productIds\":[\"" + this.productId + "\"],\"minTotal\":40", false)));
		assertThat(riad.get("products").get(0).get("name").asString()).isEqualTo("Desert tour");
		created(owner.post("/api/promo-codes", body("LATER15", "percent", 15, "categories",
				",\"categoryIds\":[\"" + this.category + "\"],\"validFrom\":\"" + this.day + "\"", false)));
		created(owner.post("/api/promo-codes", body("AIRPORT8", "fixed", 8, "none", "", true)));

		// The list: filters, counts, statuses.
		JsonNode all = ok(owner.get("/api/promo-codes"));
		assertThat(all.get("totalItems").asInt()).isEqualTo(4);
		assertThat(all.get("items").get(0).get("code").asString()).isEqualTo("AIRPORT8"); // by code
		assertThat(all.get("counts").get("scheduled").asInt()).isEqualTo(1);
		assertThat(ok(owner.get("/api/promo-codes?status=scheduled")).get("items").get(0).get("code").asString())
			.isEqualTo("LATER15");
		assertThat(ok(owner.get("/api/promo-codes?search=riad")).get("totalItems").asInt()).isEqualTo(1);
		assertThat(ok(owner.get("/api/promo-codes?appliesTo=transfers")).get("totalItems").asInt()).isEqualTo(2);
		// Edit, off, generate, delete.
		JsonNode edited = ok(owner.put("/api/promo-codes/" + riad.get("id").asString(), body("RIAD6", "fixed", 6,
				"products", ",\"productIds\":[\"" + this.productId + "\"]", false)));
		assertThat(edited.get("code").asString()).isEqualTo("RIAD6");
		JsonNode off = ok(owner.patch("/api/promo-codes/" + riad.get("id").asString() + "/active", "{\"active\":false}"));
		assertThat(off.get("status").asString()).isEqualTo("off");
		assertThat(ok(owner.get("/api/promo-codes/generate")).get("code").asString()).matches("[A-Z0-9]{4}-[A-Z0-9]{4}");
		assertThat(owner.delete("/api/promo-codes/" + riad.get("id").asString()).statusCode()).isEqualTo(204);
		assertThat(owner.get("/api/promo-codes/" + riad.get("id").asString()).statusCode()).isEqualTo(404);
	}

	@Test
	void theCheckGivesEveryReason() throws Exception {
		Client owner = loggedIn("owner@example.com");
		LocalDate today = LocalDate.now(ZoneId.of("Africa/Casablanca"));
		created(owner.post("/api/promo-codes", body("GOOD10", "percent", 10, "all", "", false)));
		created(owner.post("/api/promo-codes", body("OFFCODE", "percent", 10, "all", ",\"active\":false", false)));
		created(owner.post("/api/promo-codes", body("SOON10", "percent", 10, "all",
				",\"validFrom\":\"" + today.plusDays(1) + "\"", false)));
		created(owner.post("/api/promo-codes", body("OLD10", "percent", 10, "all",
				",\"validUntil\":\"" + today.minusDays(1) + "\"", false)));
		created(owner.post("/api/promo-codes", body("OTHER10", "percent", 10, "products",
				",\"productIds\":[\"" + this.otherProduct + "\"]", false)));
		created(owner.post("/api/promo-codes", body("BIG10", "percent", 10, "all", ",\"minTotal\":100", false)));
		created(owner.post("/api/promo-codes", body("ONCE10", "percent", 10, "all", ",\"oncePerEmail\":true", false)));
		created(owner.post("/api/promo-codes", body("CAT10", "percent", 10, "categories",
				",\"categoryIds\":[\"" + this.category + "\"]", false)));

		JsonNode good = ok(check("good10", 40, null));
		assertThat(good.get("code").asString()).isEqualTo("GOOD10");
		assertThat(good.get("discount").decimalValue()).isEqualByComparingTo("4");
		assertThat(good.get("newTotal").decimalValue()).isEqualByComparingTo("36");
		assertThat(ok(check("CAT10", 40, null)).get("discount").decimalValue()).isEqualByComparingTo("4");
		assertThat(reason(check("NOPE-NOPE", 40, null))).isEqualTo("unknown");
		assertThat(reason(check("OFFCODE", 40, null))).isEqualTo("inactive");
		HttpResponse<String> soon = check("SOON10", 40, null);
		assertThat(reason(soon)).isEqualTo("not_started");
		assertThat(JSON.readTree(soon.body()).get("validFrom").asString()).isEqualTo(today.plusDays(1).toString());
		HttpResponse<String> old = check("OLD10", 40, null);
		assertThat(reason(old)).isEqualTo("expired");
		assertThat(JSON.readTree(old.body()).get("validUntil").asString()).isEqualTo(today.minusDays(1).toString());
		// Extra keys in the body are ignored.
		assertThat(client().post("/api/public/promo/check?brand=" + BRAND, """
				{"code":"GOOD10","kind":"booking","productId":"%s","total":40,"extra":"x"}""".formatted(this.productId))
			.statusCode()).isEqualTo(200);
		assertThat(reason(check("OTHER10", 40, null))).isEqualTo("not_for_this_trip");
		HttpResponse<String> min = check("BIG10", 40, null);
		assertThat(reason(min)).isEqualTo("minimum_not_reached");
		assertThat(JSON.readTree(min.body()).get("min").decimalValue()).isEqualByComparingTo("100");
		// Once per email: after a booking with it.
		created(client().post("/api/public/requests", request(2, "ONCE10", "emma@example.com")));
		assertThat(reason(check("ONCE10", 40, "EMMA@example.com"))).isEqualTo("already_used");
		assertThat(check("ONCE10", 40, "paul@example.com").statusCode()).isEqualTo(200);
		// Not for transfers unless the code says so.
		assertThat(reason(client().post("/api/public/promo/check?brand=" + BRAND,
				"{\"code\":\"GOOD10\",\"kind\":\"transfer\",\"total\":50}"))).isEqualTo("not_for_this_trip");
		assertThat(client().post("/api/public/promo/check?brand=" + BRAND, "{\"kind\":\"booking\"}").statusCode())
			.isEqualTo(400);
	}

	@Test
	void theBookingGetsTheDiscountAfterTheDayPriceAndBeforeTheDeposit() throws Exception {
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/form-settings", settings(true)));
		// The calendar lowers that day by 10 %: 2 x 20 → 2 x 18 = 36; the promo 10 % of 36 = 3.60 → 32.40.
		ok(owner.put("/api/products/" + this.productId + "/calendar/days", """
				{"dates":["%s"],"price":{"direction":"lower","type":"percent","value":10}}""".formatted(this.day)));
		created(owner.post("/api/promo-codes", body("SUMMER10", "percent", 10, "all", "", false)));
		JsonNode sent = created(client().post("/api/public/requests", request(2, "summer10", "emma@example.com")
			.replace("\"website\"", "\"payment\":\"deposit\",\"website\"")));
		// The deposit (30 %) is on the total after the promo: 30 % of 32.40 = 9.72.
		assertThat(sent.get("payment").get("amount").decimalValue()).isEqualByComparingTo("9.72");
		String reference = sent.get("reference").asString();
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, reference);
		JsonNode price = ok(owner.get("/api/bookings/" + id)).get("price");
		assertThat(price.get("total").decimalValue()).isEqualByComparingTo("32.40");
		assertThat(price.get("totalBeforePromo").decimalValue()).isEqualByComparingTo("36");
		assertThat(price.get("depositDue").decimalValue()).isEqualByComparingTo("9.72");
		assertThat(price.get("promo").get("code").asString()).isEqualTo("SUMMER10");
		assertThat(price.get("promo").get("discount").decimalValue()).isEqualByComparingTo("3.60");
		assertThat(ok(owner.get("/api/bookings/" + id)).get("cardText").asString())
			.contains("Promo SUMMER10 −10%: −3.60 EUR");
		JsonNode rows = ok(owner.get("/api/bookings?promoCode=summer10"));
		assertThat(rows.get("items")).hasSize(1);
		assertThat(rows.get("items").get(0).get("promoCode").asString()).isEqualTo("SUMMER10");
		// A wrong code on the request: 409, nothing saved.
		HttpResponse<String> wrong = client().post("/api/public/requests",
				request(1, "NOPE-NOPE", "paul@example.com"));
		assertThat(wrong.statusCode()).isEqualTo(409);
		assertThat(JSON.readTree(wrong.body()).get("error").asString()).isEqualTo("promo_invalid");
		assertThat(JSON.readTree(wrong.body()).get("reason").asString()).isEqualTo("unknown");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isEqualTo(1);
	}

	@Test
	void aCancelGivesTheUseBackAndTheLastUseIsTakenOnce() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode one = created(owner.post("/api/promo-codes", body("ONCE", "fixed", 5, "all", ",\"maxUses\":1", false)));
		// 3 customers at the same moment: one gets the last use.
		int n = 3;
		CountDownLatch go = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(n);
		List<Integer> codes = new ArrayList<>();
		try {
			List<Future<HttpResponse<String>>> sent = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				Client v = client().header("X-Forwarded-For", "10.9.0." + i);
				String body = request(1, "ONCE", "c" + i + "@example.com");
				sent.add(pool.submit(() -> {
					go.await();
					return v.post("/api/public/requests", body);
				}));
			}
			go.countDown();
			for (Future<HttpResponse<String>> f : sent) {
				codes.add(f.get(60, TimeUnit.SECONDS).statusCode());
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(codes.stream().filter((c) -> c == 201).count()).isEqualTo(1);
		assertThat(codes.stream().filter((c) -> c == 409).count()).isEqualTo(n - 1);
		JsonNode used = ok(owner.get("/api/promo-codes/" + one.get("id").asString()));
		assertThat(used.get("uses").asInt()).isEqualTo(1);
		assertThat(used.get("status").asString()).isEqualTo("expired");
		assertThat(reason(check("ONCE", 40, null))).isEqualTo("used_up");
		// The booking is cancelled: the use comes back.
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE promo_code_id IS NOT NULL",
				String.class);
		ok(owner.post("/api/bookings/" + id + "/cancel", "{\"reason\":\"customer_request\"}"));
		assertThat(ok(owner.get("/api/promo-codes/" + one.get("id").asString())).get("uses").asInt()).isZero();
		assertThat(check("ONCE", 40, null).statusCode()).isEqualTo(200);
		// A used code can't be deleted (it is on a booking): turn it off instead.
		assertThat(owner.delete("/api/promo-codes/" + one.get("id").asString()).statusCode()).isEqualTo(409);
	}

	// ---------------------------------------------------------------- helpers

	private HttpResponse<String> check(String code, int total, String email) throws Exception {
		return client().post("/api/public/promo/check?brand=" + BRAND, """
				{"code":"%s","kind":"booking","productId":"%s","total":%d%s}""".formatted(code, this.productId, total,
				(email != null) ? ",\"email\":\"" + email + "\"" : ""));
	}

	private static String reason(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
		return JSON.readTree(response.body()).get("reason").asString();
	}

	private static String body(String code, String type, int value, String applies, String more, boolean transfers) {
		return """
				{"code":"%s","type":"%s","value":%d,"appliesTo":"%s","transfers":%s%s}""".formatted(code, type, value,
				applies, transfers, more);
	}

	private String product(String name) {
		return """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}"""
			.formatted(name, this.category);
	}

	private String request(int travelers, String promo, String email) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"%s",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, travelers, email,
					(promo != null) ? "\"promoCode\":\"" + promo + "\"," : "", Instant.now().minusSeconds(60));
	}

	private static String settings(boolean online) {
		return """
				{"version":3,"dates":{"minNoticeHours":24,"maxMonthsAhead":6,"firstSlot":"08:00","lastSlot":"20:00",
				 "slotStepMinutes":15},"tickets":{"maxPerBooking":15,"infantsCountTowardMax":true},
				 "contact":{"languages":["en","fr"],"allowPasteConfirmEmail":true},"help":{"whatsappNumber":null},
				 "payment":{"onlineEnabled":%s,"defaultRule":{"depositType":"percent","depositValue":30,
				   "allowFullPayment":true},"timeToPayMinutes":30}}""".formatted(online).replace("\n", "");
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
