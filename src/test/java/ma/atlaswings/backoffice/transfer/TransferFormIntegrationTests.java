package ma.atlaswings.backoffice.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The transfer form (design/transfer-form/api-contract.md): the owner's settings, the public settings, the quote
 * (straight-line km x 1.3 here: no Google key in tests) and the request (NEW bookings, one per leg).
 */
class TransferFormIntegrationTests extends IntegrationTestBase {

	private static final String CORNERS = ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings.Appearance.DEFAULT_CORNERS;



	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testtrf01";

	private static final String AIRPORT = "5b000000-0000-4000-8000-0000000000a1";

	private static final String CHILD_SEAT = "5f000000-0000-4000-8000-0000000000e1";

	@Autowired
	private TransferPublicController form;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	@Autowired
	private TransferRouter router;

	@Autowired
	private ma.atlaswings.backoffice.FakeRouteClient roads;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingService bookingService;

	private String sedan;

	private String van;

	private String original;

	private LocalDate day;

	@BeforeEach
	void setUp() {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
		matchTransferSwitch();
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Atlas Transfers', 'https://transfer.atlaswings.ma', true, now(), now())""",
				UUID.randomUUID(), BRAND);
		this.sedan = UUID.randomUUID().toString();
		this.van = UUID.randomUUID().toString();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, display_order, active, capacity, max_bags, created_at, updated_at)
				VALUES (?::uuid, 'Test T sedan', 50, true, 3, 3, now(), now()),
				       (?::uuid, 'Test T van', 51, true, 7, 6, now(), now())""", this.sedan, this.van);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM promo_codes");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test T %'");
		if (this.original != null) {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", this.original);
			matchTransferSwitch();
		}
	}

	@Test
	void theOwnerReadsAndSavesTheSettings() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		JsonNode defaults = ok(owner.get("/api/config/transfer-settings"));
		assertThat(defaults.get("general").get("active").asBoolean()).isFalse();
		assertThat(defaults.get("places").get("airports").get(0).get("code").asString()).isEqualTo("RAK");
		assertThat(defaults.get("places").get("airports").get(1).get("code").asString()).isEqualTo("CMN");
		assertThat(defaults.get("places").get("serviceArea").get(0).get("radiusKm").asInt()).isEqualTo(40);
		assertThat(defaults.get("texts").get("trustLine").asString()).contains("Fixed price");

		// Turning it on needs a price row.
		HttpResponse<String> empty = owner.put("/api/config/transfer-settings",
				settings(true, "[]", false, 0, "[]"));
		assertError(empty, 400, "invalid_transfer_settings");
		assertThat(empty.body()).contains("general.active: give at least one vehicle class a price first");
		HttpResponse<String> bad = owner.put("/api/config/transfer-settings", settings(false, """
				[{"vehicleClassId":"%s","baseFare":-1,"perKm":1,"minimumFare":25,"active":true}]""".formatted(this.sedan),
				false, 70, "[]").replace("\"code\":\"TST\"", "\"code\":\"T1\"").replace("\"roundingStep\":1",
						"\"roundingStep\":3"));
		assertError(bad, 400, "invalid_transfer_settings");
		// Owner, 2026-12-31: the global round-trip discount is gone (a sent value is accepted and ignored).
		assertThat(bad.body()).contains("prices[0].baseFare: 0 to 10000",
				"general.roundingStep: 0.01, 0.5, 1, 5 or 10", "places.airports[0].code: 3 letters")
			.doesNotContain("roundTripDiscountPercent");

		JsonNode saved = ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		assertThat(saved.get("general").get("active").asBoolean()).isTrue();
		assertThat(saved.get("texts").get("trustLine").asString()).isEqualTo("Fixed price · Meet & greet");
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'TRANSFER_SETTINGS_CHANGED'", Integer.class))
			.isGreaterThanOrEqualTo(1);

		// Managers need the form-settings keys.
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("manager@example.com");
		assertError(client.get("/api/config/transfer-settings"), 403, "missing_permission");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"form-settings.view\"]}"));
		assertThat(client.get("/api/config/transfer-settings").statusCode()).isEqualTo(200);
		assertError(client.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())), 403,
				"missing_permission");

		// Vehicle classes get max bags.
		JsonNode bus = created(owner.post("/api/config/vehicle-classes",
				"{\"name\":\"Test T bus\",\"capacity\":20,\"maxBags\":15}"));
		assertThat(bus.get("maxBags").asInt()).isEqualTo(15);
		assertThat(owner.post("/api/config/vehicle-classes", "{\"name\":\"Test T bad\",\"capacity\":2,\"maxBags\":61}")
			.body()).contains("maxBags: 0 to 60");
	}

	@Test
	void theFormReadsItsSettingsAndPricesEveryCar() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		Client visitor = client();
		assertError(visitor.get("/api/public/transfer/settings?brand=" + BRAND), 410, "transfer_form_off");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));

		JsonNode publicSettings = ok(visitor.get("/api/public/transfer/settings?brand=" + BRAND));
		assertThat(publicSettings.get("currency").asString()).isEqualTo("EUR");
		// The Help button: the Form settings help number, as the booking form gets it (null hides it).
		JsonNode help = ok(owner.get("/api/config/form-settings")).get("help").get("whatsappNumber");
		assertThat(publicSettings.has("helpWhatsapp")).isTrue();
		assertThat(publicSettings.get("helpWhatsapp").toString()).isEqualTo(help.toString());
		// The forms' header: the Form settings languages, as the booking form gets them.
		assertThat(publicSettings.get("languages").isArray()).isTrue();
		assertThat(publicSettings.get("languages").toString())
			.isEqualTo(ok(owner.get("/api/config/form-settings")).get("contact").get("languages").toString());
		// Batch 16c: the forms' look (defaults = today's teal, 90 %, Plus Jakarta Sans).
		assertThat(publicSettings.get("appearance").toString())
			.isEqualTo("{\"accent\":\"#008768\",\"size\":90,\"font\":\"jakarta\",\"header\":\"logo_name\",\"corners\":\"" + CORNERS + "\",\"background\":null,\"carPanel\":null,\"accentText\":\"white\"}");
		assertThat(publicSettings.get("types").toString()).isEqualTo("[\"airport\",\"cityToCity\",\"inCity\",\"golf\"]");
		assertThat(publicSettings.get("vehicleClasses")).hasSize(2);
		assertThat(publicSettings.get("vehicleClasses").get(0).get("name").asString()).isEqualTo("Test T sedan");
		assertThat(publicSettings.get("airports").get(0).has("fee")).isFalse();
		assertThat(publicSettings.get("texts").get("trustLine").asString()).isEqualTo("Fixed price · Meet & greet");

		// One way, airport -> address 0.1 degree north: 11.12 km x 1.3 = 14.5 km (the OSRM fake: no Google key in
		// tests, so OpenStreetMap roads; owner, 2026-12-30).
		this.router.forget();
		JsonNode oneWay = ok(visitor.post(quote(), trip("oneWay", 2, 2, "10:00", null, "")));
		assertThat(oneWay.get("route").get("outbound").get("km").asDouble()).isEqualTo(14.5);
		assertThat(oneWay.get("route").get("outbound").get("source").asString()).isEqualTo("osrm");
		JsonNode cheapest = oneWay.get("vehicles").get(0);
		// Sedan: max(25, 5 + 14.5 x 1) = 25, + airport fee 5 = 30. Van: 10 + 14.5 x 2 = 39, + 5 = 44.
		assertThat(cheapest.get("name").asString()).isEqualTo("Test T sedan");
		assertThat(cheapest.get("price").get("total").decimalValue()).isEqualByComparingTo("30");
		assertThat(cheapest.get("price").get("outbound").get("airportFee").decimalValue()).isEqualByComparingTo("5");
		assertThat(cheapest.get("fits").asBoolean()).isTrue();
		assertThat(oneWay.get("vehicles").get(1).get("price").get("total").decimalValue()).isEqualByComparingTo("44");

		// Round trip (owner, 2026-12-31: no global discount any more), a child seat x 2 (5 each, once): sedan 30 + 30 +
		// 10 = 70.
		JsonNode round = ok(visitor.post(quote(), trip("roundTrip", 2, 2, "10:00", "18:00",
				",\"extras\":[{\"id\":\"" + CHILD_SEAT + "\",\"quantity\":2}]")));
		JsonNode sedanRound = round.get("vehicles").get(0);
		assertThat(sedanRound.get("price").get("return").get("total").decimalValue()).isEqualByComparingTo("30");
		assertThat(sedanRound.get("price").get("discount").decimalValue()).isEqualByComparingTo("0");
		assertThat(sedanRound.get("price").get("extras").decimalValue()).isEqualByComparingTo("10");
		assertThat(sedanRound.get("price").get("total").decimalValue()).isEqualByComparingTo("70");
		assertThat(round.get("route").get("return").get("km").asDouble()).isEqualTo(14.5);

		// Too small: people, then bags.
		JsonNode four = ok(visitor.post(quote(), trip("oneWay", 4, 1, "10:00", null, "")));
		assertThat(sedanOf(four).get("fits").asBoolean()).isFalse();
		assertThat(sedanOf(four).get("tooSmall").asString()).isEqualTo("people");
		JsonNode bags = ok(visitor.post(quote(), trip("oneWay", 2, 5, "10:00", null, "")));
		assertThat(sedanOf(bags).get("tooSmall").asString()).isEqualTo("bags");
		// Bags not told (owner, 2026-12-26): optional, and no car is left out for bags.
		JsonNode untold = ok(visitor.post(quote(), trip("oneWay", 2, 5, "10:00", null, "")
			.replace(",\"bags\":5,\"golfBags\":0", "")));
		assertThat(sedanOf(untold).get("fits").asBoolean()).isTrue();
		assertThat(sedanOf(untold).get("tooSmall").isNull()).isTrue();

		// Night extra (22:00-06:00, 20 % of the base): 25 + 5 + 5 = 35.
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), true, 10, extras())));
		JsonNode night = ok(visitor.post(quote(), trip("oneWay", 2, 2, "23:00", null, "")));
		assertThat(sedanOf(night).get("price").get("outbound").get("night").decimalValue()).isEqualByComparingTo("5");
		assertThat(sedanOf(night).get("price").get("total").decimalValue()).isEqualByComparingTo("35");
	}

	@Test
	void theQuoteChecksTheTrip() throws Exception {
		user("owner@example.com", Role.OWNER);
		ok(loggedIn("owner@example.com").put("/api/config/transfer-settings",
				settings(true, prices(), false, 10, extras())));
		Client visitor = client();
		// Outside the service area.
		HttpResponse<String> far = visitor.post(quote(),
				trip("oneWay", 2, 2, "10:00", null, "").replace("\"lat\":31.7", "\"lat\":35.7"));
		assertError(far, 400, "invalid_request");
		assertThat(far.body()).contains("\"to\":\"outside_area\"");
		// The airport type needs an airport.
		assertThat(visitor.post(quote(), trip("oneWay", 2, 2, "10:00", null, "").replace("\"type\":\"airport\"",
				"\"type\":\"golf\"")).body()).contains("golf_required");
		// In the city: at most 10 km here.
		String inCity = """
				{"type":"inCity","tripType":"oneWay",
				 "from":{"kind":"address","label":"Jemaa el-Fna","lat":31.6,"lng":-8.0},
				 "to":{"kind":"address","label":"Palmeraie","lat":31.7,"lng":-8.0},
				 "pickup":{"date":"%s","time":"10:00"},"adults":2}""".formatted(this.day);
		assertThat(visitor.post(quote(), inCity).body()).contains("\"to\":\"too_far_for_in_city\"");
		// Too soon, outside the hours, the return before the arrival.
		// One hour from now (business time zone), under the 6 hours' notice whatever the time of day.
		java.time.LocalDateTime soon = java.time.LocalDateTime.now(ZoneId.of("Africa/Casablanca"))
			.plusHours(1)
			.truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
		soon = soon.withMinute(soon.getMinute() - soon.getMinute() % 5);
		assertThat(visitor.post(quote(), trip("oneWay", 2, 2, soon.toLocalTime().toString(), null, "")
			.replace(this.day.toString(), soon.toLocalDate().toString())).body()).contains("\"pickup\":\"too_soon\"");
		assertThat(visitor.post(quote(), trip("roundTrip", 2, 2, "10:00", "10:05", "")).body())
			.contains("\"return\":\"before_arrival\"");
		assertThat(visitor.post(quote(), trip("oneWay", 0, 0, "10:00", null, "")).body())
			.contains("\"tickets\":\"invalid\"");

		// A place turned off (nothing is deleted): saved with active false, hidden from the form, refused in quotes.
		Client owner = loggedIn("owner@example.com");
		JsonNode saved = ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())
			.replace("\"fee\":5}", "\"fee\":5,\"active\":false}")
			.replace("\"lng\":-8.01}", "\"lng\":-8.01,\"active\":false}")));
		assertThat(saved.get("places").get("airports").get(0).get("active").asBoolean()).isFalse();
		assertThat(saved.get("places").get("golfCourses").get(0).get("active").asBoolean()).isFalse();
		assertThat(saved.get("places").get("serviceArea").get(0).get("active").asBoolean()).isTrue();
		JsonNode form = ok(visitor.get("/api/public/transfer/settings?brand=" + BRAND));
		assertThat(form.toString()).doesNotContain("Test airport", "Test golf");
		assertThat(visitor.post(quote(), trip("oneWay", 2, 2, "10:00", null, "")).body())
			.contains("\"from\":\"unknown_airport\"");
		// The last service area can't be turned off while the form is on.
		HttpResponse<String> noArea = owner.put("/api/config/transfer-settings",
				settings(true, prices(), false, 10, extras()).replace("\"radiusKm\":40}", "\"radiusKm\":40,\"active\":false}"));
		assertThat(noArea.statusCode()).isEqualTo(400);
		assertThat(noArea.body()).contains("general.active: add (or turn on) at least one service area first");
	}

	@Test
	void typesAreAlwaysOnAndRoundTripsHaveNoGlobalSwitchOrDiscount() throws Exception {
		// Owner, 2026-12-31: the 4 types always on, round trips always allowed, no global discount; old keys are
		// accepted and ignored, and the public shape stays the same.
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String old = settings(true, prices(), false, 30, extras())
			.replace("\"roundTrip\":true", "\"roundTrip\":false").replace("\"airport\":true", "\"airport\":false");
		JsonNode saved = ok(owner.put("/api/config/transfer-settings", old));
		assertThat(saved.get("general").get("types").toString())
			.isEqualTo("{\"airport\":true,\"cityToCity\":true,\"inCity\":true,\"golf\":true}");
		assertThat(saved.get("general").get("roundTrip").asBoolean()).isTrue();
		assertThat(saved.get("general").get("roundTripDiscountPercent").asInt()).isZero();
		// Without the old keys: fine too.
		JsonNode body = JSON.readTree(settings(true, prices(), false, 0, extras()));
		tools.jackson.databind.node.ObjectNode general = (tools.jackson.databind.node.ObjectNode) body.get("general");
		general.remove("types");
		general.remove("roundTrip");
		general.remove("roundTripDiscountPercent");
		assertThat(owner.put("/api/config/transfer-settings", JSON.writeValueAsString(body)).statusCode()).isEqualTo(200);
		// Something old stored (a type off, a discount): read as on / 0.
		this.jdbc.update("""
				UPDATE transfer_settings SET settings = jsonb_set(jsonb_set(settings, '{general,types,golf}', 'false'),
				  '{general,roundTripDiscountPercent}', '25') WHERE id = 1""");
		JsonNode pub = ok(client().get("/api/public/transfer/settings?brand=" + BRAND));
		assertThat(pub.get("types").toString()).isEqualTo("[\"airport\",\"cityToCity\",\"inCity\",\"golf\"]");
		assertThat(pub.get("roundTrip").asBoolean()).isTrue();
		assertThat(pub.get("roundTripDiscountPercent").asInt()).isZero();
		// A golf quote works, and a round trip has no discount.
		JsonNode round = ok(client().post(quote(), trip("roundTrip", 2, 2, "10:00", "18:00", "")));
		assertThat(round.get("vehicles").get(0).get("price").get("discount").decimalValue()).isEqualByComparingTo("0");
		// The product editor's defaults say the same.
		JsonNode defaults = ok(owner.get("/api/transfer-products/options")).get("defaults");
		assertThat(defaults.get("roundTrip").asBoolean()).isTrue();
		assertThat(defaults.get("roundTripDiscountPercent").asInt()).isZero();
	}

	@Test
	void theRoadComesWithTheQuoteAndOnItsOwn() throws Exception {
		// Owner, 2026-12-31 (real roads): the road's shape on each leg, the route endpoint before date/time/car, and
		// the booking keeps it. OSRM is the fake (no Google key in tests); OSRM down = the estimate, no shape.
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		this.router.forget();
		JsonNode quote = ok(client().post(quote(), trip("roundTrip", 2, 2, "10:00", "18:00", "")));
		JsonNode out = quote.get("route").get("outbound");
		assertThat(out.get("source").asString()).isEqualTo("osrm");
		assertThat(ma.atlaswings.backoffice.routing.Polyline.decode(out.get("geometry").asString())).hasSize(3);
		assertThat(quote.get("route").get("return").get("geometry").asString()).isNotBlank();
		// The road alone: only type, from and to.
		JsonNode road = ok(client().post("/api/public/transfer/route?brand=" + BRAND, """
				{"type":"airport","from":{"kind":"airport","airportId":"%s"},
				 "to":{"kind":"address","label":"Riad Yasmine, Medina","lat":31.7,"lng":-8.0}}""".formatted(AIRPORT)));
		assertThat(road.get("geometry").asString()).isEqualTo(out.get("geometry").asString());
		assertThat(road.get("km").asDouble()).isEqualTo(out.get("km").asDouble());
		assertThat(road.get("source").asString()).isEqualTo("osrm");
		// The same place rules as the quote.
		HttpResponse<String> bad = client().post("/api/public/transfer/route?brand=" + BRAND, """
				{"type":"airport","from":{"kind":"address","label":"A","lat":31.7,"lng":-8.0},
				 "to":{"kind":"address","label":"B","lat":31.65,"lng":-8.0}}""");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(JSON.readTree(bad.body()).get("reasons").get("from").asString()).isEqualTo("airport_required");
		// The booking keeps the road.
		JsonNode sent = JSON.readTree(client().post(requests(), request(trip("oneWay", 2, 2, "10:00", null, ""),
				this.sedan, "\"flight\":\"AT 800\",")).body());
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				sent.get("reference").asString());
		assertThat(ok(owner.get("/api/bookings/" + id)).get("transfer").get("geometry").asString())
			.isEqualTo(out.get("geometry").asString());
		// No road service: the estimate, and never a fake road.
		this.router.forget();
		this.roads.down = true;
		try {
			JsonNode estimate = ok(client().post(quote(), trip("oneWay", 2, 2, "11:00", null, "")));
			assertThat(estimate.get("route").get("outbound").get("source").asString()).isEqualTo("estimate");
			assertThat(estimate.get("route").get("outbound").get("geometry").isNull()).isTrue();
		}
		finally {
			this.roads.reset();
			this.router.forget();
		}
	}

	@Test
	void eachLegShowsItsOwnFlightInTheEmails() throws Exception {
		// Owner, 2026-12-30: a "Flight" row in the client and staff emails (HTML and text) when the leg has one.
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		JsonNode created = JSON.readTree(client().post(requests(), request(trip("roundTrip", 2, 2, "10:00", "18:00", ""),
				this.sedan, "\"flight\":\"at 805\",\"returnFlight\":\"<b>zz 9</b>\",")).body());
		String outbound = id(created.get("reference").asString());
		String back = id(created.get("returnReference").asString());
		var go = this.bookingEmails.receipt(this.bookingService.forEmail(java.util.UUID.fromString(outbound)), false);
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.text(go)).contains("Flight: AT 805");
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.html(go)).contains("Flight: AT 805");
		// The return leg (one email shows both legs since 2026-12-30): its own flight, escaped in the HTML.
		var ret = this.bookingEmails.receipt(this.bookingService.forEmail(java.util.UUID.fromString(back)), false);
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.text(ret)).contains("Flight: AT 805",
				"Return flight: <B>ZZ 9</B>");
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.html(ret))
			.contains("Return flight: &lt;B&gt;ZZ 9&lt;/B&gt;").doesNotContain("<B>ZZ");
		// The owner's own templates get it as {{booking.flight}}.
		assertThat(this.bookingEmails.templateData(java.util.UUID.fromString(outbound), false).values()
			.get("booking.flight")).isEqualTo("AT 805");
		// The staff email that was sent.
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		assertThat(this.mails.to("owner@example.com").get(0).html()).contains("Flight: AT 805");
		assertThat(this.mails.to("owner@example.com").get(0).text()).contains("Flight: AT 805");
		// No flight (an old booking, or a pickup not at an airport): no row, no empty line.
		JsonNode none = JSON.readTree(client().header("X-Forwarded-For", "10.0.6.2").post(requests(), request(
				trip("oneWay", 2, 2, "11:00", null, ""), this.sedan, "\"flight\":\"AT 801\",")
			.replace("emma@example.com", "paul@example.com"))
			.body());
		this.jdbc.update("UPDATE bookings SET flight = NULL WHERE reference = ?", none.get("reference").asString());
		var plain = this.bookingEmails.receipt(this.bookingService.forEmail(java.util.UUID.fromString(
				id(none.get("reference").asString()))), false);
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.text(plain)).doesNotContain("Flight");
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.html(plain)).doesNotContain("Flight");
		assertThat(this.bookingEmails.templateData(java.util.UUID.fromString(id(none.get("reference").asString())), false)
			.values().get("booking.flight")).isNull();
	}

	private String id(String reference) {
		return this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, reference);
	}

	@Test
	void aRoundTripRequestMakesTwoLinkedNewBookings() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		Client visitor = client();
		String body = request(trip("roundTrip", 2, 2, "10:00", "18:00",
				",\"extras\":[{\"id\":\"" + CHILD_SEAT + "\",\"quantity\":2}]"), this.sedan, "\"flight\":\"at 805\",");
		// Owner, 2026-12-31: a pickup at an airport always needs its flight number (only empty is refused).
		HttpResponse<String> noFlight = visitor.post(requests(), request(trip("oneWay", 4, 2, "10:00", null, ""),
				this.sedan, ""));
		assertThat(noFlight.body()).contains("too_small", "\"flight\":\"required\"");
		assertThat(visitor.post(requests(), request(trip("oneWay", 2, 2, "10:00", null, ""), this.sedan,
				"\"flight\":\"   \",")).body()).contains("\"flight\":\"required\"");
		// A round trip from the airport: the return starts at the riad, so no return flight is asked.
		assertThat(visitor.post(requests(), request(trip("roundTrip", 2, 2, "10:00", "18:00", ""), this.sedan,
				"")).body()).contains("\"flight\":\"required\"").doesNotContain("returnFlight");
		assertThat(visitor.post(requests(), request(trip("oneWay", 4, 2, "10:00", null, ""), this.sedan,
				"\"flight\":\"AT805\",")).body()).contains("\"vehicle\":\"too_small\"");

		HttpResponse<String> sent = visitor.post(requests(), body);
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		JsonNode created = JSON.readTree(sent.body());
		String outbound = created.get("reference").asString();
		String back = created.get("returnReference").asString();
		assertThat(back).isNotEqualTo(outbound);

		JsonNode list = ok(owner.get("/api/bookings?type=transfer&sort=tripDate"));
		assertThat(list.get("items")).hasSize(2);
		// Each row says it is a transfer (owner, 2026-12-31: the details skeleton keeps the map's place).
		assertThat(list.get("items").get(0).get("transfer").asBoolean()).isTrue();
		assertThat(list.get("items").get(1).get("transfer").asBoolean()).isTrue();
		String outboundId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				outbound);
		JsonNode booking = ok(owner.get("/api/bookings/" + outboundId));
		assertThat(booking.get("status").asString()).isEqualTo("NEW");
		assertThat(booking.get("source").asString()).isEqualTo("FORM");
		assertThat(booking.get("product").get("name").asString()).isEqualTo("Transfer");
		assertThat(booking.get("optionName").asString()).isEqualTo("Airport transfer");
		assertThat(booking.get("startTime").asString()).isEqualTo("10:00");
		assertThat(booking.get("flight").asString()).isEqualTo("AT 805");
		assertThat(booking.get("vehicleClass").get("id").asString()).isEqualTo(this.sedan);
		// Outbound: the leg (30) + the extras (10) = 40; return: 30.
		assertThat(booking.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(booking.get("transfer").get("leg").asString()).isEqualTo("outbound");
		assertThat(booking.get("transfer").get("linkedReference").asString()).isEqualTo(back);
		assertThat(booking.get("transfer").get("from").get("code").asString()).isEqualTo("TST");
		assertThat(booking.get("cardText").asString()).contains("Route: Test airport (TST) → Riad Yasmine", "Bags: 2",
				"Return: " + back);
		// Transfers have passengers only (owner, 2026-12-30): no travelers, adults or children in the texts.
		assertThat(booking.get("cardText").asString()).contains("Passengers: 2").doesNotContain("Travelers", "People:");
		assertThat(booking.get("people").toString()).isEqualTo("[{\"code\":\"traveler\",\"label\":\"Passenger\",\"count\":2}]");
		assertThat(booking.get("price").get("people").get(0).get("label").asString()).startsWith("Passengers (");
		assertThat(booking.get("transfer").get("passengers").asInt()).isEqualTo(2);
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		String staffMail = this.mails.to("owner@example.com").get(0).html();
		assertThat(staffMail).contains("2 passengers").doesNotContain("travelers", "Travelers", "adults", "Adults", "children", "Children");
		// An old transfer booking with children ("Travelers", 1 adult + 1 child): the total, as passengers.
		this.jdbc.update("""
				UPDATE bookings SET people = jsonb_set(people, '{0,label}', '"Travelers (Old car)"'),
				  transfer = (transfer - 'passengers') || '{"adults": 1, "children": 1}' WHERE id = ?::uuid""", outboundId);
		JsonNode old = ok(owner.get("/api/bookings/" + outboundId));
		assertThat(old.get("cardText").asString()).contains("Passengers: 2");
		assertThat(old.get("price").get("people").get(0).get("label").asString()).isEqualTo("Passengers (Old car)");
		assertThat(old.get("transfer").get("passengers").asInt()).isEqualTo(2);
		String returnId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				back);
		JsonNode returnLeg = ok(owner.get("/api/bookings/" + returnId));
		assertThat(returnLeg.get("total").decimalValue()).isEqualByComparingTo("30");
		assertThat(returnLeg.get("startTime").asString()).isEqualTo("18:00");
		assertThat(returnLeg.get("pickupAddress").asString()).startsWith("Riad Yasmine");

		// v1: the trip of a transfer can't be edited; the system product is hidden and locked.
		assertError(owner.put("/api/bookings/" + outboundId, "{}"), 409, "transfer_booking_edit");
		String productId = this.jdbc.queryForObject("SELECT id::text FROM products WHERE system_key = 'transfer'",
				String.class);
		JsonNode products = ok(owner.get("/api/products"));
		for (JsonNode row : products.get("items")) {
			assertThat(row.get("id").asString()).isNotEqualTo(productId);
		}
		assertError(owner.post("/api/products/" + productId + "/deactivate", ""), 409, "system_product");
		assertError(owner.delete("/api/products/" + productId), 409, "system_product");
		assertThat(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId).statusCode())
			.isEqualTo(404);

		// The honeypot: a reference that looks real, nothing saved.
		int before = this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class);
		HttpResponse<String> spam = visitor.post(requests(), body.replace("\"website\":\"\"", "\"website\":\"x\""));
		assertThat(spam.statusCode()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isEqualTo(before);
	}

	@Test
	void aPromoCodeIsTakenOffTheWholeTripAndCountsOnce() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		this.jdbc.update("""
				INSERT INTO promo_codes (id, code, type, value, applies_to, transfers, active, created_at, updated_at)
				VALUES (gen_random_uuid(), 'AIRPORT10', 'percent', 10, 'none', true, true, now(), now()),
				       (gen_random_uuid(), 'TOURS10', 'percent', 10, 'all', false, true, now(), now())""");
		// A code for tours only: refused on a transfer.
		HttpResponse<String> notHere = client().post(requests(), request(trip("roundTrip", 2, 2, "10:00", "18:00", ""),
				this.sedan, "\"flight\":\"AT 805\",\"promoCode\":\"TOURS10\","));
		assertThat(notHere.statusCode()).isEqualTo(409);
		assertThat(notHere.body()).contains("promo_invalid", "not_for_this_trip");
		// The round trip (30 + 30 = 60): 10 % = 6, split 3 per leg; one use.
		created(client().post(requests(), request(trip("roundTrip", 2, 2, "10:00", "18:00", ""), this.sedan,
				"\"flight\":\"AT 805\",\"promoCode\":\"airport10\",")));
		assertThat(this.jdbc.queryForList("SELECT total || ' ' || (promo->>'discount') || ' ' || (promo_code_id IS NOT NULL) "
				+ "FROM bookings ORDER BY trip_date, start_time", String.class))
			.containsExactly("27.00 3.00 true", "27.00 3.00 false");
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM bookings b JOIN promo_codes p ON p.id = b.promo_code_id WHERE p.code = 'AIRPORT10'""",
				Integer.class)).isEqualTo(1);
	}

	@Test
	void aRoundTripPaidOnlineConfirmsBothLegs() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		String formSettings = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1",
				String.class);
		try {
			// Online payment on for the transfer form (its own switch and rule since 2026-12-31): 50 %.
			this.jdbc.update("""
					UPDATE form_settings SET settings = jsonb_set(settings || '{"version": 3}', '{payment}', '{"onlineEnabled": false,
					  "defaultRule": {"depositType": "none", "depositValue": null, "allowFullPayment": true},
					  "timeToPayMinutes": 30}') WHERE id = 1""");
			this.jdbc.update("""
					UPDATE transfer_settings SET settings = jsonb_set(settings, '{rules}', settings -> 'rules' || '{"onlineEnabled": true,
					  "payment": {"depositType": "percent", "depositValue": 50, "allowFullPayment": true}}') WHERE id = 1""");
			JsonNode publicSettings = ok(client().get("/api/public/transfer/settings?brand=" + BRAND));
			assertThat(publicSettings.get("payment").get("available").asBoolean()).isTrue();
			assertThat(publicSettings.get("payment").get("depositType").asString()).isEqualTo("percent");
			JsonNode quote = ok(client().post(quote(), trip("roundTrip", 2, 2, "10:00", "18:00", "")));
			assertThat(sedanOf(quote).get("price").get("payNow").get("deposit").decimalValue()).isEqualByComparingTo("30");
			assertThat(sedanOf(quote).get("price").get("payNow").get("full").decimalValue()).isEqualByComparingTo("60");

			JsonNode sent = created(client().post(requests(), request(trip("roundTrip", 2, 2, "10:00", "18:00", ""),
					this.sedan, "\"flight\":\"AT 805\",\"payment\":\"full\",")));
			assertThat(sent.get("payment").get("amount").decimalValue()).isEqualByComparingTo("60");
			assertThat(this.paymentGateway.created).hasSize(1);
			assertThat(this.paymentGateway.created.get(0).successUrl())
				.isEqualTo("https://transfer.atlaswings.ma?paid=" + sent.get("reference").asString());
			assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE status = 'AWAITING_PAYMENT'",
					Integer.class)).isEqualTo(2);
			// Each leg keeps the resolved rule and its part of the deposit (30 of 60 = 15 each).
			assertThat(this.jdbc.queryForList("SELECT payment_rule->>'depositType' || ' ' || total || ' ' || deposit_due "
					+ "FROM bookings ORDER BY trip_date, start_time", String.class))
				.containsExactly("percent 30.00 15.00", "percent 30.00 15.00");

			// Stripe says paid: both legs confirmed and fully paid (30 each).
			assertThat(paidWebhook("evt_trf_1", this.paymentGateway.created.get(0).sessionId(), 6000)).isEqualTo(200);
			assertThat(this.jdbc.queryForList("SELECT status || ' ' || payment_status || ' ' || amount_paid FROM bookings "
					+ "ORDER BY trip_date, start_time", String.class))
				.containsExactly("CONFIRMED FULLY_PAID 30.00", "CONFIRMED FULLY_PAID 30.00");

			// A deposit on a new round trip: each leg gets its own deposit (15), not 30 + 0.
			JsonNode deposit = created(client().post(requests(), request(trip("roundTrip", 2, 2, "10:00", "18:00", ""),
					this.sedan, "\"flight\":\"AT 805\",\"payment\":\"deposit\",")));
			assertThat(deposit.get("payment").get("amount").decimalValue()).isEqualByComparingTo("30");
			assertThat(paidWebhook("evt_trf_2", this.paymentGateway.created.get(1).sessionId(), 3000)).isEqualTo(200);
			assertThat(this.jdbc.queryForList("SELECT status || ' ' || payment_status || ' ' || amount_paid FROM bookings "
					+ "WHERE reference = ? OR transfer->>'linkedBookingId' = (SELECT id::text FROM bookings WHERE reference = ?)",
					String.class, deposit.get("reference").asString(), deposit.get("reference").asString()))
				.containsExactly("CONFIRMED DEPOSIT_PAID 15.00", "CONFIRMED DEPOSIT_PAID 15.00");

			// The transfer's own rule wins over the default: fixed 5 EUR on a one-way trip.
			ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())
				.replace("\"rules\":{", "\"rules\":{\"payment\":{\"depositType\":\"fixed\",\"depositValue\":5},")));
			String oneWay = created(client().post(requests(), request(trip("oneWay", 2, 2, "10:00", null, ""), this.sedan,
					"\"flight\":\"AT 805\","))).get("reference").asString();
			assertThat(this.jdbc.queryForObject("SELECT payment_rule->>'depositType' || ' ' || deposit_due FROM bookings "
					+ "WHERE reference = ?", String.class, oneWay)).isEqualTo("fixed 5.00");
		}
		finally {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", formSettings);
		}
	}

	@Test
	void anyFlightTextIsKeptAsTyped() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/transfer-settings", settings(true, prices(), false, 10, extras())));
		// An odd flight is never refused: trimmed, control characters out, upper case, cut at 20.
		created(client().post(requests(), request(trip("oneWay", 2, 2, "10:00", null, ""), this.sedan,
				"\"flight\":\"  ryanair fr-1234\\t\\u0007 late? \",")));
		created(client().post(requests(), request(trip("oneWay", 2, 2, "11:00", null, ""), this.sedan,
				"\"flight\":\"<b>EasyJet U2 1234 from Paris CDG</b>\",")));
		assertThat(this.jdbc.queryForList("SELECT flight FROM bookings ORDER BY start_time", String.class))
			.containsExactly("RYANAIR FR-1234 LATE", "<B>EASYJET U2 1234 F");
	}

	@Test
	void legDepositsAreSplitLikeTheTotals() {
		var fixed = new ma.atlaswings.backoffice.product.ProductRequest.Payment("fixed", new BigDecimal("5.00"), true);
		var none = ma.atlaswings.backoffice.product.PaymentRules.NONE;
		assertThat(TransferService.legDeposits(fixed, new BigDecimal("25.00"), null)[0]).isEqualByComparingTo("5");
		assertThat(TransferService.legDeposits(fixed, new BigDecimal("30.00"), new BigDecimal("20.00")))
			.containsExactly(new BigDecimal("3.00"), new BigDecimal("2.00"));
		assertThat(TransferService.legDeposits(fixed, new BigDecimal("10.00"), new BigDecimal("20.00")))
			.containsExactly(new BigDecimal("1.67"), new BigDecimal("3.33"));
		assertThat(TransferService.legDeposits(none, new BigDecimal("30.00"), new BigDecimal("20.00")))
			.containsExactly(new BigDecimal("30.00"), new BigDecimal("20.00"));
	}

	/** A signed checkout.session.completed for the fake Stripe; returns the HTTP status. */
	private int paidWebhook(String eventId, String sessionId, long cents) throws Exception {
		String payload = "{\"id\":\"" + eventId + "\",\"object\":\"event\",\"type\":\"checkout.session.completed\","
				+ "\"data\":{\"object\":{\"id\":\"" + sessionId + "\",\"payment_status\":\"paid\",\"amount_total\":"
				+ cents + ",\"payment_intent\":\"pi_" + eventId + "\"}}}";
		long t = Instant.now().getEpochSecond();
		javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
		mac.init(new javax.crypto.spec.SecretKeySpec(
				ma.atlaswings.backoffice.FakePaymentGateway.WEBHOOK_SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8),
				"HmacSHA256"));
		String signature = java.util.HexFormat.of()
			.formatHex(mac.doFinal((t + "." + payload).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		return client().header("Stripe-Signature", "t=" + t + ",v1=" + signature)
			.post("/api/public/payments/stripe/webhook", payload)
			.statusCode();
	}

	// ---------------------------------------------------------------- helpers

	private String prices() {
		return """
				[{"vehicleClassId":"%s","baseFare":5,"perKm":1,"minimumFare":25,"active":true},
				 {"vehicleClassId":"%s","baseFare":10,"perKm":2,"minimumFare":25,"active":true}]"""
			.formatted(this.sedan, this.van);
	}

	private static String extras() {
		return """
				[{"id":"%s","name":"Child seat","price":5,"maxQuantity":3,"active":true}]""".formatted(CHILD_SEAT);
	}

	private static String settings(boolean active, String prices, boolean night, int discount, String extras) {
		return """
				{"version":1,
				 "general":{"active":%s,"offMessage":"Paused","types":{"airport":true,"cityToCity":true,"inCity":true,
				   "golf":true},"roundTrip":true,"roundTripDiscountPercent":%d,"roundingStep":1},
				 "window":{"minNoticeHours":6,"maxMonthsAhead":12,"serviceHours":{"from":"00:00","to":"23:59"}},
				 "places":{"airports":[{"id":"%s","code":"TST","name":"Test airport","lat":31.6,"lng":-8.0,"fee":5}],
				   "golfCourses":[{"name":"Test golf","lat":31.62,"lng":-8.01}],
				   "serviceArea":[{"name":"Marrakech","lat":31.65,"lng":-8.0,"radiusKm":40}],"inCityMaxKm":10},
				 "prices":%s,
				 "night":{"enabled":%s,"from":"22:00","to":"06:00","type":"percent","value":20},
				 "extras":%s,
				 "rules":{"flightRequiredForAirportPickup":true,"freeCancellationHours":24},
				 "texts":{"trustLine":"Fixed price · Meet & greet","intro":"","infoBox":"","thankYou":"Thanks",
				   "termsLegalPageId":null}}""".formatted(active, discount, AIRPORT, prices, night, extras);
	}

	private String trip(String tripType, int adults, int bags, String time, String returnTime, String more) {
		return """
				{"type":"airport","tripType":"%s",
				 "from":{"kind":"airport","airportId":"%s"},
				 "to":{"kind":"address","label":"Riad Yasmine, Medina","lat":31.7,"lng":-8.0,"placeId":"ChIJtest"},
				 "pickup":{"date":"%s","time":"%s"},%s
				 "adults":%d,"children":0,"bags":%d,"golfBags":0%s}"""
			.formatted(tripType, AIRPORT, this.day, time,
					(returnTime != null) ? "\"return\":{\"date\":\"" + this.day + "\",\"time\":\"" + returnTime + "\"},"
							: "",
					adults, bags, more);
	}

	private static String request(String trip, String vehicle, String flight) {
		return trip.substring(0, trip.lastIndexOf('}')) + """
				,"vehicleClassId":"%s",%s
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","note":"Big suitcase","website":"","startedAt":"%s"}"""
			.formatted(vehicle, flight, Instant.now().minusSeconds(60));
	}

	private JsonNode sedanOf(JsonNode quote) {
		for (JsonNode vehicle : quote.get("vehicles")) {
			if (vehicle.get("vehicleClassId").asString().equals(this.sedan)) {
				return vehicle;
			}
		}
		throw new AssertionError("no sedan");
	}

	private static String quote() {
		return "/api/public/transfer/quote?brand=" + BRAND;
	}

	private static String requests() {
		return "/api/public/transfer/requests?brand=" + BRAND;
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
