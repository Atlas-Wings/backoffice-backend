package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;

import javax.sql.DataSource;

import db.migration.V42__option_people_travelers;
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

/** Option schedule (V41), people per option (V42) and product additional information (V43). */
class SchedulePeopleInfoIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testspi01";

	/** Weekdays only, 08:00-09:00 and 15:00-16:00 every 30 min; travelers at 30. */
	private static final String WEEKDAY_TRAVELERS = """
			{"name":"Weekday tour","tier":"CLASSIC","privacy":"shared",
			 "schedule":{"weekdays":["fri","mon","tue","wed","thu","mon"],"mode":"repeating",
			             "windows":[{"from":"15:00","to":"16:00"},{"from":"08:00","to":"09:00"}],"everyMinutes":30},
			 "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":30,"oldPrice":40}],
			 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":20}}""";

	/** Every day at 10:00; adult, senior, child. */
	private static final String BY_TYPE = """
			{"name":"Family tour","tier":"CLASSIC","privacy":"both",
			 "schedule":{"weekdays":["mon","tue","wed","thu","fri","sat","sun"],"mode":"fixed","times":["10:00"]},
			 "people":{"mode":"byType","types":[{"code":"child"},{"code":"adult","minAge":18,"maxAge":64},
			           {"code":"senior","minAge":65,"maxAge":99}]},
			 "prices":[{"peopleType":"adult","price":50},{"peopleType":"senior","price":40},
			           {"peopleType":"child","price":20}],
			 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":20}}""";

	@Autowired
	private DataSource dataSource;

	@Autowired
	private PublicFormController form;

	private String categoryId;

	private LocalDate monday;

	private LocalDate saturday;

	@BeforeEach
	void setUp() {
		clean();
		this.form.clearLimits();
		LocalDate today = LocalDate.now(ZoneId.of("Africa/Casablanca"));
		this.monday = today.plusDays(3).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
		this.saturday = today.plusDays(3).with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY));
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Tours', 1, true, NULL, now(), now())""", category);
		this.categoryId = category.toString();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Spi Tours', 'https://spi-tours.example', true, now(), now())""", UUID.randomUUID(),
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
	void theScheduleMakesTheTimesAndClosesUntickedDays() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product(WEEKDAY_TRAVELERS + "," + BY_TYPE, null)));
		String id = product.get("id").asString();
		JsonNode option = product.get("options").get(0);
		String optionId = option.get("id").asString();
		assertThat(option.get("schedule").toString()).isEqualTo("{\"weekdays\":[\"mon\",\"tue\",\"wed\",\"thu\",\"fri\"],"
				+ "\"mode\":\"repeating\",\"times\":[],\"windows\":[{\"from\":\"08:00\",\"to\":\"09:00\"},"
				+ "{\"from\":\"15:00\",\"to\":\"16:00\"}],\"everyMinutes\":30}");
		assertThat(option.get("startTimes").toString())
			.isEqualTo("[\"08:00\",\"08:30\",\"09:00\",\"15:00\",\"15:30\",\"16:00\"]");

		// Product calendar: Saturday closed for this option, open for the other.
		assertThat(calendarDay(owner, id, optionId, this.saturday).get("active").asBoolean()).isFalse();
		assertThat(calendarDay(owner, id, optionId, this.monday).get("active").asBoolean()).isTrue();
		String other = product.get("options").get(1).get("id").asString();
		assertThat(calendarDay(owner, id, other, this.saturday).get("active").asBoolean()).isTrue();

		// Bookings: a generated time on a weekday is fine; Saturday or another time is not.
		assertThat(owner.post("/api/bookings", manual(id, optionId, this.monday, "15:30", "{\"traveler\":2}"))
			.statusCode()).isEqualTo(201);
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, this.monday, "15:15", "{\"traveler\":2}"))
			.body()).contains("startTime: not a start time of this option");
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, this.saturday, "15:30", "{\"traveler\":2}"))
			.body()).contains("tripDate: this day is closed");

		// Public availability and the main calendar follow.
		JsonNode sat = availabilityDay(id, this.saturday);
		assertThat(sat.get("options").get(optionId).get("status").asString()).isEqualTo("closed");
		assertThat(sat.get("options").get(other).get("status").asString()).isEqualTo("open");
		JsonNode publicOption = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options").get(0);
		assertThat(publicOption.get("weekdays").toString()).isEqualTo("[\"mon\",\"tue\",\"wed\",\"thu\",\"fri\"]");
		JsonNode lines = ok(owner.get("/api/calendar?from=" + this.saturday + "&to=" + this.saturday + "&productId=" + id))
			.get("days").get(0).get("products");
		assertThat(lines.get(0).get("open").asBoolean()).isFalse();
		assertThat(lines.get(1).get("open").asBoolean()).isTrue();
	}

	@Test
	void badSchedulesGiveReasons() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/products", product("""
				{"name":"A","tier":"CLASSIC","privacy":"shared","schedule":{"weekdays":["mon","funday"],"mode":"repeating",
				 "windows":[{"from":"08:00","to":"10:00"},{"from":"09:30","to":"11:00"},{"from":"12:00","to":"11:00"}],
				 "everyMinutes":20},"prices":[{"peopleType":"adult","price":5}]},
				{"name":"B","tier":"CLASSIC","privacy":"shared","schedule":{"weekdays":[],"mode":"fixed","times":[]},
				 "prices":[{"peopleType":"adult","price":5}]},
				{"name":"D","tier":"CLASSIC","privacy":"shared","schedule":{"weekdays":["sun"],"mode":"sometimes"},
				 "prices":[{"peopleType":"adult","price":5}]}""", null));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("options[0].schedule.weekdays: each one of mon, tue, wed, thu, fri, sat, sun",
				"options[0].schedule.windows[2].to: after from", "options[0].schedule.windows: they overlap",
				"options[0].schedule.everyMinutes: 15, 30, 45 or 60", "options[1].schedule.weekdays: 1 to 7 days",
				"options[1].schedule.times: 1 to 48 times", "options[2].schedule.mode: fixed, repeating, open or none");
	}

	@Test
	void peopleArePricedPerOption() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product(WEEKDAY_TRAVELERS + "," + BY_TYPE, null)));
		String id = product.get("id").asString();
		String travelers = product.get("options").get(0).get("id").asString();
		String byType = product.get("options").get(1).get("id").asString();
		JsonNode types = product.get("options").get(1).get("people").get("types");
		assertThat(types.toString()).isEqualTo("[{\"code\":\"adult\",\"minAge\":18,\"maxAge\":64},"
				+ "{\"code\":\"senior\",\"minAge\":65,\"maxAge\":99},{\"code\":\"child\",\"minAge\":4,\"maxAge\":12}]");
		assertThat(product.get("options").get(1).get("prices").get(1).get("peopleType").asString()).isEqualTo("senior");
		// From = the lowest adult or traveler price.
		assertThat(product.get("priceFrom").decimalValue()).isEqualByComparingTo("30");

		JsonNode t = created(owner.post("/api/bookings", manual(id, travelers, this.monday, "08:00", "{\"traveler\":3}")));
		assertThat(t.get("total").decimalValue()).isEqualByComparingTo("90");
		assertThat(t.get("price").get("people").get(0).get("label").asString()).isEqualTo("Traveler");
		// (Type codes on a travelers option are accepted as travelers: see oldClientsMaySendTypeCodes...)
		assertThat(owner.post("/api/bookings/quote", manual(id, travelers, this.monday, "08:00", "{\"pet\":1}")).body())
			.contains("people.pet: not a people type of this option");
		JsonNode b = created(owner.post("/api/bookings", manual(id, byType, this.monday, "10:00",
				"{\"adult\":1,\"senior\":1,\"child\":2}")));
		assertThat(b.get("total").decimalValue()).isEqualByComparingTo("130");

		// Public form: people per option, tickets per code.
		JsonNode options = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options");
		assertThat(options.get(0).get("people").toString()).isEqualTo("{\"mode\":\"travelers\",\"types\":[],\"vehicles\":[]}");
		assertThat(options.get(1).get("people").get("types").get(1).get("label").asString()).isEqualTo("Senior");
		assertThat(client().post("/api/public/requests", request(id, travelers, "08:00", "{\"traveler\":2}"))
			.statusCode()).isEqualTo(201);
		assertThat(JSON.readTree(client().post("/api/public/requests", request(id, travelers, "08:00", "{\"pet\":2}"))
			.body()).get("reasons").get("tickets").asString()).isEqualTo("invalid");

		HttpResponse<String> bad = owner.post("/api/products", product("""
				{"name":"A","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				 "people":{"mode":"byType","types":[{"code":"senior","minAge":60},{"code":"youth","minAge":13,"maxAge":70},
				           {"code":"pet"},{"code":"senior"}]},"prices":[{"peopleType":"youth","price":5}]},
				{"name":"B","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},
				 "prices":[{"peopleType":"adult","price":5}]},
				{"name":"C","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"people":{"mode":"groups"},
				 "prices":[{"peopleType":"traveler","price":5}]}""", null));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("options[0].people.types[2].code: one of adult, senior, youth, child, infant",
				"options[0].people.types[3].code: already in the list", "options[0].people.types: Adult is required",
				"options[0].people.types: the ages of Youth and Senior overlap",
				"options[0].prices: a price for Senior is required", "options[1].prices[0].peopleType: not an enabled people type",
				"options[1].prices: a price for Traveler is required", "options[2].people.mode: travelers, byType, byVehicle or bySeat");
	}

	@Test
	void oldClientsMaySendTypeCodesForATravelersOption() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product(WEEKDAY_TRAVELERS + "," + BY_TYPE, null)));
		String id = product.get("id").asString();
		String travelers = product.get("options").get(0).get("id").asString();
		String byType = product.get("options").get(1).get("id").asString();
		// Back office: {"adult":2,"child":1} on a travelers option = 3 travelers.
		JsonNode manual = created(owner.post("/api/bookings", manual(id, travelers, this.monday, "08:00",
				"{\"adult\":2,\"child\":1}")));
		assertThat(manual.get("price").get("people")).hasSize(1);
		assertThat(manual.get("price").get("people").get(0).get("code").asString()).isEqualTo("traveler");
		assertThat(manual.get("price").get("people").get(0).get("count").asInt()).isEqualTo(3);
		assertThat(manual.get("total").decimalValue()).isEqualByComparingTo("90");
		// The public booking site: the same.
		String reference = JSON.readTree(client().post("/api/public/requests", request(id, travelers, "08:30",
				"{\"adult\":1,\"child\":1,\"infant\":0}")).body()).get("reference").asString();
		assertThat(this.jdbc.queryForObject("SELECT people -> 0 ->> 'code' FROM bookings WHERE reference = ?",
				String.class, reference)).isEqualTo("traveler");
		assertThat(this.jdbc.queryForObject("SELECT people_count FROM bookings WHERE reference = ?", Integer.class,
				reference)).isEqualTo(2);
		// Unknown codes are still refused; a byType option still needs its own codes.
		assertThat(JSON.readTree(client().post("/api/public/requests", request(id, travelers, "08:30",
				"{\"adult\":1,\"pet\":1}")).body()).get("reasons").get("tickets").asString()).isEqualTo("invalid");
		assertThat(owner.post("/api/bookings/quote", manual(id, byType, this.monday, "10:00", "{\"traveler\":2}")).body())
			.contains("people.traveler: not a people type of this option");
	}

	@Test
	void additionalInfoIsCleanedReducedAndPublic() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String info = """
				{"content":{"type":"doc","content":[
				 {"type":"heading","attrs":{"level":1},"content":[{"type":"text","text":"Gone"}]},
				 {"type":"paragraph","attrs":{"textAlign":"center"},"content":[
				   {"type":"text","text":"Bring ","marks":[{"type":"textStyle","attrs":{"color":"#ff0000"}}]},
				   {"type":"text","text":"water","marks":[{"type":"bold"},{"type":"underline"}]},
				   {"type":"text","text":" map","marks":[{"type":"link","attrs":{"href":"https://maps.example"}}]}]},
				 {"type":"image","attrs":{"src":"https://cdn.example/x.png"}},
				 {"type":"bulletList","content":[{"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"Hat"}]}]}]},
				 {"type":"table","content":[{"type":"tableRow","content":[
				   {"type":"tableHeader","attrs":{"colspan":2,"colwidth":[100,50]},"content":[{"type":"paragraph","content":[{"type":"text","text":"H"}]}]}]},
				   {"type":"tableRow","content":[{"type":"tableCell","content":[{"type":"paragraph","content":[{"type":"text","text":"C"}]}]}]}]}]},
				 "html":"<script>alert(1)</script>"}""";
		JsonNode created = created(owner.post("/api/products", product(BY_TYPE, info)));
		String id = created.get("id").asString();
		assertThat(created.get("additionalInfo").get("html").asString()).isEqualTo("<p>Bring <strong>water</strong>"
				+ "<a href=\"https://maps.example\" rel=\"noopener noreferrer nofollow\"> map</a></p><ul><li><p>Hat</p></li></ul>"
				+ "<table><thead><tr><th><p>H</p></th></tr></thead><tbody><tr><td><p>C</p></td></tr></tbody></table>");
		assertThat(created.get("additionalInfo").get("content").toString()).doesNotContain("heading", "image",
				"textAlign", "colwidth", "underline", "textStyle");
		JsonNode publicInfo = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("additionalInfo");
		assertThat(publicInfo.toString()).isEqualTo("{\"html\":" + JSON.writeValueAsString(
				created.get("additionalInfo").get("html").asString()) + "}");

		// Left out on edit: kept. Content null: cleared. Too big or not a document: 400.
		assertThat(ok(owner.put("/api/products/" + id, product(BY_TYPE, null))).get("additionalInfo"))
			.isEqualTo(created.get("additionalInfo"));
		assertThat(ok(owner.put("/api/products/" + id, product(BY_TYPE, "{\"content\":null}"))).get("additionalInfo")
			.isNull()).isTrue();
		String big = "{\"content\":{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\","
				+ "\"text\":\"" + "a".repeat(100 * 1024) + "\"}]}]}}";
		assertThat(owner.put("/api/products/" + id, product(BY_TYPE, big)).body())
			.contains("additionalInfo.content: 100 KB at most");
		assertThat(owner.put("/api/products/" + id, product(BY_TYPE, "{\"content\":\"<p>x</p>\"}")).body())
			.contains("additionalInfo.content: a Tiptap document");
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("additionalInfo").isNull()).isTrue();
	}

	@Test
	void theV41AndV42MigrationsMoveOldOptions() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/products", product(BY_TYPE, null))).get("id").asString();
		// The old shape: startTimes only, adult/child prices, a meal with per-type prices.
		this.jdbc.update("""
				UPDATE products SET
				  options = jsonb_build_array((options -> 0) - 'schedule' - 'people'
				     || '{"startTimes":["08:00","14:00"],"prices":[{"peopleType":"child","price":12.00,"oldPrice":null},
				          {"peopleType":"adult","price":25.00,"oldPrice":30.00}]}'::jsonb,
				     (options -> 0) - 'schedule' - 'people' || '{"id":"6f1e0c2a-3333-4333-8333-333333333333",
				       "name":"Kids","startTimes":[],"prices":[{"peopleType":"child","price":9.50,"oldPrice":11.00},
				       {"peopleType":"infant","price":0.00,"oldPrice":null}]}'::jsonb),
				  extras = '[{"id":"6f1e0c2a-4444-4444-8444-444444444444","name":"Lunch","type":"meal","pricing":"perPerson",
				             "price":null,"peopleTypePrices":[{"peopleType":"child","price":6},{"peopleType":"adult","price":12}]}]'""");
		this.jdbc.execute(Files.readString(Path.of("src/main/resources/db/migration/V41__option_schedule.sql")));
		try (Connection connection = this.dataSource.getConnection()) {
			new V42__option_people_travelers().migrate(new Context() {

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
		JsonNode migrated = ok(owner.get("/api/products/" + id));
		JsonNode first = migrated.get("options").get(0);
		assertThat(first.get("schedule").toString()).isEqualTo("{\"weekdays\":[\"mon\",\"tue\",\"wed\",\"thu\",\"fri\","
				+ "\"sat\",\"sun\"],\"mode\":\"fixed\",\"times\":[\"08:00\",\"14:00\"],\"windows\":[],\"everyMinutes\":null}");
		assertThat(first.get("people").toString()).isEqualTo("{\"mode\":\"travelers\",\"types\":[],\"vehicles\":[]}");
		assertThat(first.get("prices")).hasSize(1);
		assertThat(first.get("prices").get(0).get("peopleType").asString()).isEqualTo("traveler");
		assertThat(first.get("prices").get(0).get("price").decimalValue()).isEqualByComparingTo("25");
		assertThat(first.get("prices").get(0).get("oldPrice").decimalValue()).isEqualByComparingTo("30");
		// No adult: the lowest price (and its oldPrice).
		JsonNode second = migrated.get("options").get(1);
		assertThat(second.get("prices").get(0).get("price").decimalValue()).isEqualByComparingTo("0");
		assertThat(second.get("prices").get(0).get("oldPrice").isNull()).isTrue();
		assertThat(second.get("schedule").get("times")).isEmpty();
		JsonNode lunch = migrated.get("extras").get(0);
		assertThat(lunch.get("price").decimalValue()).isEqualByComparingTo("12");
		assertThat(lunch.get("peopleTypePrices").isNull()).isTrue();
		// A booking now counts travelers; running V42 again changes nothing.
		String before = this.jdbc.queryForObject("SELECT options::text FROM products", String.class);
		try (Connection connection = this.dataSource.getConnection()) {
			new V42__option_people_travelers().migrate(new Context() {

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
		assertThat(owner.post("/api/bookings/quote", manual(id, first.get("id").asString(), this.monday, "08:00",
				"{\"traveler\":2}")).body()).contains("\"total\":50.00");
	}

	// ---------------------------------------------------------------- helpers

	private String product(String options, String additionalInfo) {
		return """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[%s]%s}""".formatted(this.categoryId, options,
				(additionalInfo != null) ? ",\"additionalInfo\":" + additionalInfo : "");
	}

	private String manual(String productId, String optionId, LocalDate day, String time, String people) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"%s","people":%s,
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(productId, optionId, day,
				time, people);
	}

	private String request(String productId, String optionId, String time, String tickets) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"%s","tickets":%s,
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}""".formatted(productId, BRAND, optionId, this.monday,
				time, tickets, Instant.now().minusSeconds(60));
	}

	private JsonNode calendarDay(Client client, String id, String optionId, LocalDate day) throws Exception {
		return ok(client.get("/api/products/" + id + "/calendar?optionId=" + optionId + "&from=" + day + "&to=" + day))
			.get("days").get(0);
	}

	private JsonNode availabilityDay(String id, LocalDate day) throws Exception {
		JsonNode availability = ok(client().get("/api/public/availability?brand=" + BRAND + "&product=" + id + "&month="
				+ YearMonth.from(day)));
		for (JsonNode d : availability.get("days")) {
			if (d.get("date").asString().equals(day.toString())) {
				return d;
			}
		}
		throw new AssertionError("no day " + day);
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
