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

/**
 * Batch 6 (design/batch-6): perks per option, price by vehicle (vehicle class capacity), and the
 * "open hours" schedule mode.
 */
class PerksVehiclesOpenHoursIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testb6aa1";

	@Autowired
	private PublicFormController form;

	private String categoryId;

	private LocalDate day;

	private String van;

	private String minibus;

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
				VALUES (?, ?, 'B6 Tours', 'https://b6-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		this.van = created(owner.post("/api/config/vehicle-classes", "{\"name\":\"Test B6 van\",\"capacity\":8}"))
			.get("id").asString();
		this.minibus = created(owner.post("/api/config/vehicle-classes",
				"{\"name\":\"Test B6 minibus\",\"capacity\":16}")).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test B6%'");
	}

	@Test
	void eachOptionOffersOnlyItsPerks() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product("""
				[{"name":"Group","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null}},
				 {"name":"Private","privacy":"private","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":50}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null}}]""", PERKS)));
		String id = product.get("id").asString();
		String lunch = product.get("extras").get(0).get("id").asString();
		String quad = product.get("extras").get(1).get("id").asString();
		// Left out (old clients): every perk.
		assertThat(product.get("options").get(0).get("perkIds").toString())
			.isEqualTo("[\"" + lunch + "\",\"" + quad + "\"]");

		// Group: lunch only (an unknown id is dropped); Private: none.
		String options = """
				[{"id":"%s","name":"Group","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null},"perkIds":["%s","%s"]},
				 {"id":"%s","name":"Private","privacy":"private","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":50}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null},"perkIds":[]}]"""
			.formatted(product.get("options").get(0).get("id").asString(), lunch, UUID.randomUUID(),
					product.get("options").get(1).get("id").asString());
		String perks = PERKS.replace("{\"type\":\"food_drinks\"", "{\"id\":\"" + lunch + "\",\"type\":\"food_drinks\"")
			.replace("{\"type\":\"experience\"", "{\"id\":\"" + quad + "\",\"type\":\"experience\"");
		JsonNode saved = ok(owner.put("/api/products/" + id, product(options, perks)));
		String group = saved.get("options").get(0).get("id").asString();
		assertThat(saved.get("options").get(0).get("perkIds").toString()).isEqualTo("[\"" + lunch + "\"]");
		assertThat(saved.get("options").get(1).get("perkIds")).isEmpty();

		// Bookings: only the option's perks.
		HttpResponse<String> bad = owner.post("/api/bookings/quote", manual(id, group, "09:00", 2,
				",\"extras\":[{\"id\":\"" + quad + "\"}]"));
		assertThat(bad.body()).contains("extras[0].id: not a perk of this option");
		JsonNode okQuote = ok(owner.post("/api/bookings/quote", manual(id, group, "09:00", 2,
				",\"extras\":[{\"id\":\"" + lunch + "\"}]")));
		assertThat(okQuote.get("ok").asBoolean()).as(okQuote.toString()).isTrue();

		// The public form: each option's perks.
		JsonNode view = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		assertThat(view.get("options").get(0).get("perkIds").toString()).isEqualTo("[\"" + lunch + "\"]");
		assertThat(view.get("options").get(1).get("perkIds")).isEmpty();

		// A perk removed from the product leaves every option.
		JsonNode removed = ok(owner.put("/api/products/" + id, product(options,
				"[" + perks.substring(perks.indexOf("{\"id\":\"" + quad))))); // only the quad left
		assertThat(removed.get("options").get(0).get("perkIds")).isEmpty();
	}

	@Test
	void anOptionCanBePricedPerVehicle() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String comfort = this.jdbc.queryForObject("SELECT id::text FROM vehicle_classes WHERE name = 'Comfort'",
				String.class);
		// Checks: a class without a capacity, rows shape.
		HttpResponse<String> bad = owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":80},{"vehicleClassId":"%s","price":150}]"""
			.formatted(comfort, this.minibus)), "[]"));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains(
				"options[0].people.vehicles[0].vehicleClassId: give this vehicle class a capacity first");
		assertThat(owner.post("/api/products", product(vehicleOption("[]"), "[]")).body())
			.contains("options[0].people.vehicles: 1 to 10 vehicles");

		// maxPeople is the class capacity (a sent value is ignored).
		this.jdbc.update("UPDATE vehicle_classes SET capacity = 12 WHERE id = ?::uuid", this.minibus);
		JsonNode product = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","maxPeople":3,"price":150},{"vehicleClassId":"%s","price":100}]"""
			.formatted(this.minibus, this.van)), "[]")));
		String id = product.get("id").asString();
		JsonNode option = product.get("options").get(0);
		String optionId = option.get("id").asString();
		assertThat(option.get("people").get("mode").asString()).isEqualTo("byVehicle");
		assertThat(option.get("people").get("vehicles").get(0).get("maxPeople").asInt()).isEqualTo(12);
		assertThat(option.get("people").get("vehicles").get(1).get("maxPeople").asInt()).isEqualTo(8);
		// The prices are made from the rows, cheapest first.
		assertThat(option.get("prices").get(0).get("peopleType").asString()).isEqualTo(this.van);
		assertThat(option.get("prices").get(0).get("price").decimalValue()).isEqualByComparingTo("100");

		// Bookings: the cheapest vehicle that fits, priced once.
		JsonNode five = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 5, "")));
		assertThat(five.get("ok").asBoolean()).as(five.toString()).isTrue();
		assertThat(five.get("price").get("total").decimalValue()).isEqualByComparingTo("100");
		assertThat(five.get("price").get("people").get(0).get("label").asString()).isEqualTo("Travelers (Test B6 van)");
		JsonNode ten = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 10, "")));
		assertThat(ten.get("price").get("total").decimalValue()).isEqualByComparingTo("150");
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 13, "")).body())
			.contains("vehicleClassId: no vehicle fits 13 people");
		// Staff may override with a smaller vehicle (a warning).
		JsonNode override = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 10,
				",\"vehicleClassId\":\"" + this.van + "\"")));
		assertThat(override.get("ok").asBoolean()).isTrue();
		assertThat(override.get("warnings").toString()).contains("vehicle_too_small");
		JsonNode booked = created(owner.post("/api/bookings", manual(id, optionId, "09:00", 6, "")));
		assertThat(booked.get("vehicleClass").get("id").asString()).isEqualTo(this.van);

		// The class capacity is followed live: a bigger van takes 10 people now.
		ok(owner.put("/api/config/vehicle-classes/" + this.van, "{\"name\":\"Test B6 van\",\"capacity\":10}"));
		assertThat(ok(owner.get("/api/products/" + id)).get("options").get(0).get("people").get("vehicles").get(1)
			.get("maxPeople").asInt()).isEqualTo(10);
		JsonNode tenNow = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 10, "")));
		assertThat(tenNow.get("price").get("total").decimalValue()).isEqualByComparingTo("100");
		ok(owner.put("/api/config/vehicle-classes/" + this.van, "{\"name\":\"Test B6 van\",\"capacity\":8}"));

		// Batch 10: per seat = the price x the people; a wrong value is refused; the default is VEHICLE.
		assertThat(option.get("people").get("vehicleCharge").asString()).isEqualTo("VEHICLE");
		assertThat(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":100}]""".formatted(this.van)).replace("\"mode\":\"byVehicle\"",
				"\"mode\":\"byVehicle\",\"vehicleCharge\":\"seat\""), "[]").replace("Agafay", "Seat tour")).body())
			.contains("options[0].people.vehicleCharge: VEHICLE or SEAT");
		JsonNode seats = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":15}]""".formatted(this.van)).replace("\"mode\":\"byVehicle\"",
				"\"mode\":\"byVehicle\",\"vehicleCharge\":\"SEAT\""), "[]").replace("Agafay", "Seat tour 2")));
		JsonNode seatQuote = ok(owner.post("/api/bookings/quote", manual(seats.get("id").asString(),
				seats.get("options").get(0).get("id").asString(), "09:00", 4, "")));
		assertThat(seatQuote.get("price").get("total").decimalValue()).isEqualByComparingTo("60");
		assertThat(seatQuote.get("price").get("people").get(0).get("label").asString())
			.isEqualTo("Travelers (Test B6 van, per seat)");
		JsonNode seatView = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + seats.get("id").asString()))
			.get("product");
		assertThat(seatView.get("options").get(0).get("people").get("vehicleCharge").asString()).isEqualTo("SEAT");

		// The public form: the vehicles (cheapest first), WhatsApp when none fits, the customer's pick.
		JsonNode view = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		JsonNode vehicles = view.get("options").get(0).get("people").get("vehicles");
		assertThat(vehicles.get(0).get("name").asString()).isEqualTo("Test B6 van");
		assertThat(vehicles.get(1).get("maxPeople").asInt()).isEqualTo(12);
		Client visitor = client();
		HttpResponse<String> tooMany = visitor.post("/api/public/requests", request(id, optionId, "09:00", 13, null));
		assertThat(tooMany.statusCode()).isEqualTo(400);
		assertThat(tooMany.body()).contains("\"tickets\":\"no_vehicle_fits\"");
		HttpResponse<String> tooSmall = visitor.post("/api/public/requests", request(id, optionId, "09:00", 9, this.van));
		assertThat(tooSmall.body()).contains("\"vehicle\":\"too_small\"");
		HttpResponse<String> picked = visitor.post("/api/public/requests",
				request(id, optionId, "09:00", 3, this.minibus));
		assertThat(picked.statusCode()).as(picked.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT total FROM bookings WHERE source = 'FORM'", java.math.BigDecimal.class))
			.isEqualByComparingTo("150");
	}

	@Test
	void openHoursHaveNoStartTime() throws Exception {
		Client owner = loggedIn("owner@example.com");
		assertThat(owner.post("/api/products", product(openOption("[]"), "[]")).body())
			.contains("options[0].schedule.windows: 1 to 6 windows");
		JsonNode product = created(owner.post("/api/products", product(openOption("""
				[{"from":"14:00","to":"17:00"},{"from":"09:00","to":"12:00"}]"""), "[]")));
		String id = product.get("id").asString();
		JsonNode option = product.get("options").get(0);
		String optionId = option.get("id").asString();
		assertThat(option.get("startTimes")).isEmpty();
		assertThat(option.get("schedule").get("mode").asString()).isEqualTo("open");
		assertThat(option.get("schedule").get("windows").get(0).get("from").asString()).isEqualTo("09:00");

		// Bookings: no start time (one sent is dropped).
		JsonNode booked = created(owner.post("/api/bookings", manual(id, optionId, null, 2, "")));
		assertThat(booked.get("startTime").isNull()).isTrue();
		JsonNode dropped = created(owner.post("/api/bookings", manual(id, optionId, "10:00", 2, "")));
		assertThat(dropped.get("startTime").isNull()).isTrue();
		assertThat(dropped.get("cardText").asString()).doesNotContain("null");

		// The public form: the windows, and a request without a time.
		JsonNode view = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		assertThat(view.get("options").get(0).get("scheduleMode").asString()).isEqualTo("open");
		assertThat(view.get("options").get(0).get("windows").toString())
			.isEqualTo("[{\"from\":\"09:00\",\"to\":\"12:00\"},{\"from\":\"14:00\",\"to\":\"17:00\"}]");
		HttpResponse<String> request = client().post("/api/public/requests", request(id, optionId, null, 2, null));
		assertThat(request.statusCode()).as(request.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE start_time IS NULL", Integer.class))
			.isEqualTo(3);

		// Other modes still need a time.
		JsonNode fixed = created(owner.post("/api/products", product("""
				[{"name":"Fixed","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"traveler","price":20}],
				  "people":{"mode":"travelers"},"capacity":{"minPeople":1,"maxPeople":10}}]""", "[]")
			.replace("Agafay", "Fixed tour")));
		assertThat(owner.post("/api/bookings/quote", manual(fixed.get("id").asString(),
				fixed.get("options").get(0).get("id").asString(), null, 2, "")).body())
			.contains("startTime: HH:mm");
	}

	// ---------------------------------------------------------------- helpers

	private static final String PERKS = """
			[{"type":"food_drinks","item":"lunch","pricing":"perPerson","price":10},
			 {"type":"experience","item":"quad","pricing":"perGroup","price":40}]""";

	private String vehicleOption(String rows) {
		return """
				[{"name":"Transfer","privacy":"private","startTimes":["09:00"],
				  "people":{"mode":"byVehicle","vehicles":%s},"capacity":{"minPeople":1,"maxPeople":20}}]""".formatted(rows);
	}

	private String openOption(String windows) {
		return """
				[{"name":"Garden","privacy":"shared","people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":15}],
				  "schedule":{"weekdays":["mon","tue","wed","thu","fri","sat","sun"],"mode":"open","windows":%s},
				  "capacity":{"minPeople":1,"maxPeople":10}}]""".formatted(windows);
	}

	private String product(String options, String extras) {
		return """
				{"name":"Agafay","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":%s,"extras":%s,"faqs":[]}""".formatted(this.categoryId, options, extras);
	}

	private String manual(String productId, String optionId, String time, int people, String more) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s",%s"people":{"traveler":%d}%s,
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}"""
			.formatted(productId, optionId, this.day, (time != null) ? "\"startTime\":\"" + time + "\"," : "", people,
					more)
			.replace("{\"traveler\":", "{\"traveler\":");
	}

	private String request(String productId, String optionId, String time, int people, String vehicle) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s",%s"tickets":{"traveler":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(productId, BRAND, optionId, this.day, (time != null) ? "\"time\":\"" + time + "\"," : "", people,
					(vehicle != null) ? "\"vehicleClassId\":\"" + vehicle + "\"," : "", Instant.now().minusSeconds(60));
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
