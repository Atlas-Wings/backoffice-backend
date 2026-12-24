package ma.atlaswings.backoffice.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Module 5, Calendar: access, the days view, stop reservations, raise the price, brand stops, action log. */
class CalendarIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private LocalDate today;

	private String tours;

	private String dayTrips;

	private String transfers;

	@BeforeEach
	void setUp() {
		clean();
		this.today = LocalDate.now(ZoneId.of("Africa/Casablanca"));
		this.tours = category("Tours", null);
		this.dayTrips = category("Day trips", this.tours);
		this.transfers = category("Transfers", null);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM calendar_rules");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE name = 'Sahara Site'");
	}

	@Test
	void ownerAndManagerOnly() throws Exception {
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client manager = loggedIn("manager@example.com");
		Client driver = loggedIn("driver@example.com");
		String range = "/api/calendar?from=" + this.today + "&to=" + this.today.plusDays(6);

		assertThat(ok(manager.get(range)).get("days")).hasSize(7);
		for (String path : List.of(range, "/api/calendar/rules")) {
			assertThat(driver.get(path).statusCode()).as(path).isEqualTo(403);
			assertThat(client().get(path).statusCode()).as(path).isEqualTo(401);
		}
		assertThat(driver.post("/api/calendar/rules", stop("ALL", null, this.today, this.today)).statusCode())
			.isEqualTo(403);
	}

	@Test
	void theDaysShowBookingsSeatsAndTheBusiestProduct() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		Client client = loggedIn("owner@example.com");
		Product ourika = product(client, "Ourika", this.dayTrips, 10);
		Product airport = product(client, "Airport", this.transfers, 4);
		LocalDate day = this.today.plusDays(3);
		String a = book(client, ourika, day, 8, "08:00", null);
		book(client, ourika, day, 1, "09:30", null);
		String c = book(client, airport, day, 4, "08:00", null);
		String cancelled = book(client, airport, day.plusDays(1), 2, "08:00", null);
		ok(client.post("/api/bookings/" + cancelled + "/cancel", "{\"reason\":\"duplicate\"}"));
		ok(client.put("/api/bookings/" + a + "/assignment", "{\"userId\":\"" + driver.getId() + "\"}"));

		JsonNode range = ok(client.get("/api/calendar?from=" + day + "&to=" + day.plusDays(1)));
		assertThat(range.get("currency").asString()).isEqualTo("EUR");
		JsonNode first = range.get("days").get(0);
		assertThat(first.get("date").asString()).isEqualTo(day.toString());
		assertThat(first.get("bookingCount").asInt()).isEqualTo(3);
		assertThat(first.get("peopleCount").asInt()).isEqualTo(13);
		assertThat(first.get("busiest").get("productName").asString()).isEqualTo("Airport");
		assertThat(first.get("busiest").get("ratio").asDouble()).isEqualTo(1.0);
		assertThat(first.get("fullProducts").asInt()).isEqualTo(1);
		assertThat(first.get("stopped").asBoolean()).isFalse();
		assertThat(first.get("raise").isNull()).isTrue();
		assertThat(first.get("bookings").get(0).get("startTime").asString()).isEqualTo("08:00");
		assertThat(first.get("bookings").get(0).has("reference")).isTrue();
		assertThat(first.get("products")).hasSize(2);
		// Cancelled bookings are hidden by default; the status filter shows them.
		JsonNode second = range.get("days").get(1);
		assertThat(second.get("bookingCount").asInt()).isZero();
		assertThat(second.get("busiest").isNull()).isTrue();
		assertThat(ok(client.get("/api/calendar?from=" + day.plusDays(1) + "&to=" + day.plusDays(1)
				+ "&status=CANCELLED")).get("days").get(0).get("bookingCount").asInt()).isEqualTo(1);

		// Filters.
		JsonNode byCategory = ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&categoryId=" + this.tours))
			.get("days")
			.get(0);
		assertThat(byCategory.get("bookingCount").asInt()).isEqualTo(2);
		assertThat(byCategory.get("busiest").get("productName").asString()).isEqualTo("Ourika");
		assertThat(byCategory.get("busiest").get("ratio").asDouble()).isEqualTo(0.9);
		JsonNode byProduct = ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&productId=" + airport.id()))
			.get("days")
			.get(0);
		assertThat(byProduct.get("bookings").get(0).get("id").asString()).isEqualTo(c);
		JsonNode byDriver = ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&assignedTo=" + driver.getId()))
			.get("days")
			.get(0);
		assertThat(byDriver.get("bookingCount").asInt()).isEqualTo(1);
		assertThat(byDriver.get("bookings").get(0).get("assignedTo").get("name").asString()).isEqualTo("driver");
		assertThat(ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&assignedTo=none")).get("days")
			.get(0)
			.get("bookingCount")
			.asInt()).isEqualTo(2);

		assertError(client.get("/api/calendar?from=" + day + "&to=" + day.plusDays(62)), 400, "invalid_range");
		assertError(client.get("/api/calendar?from=" + day), 400, "invalid_range");
		assertError(client.get("/api/calendar?from=" + day + "&to=" + day + "&status=LOST"), 400, "invalid_filter");
	}

	@Test
	void stopReservationsAndReopen() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("manager@example.com");
		Product ourika = product(client, "Ourika", this.dayTrips, 10);
		Product airport = product(client, "Airport", this.transfers, 4);
		LocalDate day = this.today.plusDays(4);
		String kept = book(client, ourika, day, 2, "08:00", null);

		JsonNode preview = ok(client.post("/api/calendar/rules/preview", stop("CATEGORY", this.tours, day, day)));
		assertThat(preview.get("bookingsKept").asLong()).isEqualTo(1);
		assertThat(preview.get("productsAffected").asLong()).isEqualTo(1);
		assertThat(preview.get("example").isNull()).isTrue();

		JsonNode rule = created(client.post("/api/calendar/rules", stop("CATEGORY", this.tours, day, day)
			.replace("}", ",\"reason\":\" Festival \"}")));
		assertThat(rule.get("kind").asString()).isEqualTo("STOP");
		assertThat(rule.get("scopeName").asString()).isEqualTo("Tours");
		assertThat(rule.get("reason").asString()).isEqualTo("Festival");
		assertThat(rule.get("createdBy").get("id").asString()).isEqualTo(manager.getId().toString());
		String ruleId = rule.get("id").asString();

		// The sub-category product is stopped; the other one is not; the booking is kept.
		HttpResponse<String> refused = client.post("/api/bookings", booking(ourika, day, 1, "08:00", null));
		assertError(refused, 400, "invalid_booking");
		assertThat(refused.body()).contains("tripDate: this day is stopped");
		book(client, airport, day, 1, "08:00", null);
		assertThat(ok(client.get("/api/bookings/" + kept)).get("status").asString()).isEqualTo("CONFIRMED");
		assertThat(ok(client.get("/api/products/" + ourika.id() + "/calendar?from=" + day + "&to=" + day)).get("days")
			.get(0)
			.get("active")
			.asBoolean()).isFalse();
		JsonNode filtered = ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&productId=" + ourika.id()))
			.get("days")
			.get(0);
		assertThat(filtered.get("stopped").asBoolean()).isTrue();
		assertThat(filtered.get("products").get(0).get("open").asBoolean()).isFalse();
		JsonNode unfiltered = ok(client.get("/api/calendar?from=" + day + "&to=" + day)).get("days").get(0);
		assertThat(unfiltered.get("stopped").asBoolean()).isFalse();
		assertThat(unfiltered.get("rules").get(0).get("scopeName").asString()).isEqualTo("Tours");
		assertThat(ok(client.get("/api/calendar/rules"))).hasSize(1);

		// Reopen.
		assertThat(client.delete("/api/calendar/rules/" + ruleId).statusCode()).isEqualTo(204);
		book(client, ourika, day, 1, "08:00", null);
		assertError(client.delete("/api/calendar/rules/" + ruleId), 404, "calendar_rule_not_found");
		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category FROM audit_log WHERE target_type = 'CALENDAR_RULE' AND target_id = ?
				ORDER BY id""", String.class, ruleId)).containsExactly("CALENDAR_STOP_ADDED OPERATIONS",
						"CALENDAR_RULE_REMOVED OPERATIONS");
	}

	@Test
	void raiseThePriceNewestWinsThenTheDayOverride() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		Product ourika = product(client, "Ourika", this.dayTrips, 10);
		LocalDate day = this.today.plusDays(5);
		String before = book(client, ourika, day, 1, "08:00", null);

		JsonNode preview = ok(client.post("/api/calendar/rules/preview", raise("ALL", null, day, day, "percent", "20")));
		assertThat(preview.get("example").get("price").decimalValue()).isEqualByComparingTo("20");
		assertThat(preview.get("example").get("raisedPrice").decimalValue()).isEqualByComparingTo("24");
		String all = created(client.post("/api/calendar/rules", raise("ALL", null, day, day.plusDays(1), "percent",
				"20"))).get("id").asString();
		assertThat(price(client, ourika, day)).isEqualTo("24.00");
		// A newer product rule wins (no stacking).
		created(client.post("/api/calendar/rules", raise("PRODUCT", ourika.id(), day, day, "amount", "2")));
		assertThat(price(client, ourika, day)).isEqualTo("22.00");
		assertThat(price(client, ourika, day.plusDays(1))).isEqualTo("24.00");
		// Then the product day override on top: 22 + 5.
		ok(client.put("/api/products/" + ourika.id() + "/calendar/days", """
				{"dates":["%s"],"price":{"direction":"raise","type":"amount","value":5}}""".formatted(day)));
		assertThat(price(client, ourika, day)).isEqualTo("27.00");
		JsonNode productDay = ok(client.get("/api/products/" + ourika.id() + "/calendar?from=" + day + "&to=" + day))
			.get("days")
			.get(0);
		assertThat(productDay.get("price").decimalValue()).isEqualByComparingTo("27");
		JsonNode calendarDay = ok(client.get("/api/calendar?from=" + day + "&to=" + day)).get("days").get(0);
		assertThat(calendarDay.get("raise").get("ruleId").asString()).isEqualTo(all);
		assertThat(calendarDay.get("raise").get("value").decimalValue()).isEqualByComparingTo("20");

		// The booking made before keeps its price; removing a rule changes nothing for it.
		assertThat(ok(client.get("/api/bookings/" + before)).get("price").get("total").decimalValue())
			.isEqualByComparingTo("20");
		assertThat(client.delete("/api/calendar/rules/" + all).statusCode()).isEqualTo(204);
		assertThat(price(client, ourika, day.plusDays(1))).isEqualTo("20.00");

		HttpResponse<String> bad = client.post("/api/calendar/rules", """
				{"kind":"RAISE","scope":"ALL","scopeId":"%s","from":"%s","to":"%s",
				 "priceChange":{"type":"euro","value":0}}""".formatted(UUID.randomUUID(), day, day.minusDays(1)));
		assertError(bad, 400, "invalid_rule");
		assertThat(bad.body()).contains("scopeId: leave it out for ALL", "to: on or after from",
				"priceChange.type: percent or amount", "priceChange.value: more than 0");
		assertError(client.post("/api/calendar/rules", stop("PRODUCT", UUID.randomUUID().toString(), day, day)), 400,
				"invalid_rule");
		assertError(client.post("/api/calendar/rules", stop("ALL", null, this.today.minusDays(1), day)), 400,
				"invalid_rule");
	}

	@Test
	void lowerThePriceForAPromo() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		Product ourika = product(client, "Ourika", this.dayTrips, 10);
		LocalDate day = this.today.plusDays(5);
		String before = book(client, ourika, day, 1, "08:00", null);

		JsonNode preview = ok(client.post("/api/calendar/rules/preview", raise("ALL", null, day, day, "percent", "-25")));
		assertThat(preview.get("example").get("price").decimalValue()).isEqualByComparingTo("20");
		assertThat(preview.get("example").get("raisedPrice").decimalValue()).isEqualByComparingTo("15");
		JsonNode rule = created(client.post("/api/calendar/rules", raise("ALL", null, day, day, "percent", "-25")));
		assertThat(rule.get("priceChange").get("value").decimalValue()).isEqualByComparingTo("-25");
		assertThat(price(client, ourika, day)).isEqualTo("15.00");
		JsonNode calendarDay = ok(client.get("/api/calendar?from=" + day + "&to=" + day)).get("days").get(0);
		assertThat(calendarDay.get("raise").get("value").decimalValue()).isEqualByComparingTo("-25");
		assertThat(ok(client.get("/api/calendar/rules")).get(0).get("priceChange").get("value").decimalValue())
			.isEqualByComparingTo("-25");
		assertThat(ok(client.get("/api/products/" + ourika.id() + "/calendar?from=" + day + "&to=" + day)).get("days")
			.get(0)
			.get("price")
			.decimalValue()).isEqualByComparingTo("15");
		// The public form shows the lowered price.
		JsonNode publicDay = null;
		for (JsonNode d : ok(client().get("/api/public/availability?product=" + ourika.id() + "&month="
				+ java.time.YearMonth.from(day))).get("days")) {
			if (d.get("date").asString().equals(day.toString())) {
				publicDay = d;
			}
		}
		assertThat(publicDay.get("status").asString()).isEqualTo("open");
		assertThat(publicDay.get("priceFrom").decimalValue()).isEqualByComparingTo("15");
		assertThat(this.jdbc.queryForObject(
				"SELECT action FROM audit_log WHERE target_type = 'CALENDAR_RULE' AND target_id = ?", String.class,
				rule.get("id").asString())).isEqualTo("CALENDAR_LOWER_ADDED");
		// The booking made before keeps its price.
		assertThat(ok(client.get("/api/bookings/" + before)).get("price").get("total").decimalValue())
			.isEqualByComparingTo("20");

		// A newer amount rule wins; the price is cut at 0 EUR.
		created(client.post("/api/calendar/rules", raise("PRODUCT", ourika.id(), day, day, "amount", "-30")));
		assertThat(price(client, ourika, day)).isEqualTo("0.00");

		// Zero, and lowering by more than 100%, are refused. Raising keeps its max.
		assertThat(client.post("/api/calendar/rules", raise("ALL", null, day, day, "percent", "0")).body())
			.contains("not 0");
		assertThat(client.post("/api/calendar/rules", raise("ALL", null, day, day, "percent", "-100.5")).body())
			.contains("lower by 100% at most");
		assertThat(client.post("/api/calendar/rules", raise("ALL", null, day, day, "percent", "1001")).body())
			.contains("at most 1000%");
		assertThat(client.post("/api/calendar/rules", raise("ALL", null, day, day, "percent", "-100")).statusCode())
			.isEqualTo(201);
	}

	@Test
	void aBrandStopBlocksItsFormButAManualBookingGetsAWarning() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		Product ourika = product(client, "Ourika", this.dayTrips, 10);
		String brand = brand();
		LocalDate day = this.today.plusDays(6);
		created(client.post("/api/calendar/rules", stop("BRAND", brand, day, day)));
		created(client.post("/api/calendar/rules", raise("BRAND", brand, day, day, "percent", "50")));

		JsonNode quote = ok(client.post("/api/bookings/quote", booking(ourika, day, 1, "08:00", brand)));
		assertThat(quote.get("ok").asBoolean()).isTrue();
		assertThat(quote.get("warnings").toString()).isEqualTo("[\"brand_stopped\"]");
		JsonNode withBrand = created(client.post("/api/bookings", booking(ourika, day, 1, "08:00", brand)));
		assertThat(withBrand.get("warnings").toString()).isEqualTo("[\"brand_stopped\"]");
		assertThat(withBrand.get("price").get("total").decimalValue()).isEqualByComparingTo("30");
		JsonNode without = created(client.post("/api/bookings", booking(ourika, day, 1, "08:00", null)));
		assertThat(without.get("warnings")).isEmpty();
		assertThat(without.get("price").get("total").decimalValue()).isEqualByComparingTo("20");

		JsonNode byBrand = ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&brandId=" + brand)).get("days")
			.get(0);
		assertThat(byBrand.get("stopped").asBoolean()).isTrue();
		assertThat(byBrand.get("bookingCount").asInt()).isEqualTo(1);
		assertThat(ok(client.post("/api/calendar/rules/preview", stop("BRAND", brand, day, day))).get("bookingsKept")
			.asLong()).isEqualTo(1);
	}

	// ---------------------------------------------------------------- helpers

	@Test
	void aRuleForOneOptionChangesOnlyThatOption() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		JsonNode desert = created(client.post("/api/products", """
				{"name":"Desert trip","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Standard","tier":"CLASSIC","privacy":"shared","startTimes":["08:00"],"prices":[{"peopleType":"adult","price":20}]},
				            {"name":"Sunset camel ride","tier":"CLASSIC","privacy":"shared","startTimes":["08:00","17:00"],"prices":[{"peopleType":"adult","price":30}]}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":10}}""".formatted(this.dayTrips)));
		String id = desert.get("id").asString();
		Product standard = new Product(id, desert.get("options").get(0).get("id").asString());
		Product sunset = new Product(id, desert.get("options").get(1).get("id").asString());
		LocalDate day = this.today.plusDays(6);
		String body = """
				{"kind":"RAISE","scope":"OPTION","scopeId":"%s","optionId":"%s","from":"%s","to":"%s",
				 "priceChange":{"type":"percent","value":-10}}""".formatted(id, sunset.option(), day, day);

		JsonNode preview = ok(client.post("/api/calendar/rules/preview", body));
		assertThat(preview.get("productsAffected").asLong()).isEqualTo(1);
		assertThat(preview.get("example").get("optionName").asString()).isEqualTo("Sunset camel ride");
		assertThat(preview.get("example").get("price").decimalValue()).isEqualByComparingTo("30");
		assertThat(preview.get("example").get("raisedPrice").decimalValue()).isEqualByComparingTo("27");
		JsonNode rule = created(client.post("/api/calendar/rules", body));
		assertThat(rule.get("scope").asString()).isEqualTo("OPTION");
		assertThat(rule.get("scopeId").asString()).isEqualTo(id);
		assertThat(rule.get("optionId").asString()).isEqualTo(sunset.option());
		assertThat(rule.get("scopeName").asString()).isEqualTo("Sunset camel ride · Desert trip");
		assertThat(ok(client.get("/api/calendar/rules")).get(0).get("scopeName").asString())
			.isEqualTo("Sunset camel ride · Desert trip");

		// Only that option's price changes.
		assertThat(price(client, sunset, day)).isEqualTo("27.00");
		assertThat(price(client, standard, day)).isEqualTo("20.00");
		JsonNode calendarDay = ok(client.get("/api/calendar?from=" + day + "&to=" + day + "&productId=" + id))
			.get("days")
			.get(0);
		assertThat(calendarDay.get("raise").isNull()).isTrue();
		assertThat(calendarDay.get("rules").get(0).get("scope").asString()).isEqualTo("OPTION");
		assertThat(calendarDay.get("rules").get(0).get("optionId").asString()).isEqualTo(sunset.option());
		assertThat(calendarDay.get("rules").get(0).get("scopeName").asString())
			.isEqualTo("Sunset camel ride · Desert trip");

		// A stop on one option closes only that option.
		created(client.post("/api/calendar/rules", """
				{"kind":"STOP","scope":"OPTION","scopeId":"%s","optionId":"%s","from":"%s","to":"%s"}"""
			.formatted(id, sunset.option(), day, day)));
		assertThat(client.post("/api/bookings", booking(sunset, day, 1, "17:00", null)).body())
			.contains("tripDate: this day is stopped");
		book(client, standard, day, 1, "08:00", null);

		// optionId: required for OPTION, only for OPTION, and an option of that product.
		assertThat(client.post("/api/calendar/rules", stop("OPTION", id, day, day)).body())
			.contains("optionId: required for OPTION");
		assertThat(client.post("/api/calendar/rules", stop("PRODUCT", id, day, day)
			.replace("}", ",\"optionId\":\"" + sunset.option() + "\"}")).body()).contains("optionId: only for OPTION");
		assertThat(client.post("/api/calendar/rules", stop("OPTION", id, day, day)
			.replace("}", ",\"optionId\":\"" + java.util.UUID.randomUUID() + "\"}")).body())
			.contains("optionId: not an option of this product");
	}

	private record Product(String id, String option) {
	}

	private Product product(Client client, String name, String categoryId, int seats) throws Exception {
		JsonNode product = created(client.post("/api/products", """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Standard","tier":"CLASSIC","privacy":"shared","startTimes":["08:00","09:30"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":%d}}""".formatted(name, categoryId, seats)));
		return new Product(product.get("id").asString(), product.get("options").get(0).get("id").asString());
	}

	private String booking(Product product, LocalDate day, int adults, String time, String brandId) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"%s","people":{"adult":%d},
				 "brandId":%s,"customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(
				product.id(), product.option(), day, time, adults, (brandId != null) ? "\"" + brandId + "\"" : "null");
	}

	private String book(Client client, Product product, LocalDate day, int adults, String time, String brandId)
			throws Exception {
		return created(client.post("/api/bookings", booking(product, day, adults, time, brandId))).get("id").asString();
	}

	/** The adult unit price a new booking would get that day. */
	private String price(Client client, Product product, LocalDate day) throws Exception {
		return ok(client.post("/api/bookings/quote", booking(product, day, 1, "08:00", null))).get("price")
			.get("people")
			.get(0)
			.get("unitPrice")
			.decimalValue()
			.setScale(2)
			.toPlainString();
	}

	private static String stop(String scope, String scopeId, LocalDate from, LocalDate to) {
		return """
				{"kind":"STOP","scope":"%s","scopeId":%s,"from":"%s","to":"%s"}""".formatted(scope,
				(scopeId != null) ? "\"" + scopeId + "\"" : "null", from, to);
	}

	private static String raise(String scope, String scopeId, LocalDate from, LocalDate to, String type,
			String value) {
		return """
				{"kind":"RAISE","scope":"%s","scopeId":%s,"from":"%s","to":"%s",
				 "priceChange":{"type":"%s","value":%s}}""".formatted(scope,
				(scopeId != null) ? "\"" + scopeId + "\"" : "null", from, to, type, value);
	}

	private String category(String name, String parentId) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, ?, 1, true, ?::uuid, now(), now())""", id, name, parentId);
		return id.toString();
	}

	private String brand() {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, 'brand_testsahr', 'Sahara Site', 'https://sahara.example.com', true, now(), now())""", id);
		return id.toString();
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
