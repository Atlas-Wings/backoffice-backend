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
				[{"name":"Group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null}},
				 {"name":"Private","tier":"CLASSIC","privacy":"private","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":50}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null}}]""", PERKS)));
		String id = product.get("id").asString();
		String lunch = product.get("extras").get(0).get("id").asString();
		String quad = product.get("extras").get(1).get("id").asString();
		// Left out (old clients): every perk.
		assertThat(product.get("options").get(0).get("perkIds").toString())
			.isEqualTo("[\"" + lunch + "\",\"" + quad + "\"]");

		// Group: lunch only (an unknown id is dropped); Private: none.
		String options = """
				[{"id":"%s","name":"Group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				  "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":null},"perkIds":["%s","%s"]},
				 {"id":"%s","name":"Private","tier":"CLASSIC","privacy":"private","startTimes":["09:00"],"people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":50}],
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
		// Batch 18: a vehicle without a range for the group has no price (no "too small" override any more).
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 10,
				",\"vehicleClassId\":\"" + this.van + "\"")).body())
			.contains("vehicleClassId: this vehicle has no price for 10 people");
		JsonNode booked = created(owner.post("/api/bookings", manual(id, optionId, "09:00", 6, "")));
		assertThat(booked.get("vehicleClass").get("id").asString()).isEqualTo(this.van);

		// The class capacity is followed live (maxPeople); the ranges stay as saved (1-8 for the van): 10 people
		// still need the minibus; a smaller van can't take more than it holds.
		ok(owner.put("/api/config/vehicle-classes/" + this.van, "{\"name\":\"Test B6 van\",\"capacity\":10}"));
		assertThat(ok(owner.get("/api/products/" + id)).get("options").get(0).get("people").get("vehicles").get(1)
			.get("maxPeople").asInt()).isEqualTo(10);
		JsonNode tenNow = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 10, "")));
		assertThat(tenNow.get("price").get("total").decimalValue()).isEqualByComparingTo("150");
		ok(owner.put("/api/config/vehicle-classes/" + this.van, "{\"name\":\"Test B6 van\",\"capacity\":4}"));
		assertThat(ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 5, ""))).get("price")
			.get("total").decimalValue()).isEqualByComparingTo("150");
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

		// The public form: the vehicles (cheapest first), WhatsApp when none fits, the customer's pick. Each car has
		// its class cover image (the first one), or null.
		java.util.UUID second = java.util.UUID.randomUUID();
		java.util.UUID cover = java.util.UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO vehicle_class_images (id, vehicle_class_id, position, content_type, size_bytes, storage_key,
				                                  created_at)
				VALUES (?, ?::uuid, 2, 'image/png', 10, 'test/second.png', now()), (?, ?::uuid, 1, 'image/png', 10,
				        'test/cover.png', now())""", second, this.van, cover, this.van);
		JsonNode view = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		JsonNode vehicles = view.get("options").get(0).get("people").get("vehicles");
		assertThat(vehicles.get(0).get("name").asString()).isEqualTo("Test B6 van");
		assertThat(vehicles.get(0).get("imageUrl").asString())
			.isEqualTo("/api/public/vehicle-classes/" + this.van + "/images/" + cover);
		assertThat(vehicles.get(1).get("imageUrl").isNull()).isTrue();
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
				[{"name":"Fixed","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"traveler","price":20}],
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
		String seatWithRanges = vehicleOption("""
				[{"vehicleClassId":"%s","price":15}]""".formatted(this.van))
			.replace("\"mode\":\"byVehicle\",", "\"mode\":\"byVehicle\",\"priceRanges\":[{\"from\":1,\"to\":2,\"price\":1}],");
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
				[{"name":"Group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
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
	void eachOptionKeepsItsOwnAddOnOrder() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String three = """
				[{"type":"food_drinks","item":"lunch","pricing":"perPerson","price":10},
				 {"type":"experience","item":"quad","pricing":"perGroup","price":40},
				 {"type":"experience","item":"buggy","pricing":"perGroup","price":60}]""";
		String twoOptions = """
				[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},
				  "prices":[{"peopleType":"traveler","price":20}],"capacity":{"minPeople":1,"maxPeople":10}},
				 {"name":"Evening","tier":"CLASSIC","privacy":"shared","startTimes":["18:00"],"people":{"mode":"travelers"},
				  "prices":[{"peopleType":"traveler","price":20}],"capacity":{"minPeople":1,"maxPeople":10}}]""";
		JsonNode created = created(owner.post("/api/products", product(twoOptions, three)));
		String id = created.get("id").asString();
		JsonNode extras = created.get("extras");
		String lunch = extras.get(0).get("id").asString();
		String quad = extras.get(1).get("id").asString();
		String buggy = extras.get(2).get("id").asString();
		// Left out: every add-on in the product's order.
		assertThat(ids(created.get("options").get(0).get("perkIds"))).containsExactly(lunch, quad, buggy);
		// Each option its own order (and an id sent twice, or not of the product, is dropped).
		String ordered = twoOptions
			.replace("\"name\":\"Morning\",", "\"name\":\"Morning\",\"perkIds\":[\"" + buggy + "\",\"" + lunch + "\",\""
					+ buggy + "\",\"" + UUID.randomUUID() + "\"],")
			.replace("\"name\":\"Evening\",", "\"name\":\"Evening\",\"perkIds\":[\"" + quad + "\",\"" + buggy + "\",\""
					+ lunch + "\"],");
		JsonNode saved = ok(owner.put("/api/products/" + id, product(ordered, extras.toString())));
		assertThat(ids(saved.get("options").get(0).get("perkIds"))).containsExactly(buggy, lunch);
		assertThat(ids(saved.get("options").get(1).get("perkIds"))).containsExactly(quad, buggy, lunch);
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product");
		assertThat(ids(form.get("options").get(0).get("perkIds"))).containsExactly(buggy, lunch);
		assertThat(ids(form.get("options").get(1).get("perkIds"))).containsExactly(quad, buggy, lunch);
	}

	private static List<String> ids(JsonNode array) {
		List<String> ids = new java.util.ArrayList<>();
		array.forEach((n) -> ids.add(n.asString()));
		return ids;
	}

	@Test
	void vehicleRangesPriceTheWholeVehicleByGroupSize() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Van (8 seats): 1-4 people 100, 5-8 people 130 (was 150). Minibus (16): 3-16 people 180.
		String rows = """
				[{"vehicleClassId":"%s","priceRanges":[{"from":1,"to":4,"price":100},{"from":5,"to":8,"price":130,"oldPrice":150}]},
				 {"vehicleClassId":"%s","priceRanges":[{"from":3,"to":16,"price":180}]}]""".formatted(this.van, this.minibus);
		JsonNode created = created(owner.post("/api/products", product(vehicleOption(rows), "[]")));
		String id = created.get("id").asString();
		String optionId = created.get("options").get(0).get("id").asString();
		JsonNode people = ok(owner.get("/api/products/" + id)).get("options").get(0).get("people");
		assertThat(people.get("mode").asString()).isEqualTo("byVehicle");
		assertThat(people.has("seatRule")).isFalse();
		assertThat(ranges(people.get("vehicles").get(0))).isEqualTo("1-4:100.00:null 5-8:130.00:150.00");
		assertThat(people.get("vehicles").get(0).get("price").decimalValue()).isEqualByComparingTo("100"); // cheapest
		assertThat(people.get("vehicles").get(0).has("seatRanges")).isFalse();

		// The whole vehicle at the price of the range holding the group, the cheapest vehicle that has one.
		JsonNode two = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 2, "")));
		assertThat(two.get("price").get("total").decimalValue()).isEqualByComparingTo("100");
		JsonNode line = two.get("price").get("people").get(0);
		assertThat(line.get("label").asString()).isEqualTo("Travelers (Test B6 van)");
		assertThat(line.get("count").asInt()).isEqualTo(2);
		assertThat(line.get("unitPrice").decimalValue()).isEqualByComparingTo("100");
		assertThat(ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 5, ""))).get("price")
			.get("total").decimalValue()).isEqualByComparingTo("130");
		assertThat(ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 9, ""))).get("price")
			.get("total").decimalValue()).isEqualByComparingTo("180"); // only the minibus has 9
		// The minibus has no range for 2 people; nothing has 17.
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 2,
				",\"vehicleClassId\":\"" + this.minibus + "\"")).body())
			.contains("vehicleClassId: this vehicle has no price for 2 people");
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 17, "")).body())
			.contains("vehicleClassId: no vehicle fits 17 people");

		// The public form: the ranges per vehicle; day prices per range; the server price.
		JsonNode formPeople = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options").get(0).get("people");
		assertThat(formPeople.get("mode").asString()).isEqualTo("byVehicle");
		assertThat(formPeople.has("seatRule")).isFalse();
		JsonNode van = formPeople.get("vehicles").get(0);
		assertThat(van.get("vehicleClassId").asString()).isEqualTo(this.van);
		assertThat(van.get("priceRanges").get(1).get("price").decimalValue()).isEqualByComparingTo("130");
		JsonNode dayPrices = null;
		for (JsonNode d : ok(client().get("/api/public/availability?brand=" + BRAND + "&product=" + id + "&month="
				+ java.time.YearMonth.from(this.day))).get("days")) {
			if (d.get("date").asString().equals(this.day.toString())) {
				dayPrices = d.get("prices").get(optionId);
			}
		}
		assertThat(dayPrices.get(this.van + ":1").decimalValue()).isEqualByComparingTo("100");
		assertThat(dayPrices.get(this.van + ":5").decimalValue()).isEqualByComparingTo("130");
		assertThat(dayPrices.get(this.minibus + ":3").decimalValue()).isEqualByComparingTo("180");
		HttpResponse<String> sent = client().post("/api/public/requests", request(id, optionId, "09:00", 6, null));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT total FROM bookings WHERE source = 'FORM'", java.math.BigDecimal.class))
			.isEqualByComparingTo("130");
		assertThat(client().post("/api/public/requests", request(id, optionId, "09:00", 2, this.minibus)).body())
			.contains("\"vehicle\":\"too_small\"");
	}

	@Test
	void badVehicleRangesGiveReasons() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","priceRanges":[{"from":1,"to":4,"price":100},{"from":6,"to":8,"price":120}]},
				 {"vehicleClassId":"%s","priceRanges":[{"from":0,"to":8,"price":14}]}]""".formatted(this.van, this.minibus)),
				"[]"));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].people.vehicles[0].priceRanges[1].from: must be 5 (no gaps or overlaps)",
				"options[0].people.vehicles[1].priceRanges[0].from: 1 or more");
		assertThat(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","priceRanges":[{"from":1,"to":9,"price":100}]}]""".formatted(this.van)), "[]"))
			.body()).contains("options[0].people.vehicles[0].priceRanges: the last range ends after the vehicle's 8 seats");
		assertThat(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","priceRanges":[{"from":1,"to":4,"price":0}]}]""".formatted(this.van)), "[]"))
			.body()).contains("options[0].people.vehicles[0].priceRanges[0].price: more than 0");
		assertThat(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","priceRanges":[{"from":1,"to":4,"price":100,"oldPrice":90}]}]"""
			.formatted(this.van)), "[]")).body())
			.contains("options[0].people.vehicles[0].priceRanges[0].oldPrice: old price must be higher");
		// bySeat was removed.
		assertThat(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","seatRanges":[{"from":1,"to":4,"price":15}]}]""".formatted(this.van))
			.replace("\"mode\":\"byVehicle\"", "\"mode\":\"bySeat\""), "[]")).body())
			.contains("options[0].people.mode: bySeat was removed (byVehicle with people ranges)");
		// An older page that sends only a price: one range 1..capacity.
		JsonNode old = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":90}]""".formatted(this.van)), "[]").replace("Agafay", "Old page")));
		assertThat(ranges(old.get("options").get(0).get("people").get("vehicles").get(0))).isEqualTo("1-8:90.00:null");
	}

	@Test
	void theV67MigrationKeepsTheTotals() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode whole = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":100}]""".formatted(this.van)), "[]").replace("Agafay", "Old whole")));
		JsonNode seat = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":15}]""".formatted(this.van)), "[]").replace("Agafay", "Old seat")));
		// The shapes before batch 18: byVehicle with only a price; bySeat with seat ranges (1-4 at 15, 5-8 at 12, was 14).
		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(options, '{0,people,vehicles}',
				  jsonb_build_array((options #> '{0,people,vehicles,0}') - 'priceRanges')) WHERE id = ?::uuid""",
				whole.get("id").asString());
		this.jdbc.update("""
				UPDATE products SET options = jsonb_set(options, '{0,people}', jsonb_build_object('mode', 'bySeat',
				  'seatRule', 'ALL_SEATS', 'types', '[]'::jsonb, 'vehicles', jsonb_build_array(jsonb_build_object(
				  'vehicleClassId', ?, 'maxPeople', 8, 'price', 12,
				  'seatRanges', '[{"from":1,"to":4,"price":15,"oldPrice":null},{"from":5,"to":8,"price":12,"oldPrice":14}]'::jsonb))))
				WHERE id = ?::uuid""", this.van, seat.get("id").asString());
		String sql = new org.springframework.core.io.ClassPathResource("db/migration/V67__vehicle_people_ranges.sql")
			.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
		this.jdbc.execute(sql);

		JsonNode wholePeople = ok(owner.get("/api/products/" + whole.get("id").asString())).get("options").get(0)
			.get("people");
		assertThat(ranges(wholePeople.get("vehicles").get(0))).isEqualTo("1-8:100.00:null");
		JsonNode seatOption = ok(owner.get("/api/products/" + seat.get("id").asString())).get("options").get(0);
		assertThat(seatOption.get("people").get("mode").asString()).isEqualTo("byVehicle");
		assertThat(seatOption.get("people").has("seatRule")).isFalse();
		JsonNode vehicle = seatOption.get("people").get("vehicles").get(0);
		assertThat(vehicle.has("seatRanges")).isFalse();
		// Owner: one range per vehicle, 1..last seat at today's full-vehicle total (8 x 12 = 96, old 8 x 14 = 112).
		assertThat(ranges(vehicle)).isEqualTo("1-8:96.00:112.00");
		assertThat(vehicle.get("price").decimalValue()).isEqualByComparingTo("96");
		assertThat(seatOption.get("prices").get(0).get("price").decimalValue()).isEqualByComparingTo("96");
		// Any group up to 8: the whole vehicle at 96.
		assertThat(ok(owner.post("/api/bookings/quote", manual(seat.get("id").asString(),
				seatOption.get("id").asString(), "09:00", 6, ""))).get("price").get("total").decimalValue())
			.isEqualByComparingTo("96");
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
		vehicle.get("priceRanges").forEach((r) -> parts.add(r.get("from").asInt() + "-" + r.get("to").asInt() + ":"
				+ r.get("price").decimalValue().setScale(2) + ":"
				+ (r.get("oldPrice").isNull() ? "null" : r.get("oldPrice").decimalValue().setScale(2))));
		return String.join(" ", parts);
	}

	@Test
	void aVehicleUnderItsMinPassengersIsNotOffered() throws Exception {
		// Owner, 2026-12-31: the minibus holds 14 and needs 8 at least; the van (no minimum) holds 8.
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> over = owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"capacity\":14,\"minCapacity\":15}");
		assertThat(over.statusCode()).isEqualTo(400);
		assertThat(over.body()).contains("minCapacity: 1 to the max passengers (14)");
		JsonNode set = ok(owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"capacity\":14,\"minCapacity\":8}"));
		assertThat(set.get("minCapacity").asInt()).isEqualTo(8);
		// Left out = unchanged (an old hub tab); the max can't go under the minimum.
		assertThat(ok(owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"capacity\":14}")).get("minCapacity").asInt()).isEqualTo(8);
		assertThat(owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"capacity\":7}").body())
			.contains("capacity: not under the min passengers (8)");
		// Null clears it; min = max is fine.
		assertThat(ok(owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"minCapacity\":null}")).get("minCapacity").isNull()).isTrue();
		assertThat(ok(owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"minCapacity\":14}")).get("minCapacity").asInt()).isEqualTo(14);
		ok(owner.put("/api/config/vehicle-classes/" + this.minibus,
				"{\"name\":\"Test B6 minibus\",\"minCapacity\":8}"));
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE target_id = ? AND new_value::text LIKE '%\"minCapacity\": 8%'",
				Integer.class, this.minibus)).isPositive();

		JsonNode product = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":150},{"vehicleClassId":"%s","price":100}]"""
			.formatted(this.minibus, this.van)), "[]")));
		String id = product.get("id").asString();
		String optionId = product.get("options").get(0).get("id").asString();
		// The hub's product and the form show the minimum (read live from the class); none = left out / null.
		JsonNode rows = ok(owner.get("/api/products/" + id)).get("options").get(0).get("people").get("vehicles");
		assertThat(rows.get(0).get("minCapacity").asInt()).isEqualTo(8);
		assertThat(rows.get(1).has("minCapacity")).isFalse();
		JsonNode vehicles = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + id)).get("product")
			.get("options").get(0).get("people").get("vehicles");
		assertThat(vehicles.get(0).get("name").asString()).isEqualTo("Test B6 van");
		assertThat(vehicles.get(0).get("minCapacity").isNull()).isTrue();
		assertThat(vehicles.get(1).get("minCapacity").asInt()).isEqualTo(8);

		// The public form: 7 people can't take the minibus; 8 can; left out = the cheapest that fits (minimum included).
		Client visitor = client();
		assertThat(visitor.post("/api/public/requests", request(id, optionId, "09:00", 7, this.minibus)).body())
			.contains("\"vehicle\":\"too_few_people\"");
		HttpResponse<String> eight = visitor.post("/api/public/requests", request(id, optionId, "09:00", 8,
				this.minibus));
		assertThat(eight.statusCode()).as(eight.body()).isEqualTo(201);
		// 9 people: the van is too small, the minibus fits; 15: none (too many: no_vehicle_fits).
		assertThat(visitor.post("/api/public/requests", request(id, optionId, "09:00", 15, null)).body())
			.contains("\"tickets\":\"no_vehicle_fits\"");
		// A product with ONLY the minibus: 3 people = every vehicle under its minimum.
		JsonNode only = created(owner.post("/api/products", product(vehicleOption("""
				[{"vehicleClassId":"%s","price":150}]""".formatted(this.minibus)), "[]").replace("Agafay", "Group only")));
		HttpResponse<String> few = client().post("/api/public/requests", request(only.get("id").asString(),
				only.get("options").get(0).get("id").asString(), "09:00", 3, null));
		assertThat(few.statusCode()).isEqualTo(400);
		assertThat(few.body()).contains("\"tickets\":\"too_few_people\"");

		// Staff: the cheapest that fits leaves the minibus out for 5; a NEW choice under the minimum is refused.
		JsonNode five = ok(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 5, "")));
		assertThat(five.get("price").get("total").decimalValue()).isEqualByComparingTo("100");
		assertThat(owner.post("/api/bookings/quote", manual(id, optionId, "09:00", 5,
				",\"vehicleClassId\":\"" + this.minibus + "\"")).body())
			.contains("vehicleClassId: this vehicle needs at least 8 people");
		// A booking that KEEPS its minibus while the people go under the minimum: allowed, with a warning.
		JsonNode booked = created(owner.post("/api/bookings", manual(id, optionId, "09:00", 9, "")));
		assertThat(booked.get("vehicleClass").get("id").asString()).isEqualTo(this.minibus);
		String bookingId = booked.get("id").asString();
		JsonNode lowered = ok(owner.post("/api/bookings/quote?bookingId=" + bookingId,
				manual(id, optionId, "09:00", 5, "")));
		assertThat(lowered.get("ok").asBoolean()).as(lowered.toString()).isTrue();
		assertThat(lowered.get("warnings").toString()).contains("vehicle_under_minimum");
		ok(owner.put("/api/bookings/" + bookingId, manual(id, optionId, "09:00", 5, "")));
		assertThat(this.jdbc.queryForObject("SELECT vehicle_class_id::text FROM bookings WHERE id = ?::uuid",
				String.class, bookingId)).isEqualTo(this.minibus);
	}

	private String vehicleOption(String rows) {
		return """
				[{"name":"Transfer","tier":"CLASSIC","privacy":"private","startTimes":["09:00"],
				  "people":{"mode":"byVehicle","vehicles":%s},"capacity":{"minPeople":1,"maxPeople":20}}]""".formatted(rows);
	}

	private String openOption(String windows) {
		return """
				[{"name":"Garden","tier":"CLASSIC","privacy":"shared","people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":15}],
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
