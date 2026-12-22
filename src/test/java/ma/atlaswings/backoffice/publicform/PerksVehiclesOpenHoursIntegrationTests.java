package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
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

		// Batch 13: byVehicle is the whole vehicle only (no vehicleCharge); SEAT is the bySeat mode now.
		assertThat(option.get("people").has("vehicleCharge")).isFalse();
		assertThat(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":15}]""".formatted(this.van)).replace("\"mode\":\"byVehicle\"",
				"\"mode\":\"byVehicle\",\"vehicleCharge\":\"SEAT\""), "[]").replace("Agafay", "Seat tour")).body())
			.contains("options[0].people.vehicleCharge: SEAT is now the bySeat mode");
		JsonNode whole = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":100}]""".formatted(this.van)).replace("\"mode\":\"byVehicle\"",
				"\"mode\":\"byVehicle\",\"vehicleCharge\":\"VEHICLE\""), "[]").replace("Agafay", "Whole tour")));
		assertThat(whole.get("options").get(0).get("people").has("vehicleCharge")).isFalse();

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

	@Test
	void bySeatPricesEverySeatAtTheRangeOfTheCount() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Van (8 seats): 1-4 at 15, 5-8 at 12 (was 14). Minibus (16 seats): 1-8 at 14, 9-16 at 10.
		String cards = """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":4,"price":15},{"from":5,"to":8,"price":12,"oldPrice":14}]},
				 {"vehicleClassId":"%s","seatRanges":[{"from":1,"to":8,"price":14},{"from":9,"to":16,"price":10}]}]"""
			.formatted(this.van, this.minibus);
		JsonNode all = created(owner.post("/api/products", product(seatOption("ALL_SEATS", cards), "[]")));
		String id = all.get("id").asString();
		String optionId = all.get("options").get(0).get("id").asString();
		JsonNode people = ok(owner.get("/api/products/" + id)).get("options").get(0).get("people");
		assertThat(people.get("mode").asString()).isEqualTo("bySeat");
		assertThat(people.get("seatRule").asString()).isEqualTo("ALL_SEATS");
		assertThat(people.has("vehicleCharge")).isFalse();
		assertThat(people.get("vehicles").get(0).get("maxPeople").asInt()).isEqualTo(8);
		assertThat(people.get("vehicles").get(0).get("price").decimalValue()).isEqualByComparingTo("12");
		assertThat(ranges(people.get("vehicles").get(0))).isEqualTo("1-4:15.00:null 5-8:12.00:14.00");
		assertThat(all.get("priceFrom").decimalValue()).isEqualByComparingTo("10");

		// ALL_SEATS: the range of the seat count prices every seat. Left out = the lowest total that fits.
		JsonNode six = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 6, "")));
		assertThat(six.get("ok").asBoolean()).as(six.toString()).isTrue();
		assertThat(six.get("price").get("total").decimalValue()).isEqualByComparingTo("72"); // 6 x 12 (van)
		JsonNode line = six.get("price").get("people").get(0);
		assertThat(line.get("label").asString()).isEqualTo("Seats (Test B6 van)");
		assertThat(line.get("count").asInt()).isEqualTo(6);
		assertThat(line.get("unitPrice").decimalValue()).isEqualByComparingTo("12");
		assertThat(ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 10, ""))).get("price")
			.get("total").decimalValue()).isEqualByComparingTo("100"); // 10 x 10 (minibus)
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 9,
				",\"vehicleClassId\":\"" + this.van + "\"")).body()).contains("vehicleClassId: this vehicle has 8 seats");
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 17, "")).body())
			.contains("vehicleClassId: no vehicle fits 17 people");
		JsonNode booked = created(owner.post("/api/bookings", manual(id, optionId, "09:00", 6, "")));
		assertThat(booked.get("vehicleClass").get("id").asString()).isEqualTo(this.van);
		assertThat(booked.get("price").get("total").decimalValue()).isEqualByComparingTo("72");

		// Batch 15: "Step by step" was removed.
		HttpResponse<String> stepped = owner.post("/api/products", product(seatOption("STEPPED", cards), "[]")
			.replace("Agafay", "Stepped tour"));
		assertThat(stepped.statusCode()).isEqualTo(400);
		assertThat(stepped.body()).contains("options[0].people.seatRule: STEPPED was removed (ALL_SEATS only)");
		// Left out = ALL_SEATS.
		assertThat(created(owner.post("/api/products", product(seatOption("ALL_SEATS", cards)
			.replace("\"seatRule\":\"ALL_SEATS\",", ""), "[]").replace("Agafay", "No rule tour"))).get("options").get(0)
			.get("people").get("seatRule").asString()).isEqualTo("ALL_SEATS");

		// The public form: the mode, the rule, the cards with their ranges; day prices per range.
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		JsonNode formPeople = form.get("options").get(0).get("people");
		assertThat(formPeople.get("mode").asString()).isEqualTo("bySeat");
		assertThat(formPeople.get("seatRule").asString()).isEqualTo("ALL_SEATS");
		assertThat(formPeople.has("priceRanges")).isFalse();
		assertThat(formPeople.get("vehicles").get(0).get("vehicleClassId").asString()).isEqualTo(this.minibus);
		assertThat(formPeople.get("vehicles").get(1).get("name").asString()).isEqualTo("Test B6 van");
		assertThat(formPeople.get("vehicles").get(1).get("seatRanges").get(1).get("price").decimalValue())
			.isEqualByComparingTo("12");
		JsonNode dayPrices = dayPrices(id, optionId);
		assertThat(dayPrices.get(this.van + ":1").decimalValue()).isEqualByComparingTo("15");
		assertThat(dayPrices.get(this.van + ":5").decimalValue()).isEqualByComparingTo("12");
		assertThat(dayPrices.get(this.minibus + ":9").decimalValue()).isEqualByComparingTo("10");
		// A public booking: the server prices it (6 x 12); too many seats for the card is refused.
		HttpResponse<String> sent = client().post("/api/public/requests", request(id, optionId, "09:00", 6, this.van));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT total FROM bookings WHERE source = 'FORM'", java.math.BigDecimal.class))
			.isEqualByComparingTo("72");
		assertThat(client().post("/api/public/requests", request(id, optionId, "09:00", 9, this.van)).body())
			.contains("\"vehicle\":\"too_small\"");
	}

	@Test
	void theV61MigrationMakesSteppedOptionsAllSeats() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String cards = """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":4,"price":15},{"from":5,"to":8,"price":12,"oldPrice":14}]}]"""
			.formatted(this.van);
		JsonNode seat = created(owner.post("/api/products", product(seatOption("ALL_SEATS", cards), "[]")
			.replace("Agafay", "Old stepped tour")));
		String id = seat.get("id").asString();
		String optionId = seat.get("options").get(0).get("id").asString();
		// An old booking priced step by step keeps its lines.
		JsonNode old = created(owner.post("/api/bookings", manual(id, optionId, "09:00", 6, "")));
		this.jdbc.update("UPDATE products SET options = jsonb_set(options, '{0,people,seatRule}', '\"STEPPED\"') "
				+ "WHERE id = ?::uuid", id);
		String oldPeople = this.jdbc.queryForObject("SELECT people::text FROM bookings WHERE id = ?::uuid", String.class,
				old.get("id").asString());
		String sql = new org.springframework.core.io.ClassPathResource("db/migration/V61__by_seat_all_seats_only.sql")
			.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
		this.jdbc.execute(sql);

		JsonNode people = ok(owner.get("/api/products/" + id)).get("options").get(0).get("people");
		assertThat(people.get("seatRule").asString()).isEqualTo("ALL_SEATS");
		assertThat(ranges(people.get("vehicles").get(0))).isEqualTo("1-4:15.00:null 5-8:12.00:14.00");
		JsonNode quote = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 6, "")));
		assertThat(quote.get("price").get("total").decimalValue()).isEqualByComparingTo("72"); // 6 x 12, not 4 x 15 + 2 x 12
		assertThat(quote.get("price").get("people")).hasSize(1);
		assertThat(this.jdbc.queryForObject("SELECT people::text FROM bookings WHERE id = ?::uuid", String.class,
				old.get("id").asString())).isEqualTo(oldPeople);
		// Running it again changes nothing.
		String before = this.jdbc.queryForObject("SELECT string_agg(options::text, '|' ORDER BY id) FROM products",
				String.class);
		this.jdbc.execute(sql);
		assertThat(this.jdbc.queryForObject("SELECT string_agg(options::text, '|' ORDER BY id) FROM products",
				String.class)).isEqualTo(before);
	}

	@Test
	void travelersPriceRangesPriceEveryTicketAtTheRangeOfTheCount() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// 1-2 tickets at 100, from 3 at 90 (was 110), up to 10.
		JsonNode product = created(owner.post("/api/products", product(rangeOption("""
				[{"from":1,"to":2,"price":100},{"from":3,"to":10,"price":90,"oldPrice":110}]""", 12), "[]")
			.replace("Agafay", "Group tour")));
		String id = product.get("id").asString();
		String optionId = product.get("options").get(0).get("id").asString();
		JsonNode option = ok(owner.get("/api/products/" + id)).get("options").get(0);
		assertThat(option.get("people").get("mode").asString()).isEqualTo("travelers");
		assertThat(option.get("people").get("priceRanges")).hasSize(2);
		assertThat(option.get("people").get("priceRanges").get(1).get("oldPrice").decimalValue())
			.isEqualByComparingTo("110");
		// prices = the cheapest range (the sent price 999 is ignored).
		assertThat(option.get("prices")).hasSize(1);
		assertThat(option.get("prices").get(0).get("peopleType").asString()).isEqualTo("traveler");
		assertThat(option.get("prices").get(0).get("price").decimalValue()).isEqualByComparingTo("90");
		assertThat(option.get("prices").get(0).get("oldPrice").decimalValue()).isEqualByComparingTo("110");

		// 2 tickets: 2 x 100. 4 tickets: 4 x 90 (every ticket, one line).
		JsonNode two = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 2, "")));
		assertThat(two.get("price").get("total").decimalValue()).isEqualByComparingTo("200");
		JsonNode four = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 4, "")));
		assertThat(four.get("price").get("total").decimalValue()).isEqualByComparingTo("360");
		JsonNode line = four.get("price").get("people").get(0);
		assertThat(four.get("price").get("people")).hasSize(1);
		assertThat(line.get("code").asString()).isEqualTo("traveler");
		assertThat(line.get("count").asInt()).isEqualTo(4);
		assertThat(line.get("unitPrice").decimalValue()).isEqualByComparingTo("90");
		assertThat(line.get("amount").decimalValue()).isEqualByComparingTo("360");
		// More than the last range (max people 12, ranges up to 10).
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 11, "")).body())
			.contains("people: 11 travelers is more than the last price range (10)");

		// A day price change applies to the range's price: +10 % -> 110 and 99.
		ok(owner.put("/api/products/" + id + "/calendar/days", """
				{"dates":["%s"],"price":{"direction":"raise","type":"percent","value":10}}""".formatted(this.day)));
		JsonNode dayPrices = dayPrices(id, optionId);
		assertThat(dayPrices.get("traveler").decimalValue()).isEqualByComparingTo("99");
		assertThat(dayPrices.get("traveler:1").decimalValue()).isEqualByComparingTo("110");
		assertThat(dayPrices.get("traveler:3").decimalValue()).isEqualByComparingTo("99");
		JsonNode booked = created(owner.post("/api/bookings", manual(id, optionId, "09:00", 4, "")));
		assertThat(booked.get("price").get("total").decimalValue()).isEqualByComparingTo("396"); // 4 x 99

		// The public form: the ranges; the server price matches unit x N; too many tickets = over_max.
		JsonNode formPeople = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options").get(0).get("people");
		assertThat(formPeople.get("mode").asString()).isEqualTo("travelers");
		assertThat(formPeople.get("priceRanges").get(0).get("to").asInt()).isEqualTo(2);
		assertThat(formPeople.get("priceRanges").get(1).get("price").decimalValue()).isEqualByComparingTo("90");
		assertThat(formPeople.has("seatRule")).isFalse();
		HttpResponse<String> sent = client().post("/api/public/requests", request(id, optionId, "09:00", 2, null));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT total FROM bookings WHERE source = 'FORM'", java.math.BigDecimal.class))
			.isEqualByComparingTo(dayPrices.get("traveler:1").decimalValue().multiply(java.math.BigDecimal.valueOf(2)));
		assertThat(client().post("/api/public/requests", request(id, optionId, "09:00", 11, null)).body())
			.contains("\"tickets\":\"over_max\"");

		// No ranges: the single price as before; ranges are dropped from other modes.
		JsonNode plain = created(owner.post("/api/products", product(rangeOption("[]", 12), "[]")
			.replace("Agafay", "Plain tour")));
		assertThat(plain.get("options").get(0).get("people").has("priceRanges")).isFalse();
		assertThat(plain.get("options").get(0).get("prices").get(0).get("price").decimalValue())
			.isEqualByComparingTo("999");
		String seatWithRanges = seatOption("ALL_SEATS", """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":8,"price":15}]}]""".formatted(this.van))
			.replace("\"mode\":\"bySeat\",", "\"mode\":\"bySeat\",\"priceRanges\":[{\"from\":1,\"to\":2,\"price\":1}],");
		assertThat(created(owner.post("/api/products", product(seatWithRanges, "[]").replace("Agafay", "Seat tour")))
			.get("options").get(0).get("people").has("priceRanges")).isFalse();
	}

	@Test
	void badTravelersPriceRangesGiveReasons() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> gap = owner.post("/api/products", product(rangeOption("""
				[{"from":1,"to":2,"price":100},{"from":4,"to":10,"price":90}]""", 12), "[]"));
		assertThat(gap.statusCode()).isEqualTo(400);
		assertThat(gap.body()).contains("options[0].people.priceRanges[1].from: must be 3 (no gaps or overlaps)");
		assertThat(owner.post("/api/products", product(rangeOption("""
				[{"from":2,"to":10,"price":90}]""", 12), "[]")).body())
			.contains("options[0].people.priceRanges[0].from: must be 1");
		assertThat(owner.post("/api/products", product(rangeOption("""
				[{"from":1,"to":12,"price":90,"oldPrice":80}]""", 12), "[]")).body())
			.contains("options[0].people.priceRanges[0].oldPrice: old price must be higher");
		assertThat(owner.post("/api/products", product(rangeOption("""
				[{"from":1,"to":5,"price":100},{"from":6,"to":15,"price":90}]""", 12), "[]")).body())
			.contains("options[0].people.priceRanges: the last range ends after the option's 12 max people");
		StringBuilder eleven = new StringBuilder("[");
		for (int i = 1; i <= 11; i++) {
			eleven.append((i > 1) ? "," : "").append("{\"from\":").append(i).append(",\"to\":").append(i)
				.append(",\"price\":10}");
		}
		assertThat(owner.post("/api/products", product(rangeOption(eleven + "]", 12), "[]")).body())
			.contains("options[0].people.priceRanges: 1 to 10 ranges");
	}

	/** One travelers option with these ranges, max people, and a single price 999 (ignored with ranges). */
	private String rangeOption(String ranges, int maxPeople) {
		return """
				[{"name":"Group","privacy":"shared","startTimes":["09:00"],
				  "people":{"mode":"travelers","priceRanges":%s},"prices":[{"peopleType":"traveler","price":999}],
				  "capacity":{"minPeople":1,"maxPeople":%d}}]""".formatted(ranges, maxPeople);
	}

	/** The option's day prices on this.day (public availability). */
	private JsonNode dayPrices(String productId, String optionId) throws Exception {
		for (JsonNode d : ok(client().get("/api/public/availability?brand=" + BRAND + "&product=" + productId
				+ "&month=" + java.time.YearMonth.from(this.day))).get("days")) {
			if (d.get("date").asString().equals(this.day.toString())) {
				return d.get("prices").get(optionId);
			}
		}
		throw new AssertionError("no day " + this.day);
	}

	@Test
	void badSeatRangesGiveReasons() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/products", product(seatOption("SOMETIMES", """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":4,"price":15},{"from":6,"to":8,"price":12}]},
				 {"vehicleClassId":"%s","seatRanges":[{"from":2,"to":8,"price":14}]},
				 {"vehicleClassId":"%s","seatRanges":[]}]""".formatted(this.van, this.minibus, this.van)), "[]"));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].people.seatRule: ALL_SEATS",
				"options[0].people.vehicles[0].seatRanges[1].from: must be 5 (no gaps or overlaps)",
				"options[0].people.vehicles[1].seatRanges[0].from: must be 1",
				"options[0].people.vehicles[2].vehicleClassId: already in the list");
		HttpResponse<String> more = owner.post("/api/products", product(seatOption("ALL_SEATS", """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":9,"price":15}]},
				 {"vehicleClassId":"%s","seatRanges":[{"from":1,"to":0,"price":1}]}]"""
			.formatted(this.van, this.minibus)), "[]"));
		assertThat(more.body()).contains("options[0].people.vehicles[1].seatRanges[0].to: at least from (1)");
		HttpResponse<String> tooLong = owner.post("/api/products", product(seatOption("ALL_SEATS", """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":9,"price":15,"oldPrice":15}]}]"""
			.formatted(this.van)), "[]"));
		assertThat(tooLong.body()).contains("options[0].people.vehicles[0].seatRanges[0].oldPrice: old price must be higher");
		HttpResponse<String> overCapacity = owner.post("/api/products", product(seatOption("ALL_SEATS", """
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":9,"price":15}]}]""".formatted(this.van)), "[]"));
		assertThat(overCapacity.body())
			.contains("options[0].people.vehicles[0].seatRanges: the last range ends after the vehicle's 8 seats");
		assertThat(owner.post("/api/products", product(seatOption("ALL_SEATS", """
				[{"vehicleClassId":"%s"}]""".formatted(this.van)), "[]")).body())
			.contains("options[0].people.vehicles[0].seatRanges: 1 to 10 ranges");
		assertThat(owner.post("/api/products", product(seatOption("ALL_SEATS", "[]").replace("bySeat", "byBike"), "[]"))
			.body()).contains("options[0].people.mode: travelers, byType, byVehicle or bySeat");
	}

	@Test
	void theV57MigrationMovesPerSeatVehiclesToBySeat() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode seat = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":15},{"vehicleClassId":"%s","price":11}]"""
			.formatted(this.van, this.minibus)), "[]").replace("Agafay", "Old seat tour")));
		JsonNode whole = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":100}]""".formatted(this.van)), "[]").replace("Agafay", "Old whole tour")));
		// The batch-10 shape: byVehicle + vehicleCharge.
		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(options, '{0,people,vehicleCharge}', '"SEAT"') WHERE id = ?::uuid""",
				seat.get("id").asString());
		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(options, '{0,people,vehicleCharge}', '"VEHICLE"') WHERE id = ?::uuid""",
				whole.get("id").asString());
		String sql = new org.springframework.core.io.ClassPathResource("db/migration/V57__by_seat_pricing.sql")
			.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
		this.jdbc.execute(sql);

		JsonNode people = ok(owner.get("/api/products/" + seat.get("id").asString())).get("options").get(0).get("people");
		assertThat(people.get("mode").asString()).isEqualTo("bySeat");
		assertThat(people.get("seatRule").asString()).isEqualTo("ALL_SEATS");
		assertThat(people.has("vehicleCharge")).isFalse();
		assertThat(ranges(people.get("vehicles").get(0))).isEqualTo("1-8:15.00:null");
		assertThat(people.get("vehicles").get(1).get("seatRanges").get(0).get("to").asInt()).isEqualTo(16);
		JsonNode quote = ok(owner.post("/api/bookings/quote", manual(seat.get("id").asString(),
				seat.get("options").get(0).get("id").asString(), "09:00", 4, ",\"vehicleClassId\":\"" + this.van + "\"")));
		assertThat(quote.get("price").get("total").decimalValue()).isEqualByComparingTo("60");
		assertThat(quote.get("price").get("people").get(0).get("label").asString()).isEqualTo("Seats (Test B6 van)");
		assertThat(this.jdbc.queryForObject("SELECT options::text FROM products WHERE id = ?::uuid", String.class,
				whole.get("id").asString())).doesNotContain("vehicleCharge").contains("\"byVehicle\"");
		// Running it again changes nothing.
		String before = this.jdbc.queryForObject("SELECT string_agg(options::text, '|' ORDER BY id) FROM products",
				String.class);
		this.jdbc.execute(sql);
		assertThat(this.jdbc.queryForObject("SELECT string_agg(options::text, '|' ORDER BY id) FROM products",
				String.class)).isEqualTo(before);
	}

	/** "from-to:price:oldPrice" per range, prices with 2 decimals. */
	private static String ranges(JsonNode vehicle) {
		List<String> parts = new java.util.ArrayList<>();
		vehicle.get("seatRanges").forEach((r) -> parts.add(r.get("from").asInt() + "-" + r.get("to").asInt() + ":"
				+ r.get("price").decimalValue().setScale(2) + ":"
				+ (r.get("oldPrice").isNull() ? "null" : r.get("oldPrice").decimalValue().setScale(2))));
		return String.join(" ", parts);
	}

	private String seatOption(String rule, String cards) {
		return """
				[{"name":"Shuttle","privacy":"shared","startTimes":["09:00"],
				  "people":{"mode":"bySeat","seatRule":"%s","vehicles":%s},"capacity":{"minPeople":1,"maxPeople":20}}]"""
			.formatted(rule, cards);
	}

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
