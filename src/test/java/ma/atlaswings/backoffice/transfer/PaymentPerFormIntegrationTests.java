package ma.atlaswings.backoffice.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * Online payment per form (owner, 2026-12-31, design/today-2026-12-31/payment-per-form/API.md): the booking form keeps
 * Form settings' switch and rule, the transfer form has its own; the hold and the time to pay stay shared; V84 copies
 * today's values so nothing changes on the day.
 */
class PaymentPerFormIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testpayfrm";

	private static final String AIRPORT = "5d000000-0000-4000-8000-0000000000a7";

	@Autowired
	private TransferPublicController transferForm;

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController bookingForm;

	private String original;

	private String formSettings;

	private String sedan;

	private String productId;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1", String.class);
		this.formSettings = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1", String.class);
		matchTransferSwitch();
		clean();
		this.transferForm.clearLimits();
		this.bookingForm.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Pay Per Form', 'https://pay-per-form.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		this.sedan = UUID.randomUUID().toString();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, display_order, active, capacity, max_bags, created_at, updated_at)
				VALUES (?::uuid, 'Test P sedan', 50, true, 3, 3, now(), now())""", this.sedan);
		user("owner@example.com", Role.OWNER);
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Pay tours', 1, true, NULL, now(), now())""", category);
		this.productId = JSON.readTree(loggedIn("owner@example.com").post("/api/products", """
				{"name":"Pay tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Day","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				   "prices":[{"peopleType":"adult","price":100}],"capacity":{"minPeople":1,"maxPeople":6,"seatsPerDay":20}}],
				 "faqs":[]}""".formatted(category)).body()).get("id").asString();
		transferSettings("");
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Pay tours'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test P %'");
		if (this.original != null) {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", this.original);
			matchTransferSwitch();
		}
		if (this.formSettings != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.formSettings);
		}
	}

	@Test
	void eachFormHasItsOwnSwitchAndRule() throws Exception {
		// The booking form ON at 30 %, the transfer form OFF.
		bookingPayment(true, "{\"depositType\":\"percent\",\"depositValue\":30,\"allowFullPayment\":true}");
		transferRules(false, "{\"depositType\":\"fixed\",\"depositValue\":20,\"allowFullPayment\":false}");
		JsonNode booking = bookingForm();
		assertThat(booking.get("formSettings").get("payment").get("available").asBoolean()).isTrue();
		// A product on "Use the default" takes the BOOKING rule.
		assertThat(booking.get("product").get("payment").get("depositType").asString()).isEqualTo("percent");
		assertThat(booking.get("product").get("payment").get("depositValue").decimalValue()).isEqualByComparingTo("30");
		JsonNode transfer = transferPayment();
		assertThat(transfer.get("available").asBoolean()).isFalse();
		// Its own rule even while off (no "default" any more).
		assertThat(transfer.get("depositType").asString()).isEqualTo("fixed");
		assertThat(transfer.get("depositValue").decimalValue()).isEqualByComparingTo("20");
		assertThat(transfer.get("allowFullPayment").asBoolean()).isFalse();
		// A transfer request asking to pay: refused (its switch is off), whatever the booking form says.
		HttpResponse<String> asks = client().post("/api/public/transfer/requests?brand=" + BRAND, request("deposit"));
		assertThat(asks.statusCode()).as(asks.body()).isEqualTo(400);
		assertThat(JSON.readTree(asks.body()).get("reasons").get("payment").asString()).isEqualTo("not_available");

		// The other way round: booking OFF, transfer ON.
		bookingPayment(false, "{\"depositType\":\"percent\",\"depositValue\":30,\"allowFullPayment\":true}");
		transferRules(true, "{\"depositType\":\"fixed\",\"depositValue\":20,\"allowFullPayment\":false}");
		assertThat(bookingForm().get("formSettings").get("payment").get("available").asBoolean()).isFalse();
		JsonNode on = transferPayment();
		assertThat(on.get("available").asBoolean()).isTrue();
		// The quote's "pay now" follows the transfer rule: a 20 deposit.
		JsonNode quote = JSON.readTree(client().post("/api/public/transfer/quote?brand=" + BRAND, trip()).body());
		assertThat(quote.get("vehicles").get(0).get("price").get("payNow").get("deposit").decimalValue())
			.isEqualByComparingTo("20");
		// A booking request asking to pay: refused (the booking switch is off).
		HttpResponse<String> booked = client().post("/api/public/requests", bookingRequest("deposit"));
		assertThat(booked.statusCode()).as(booked.body()).isEqualTo(400);
		assertThat(JSON.readTree(booked.body()).get("reasons").get("payment").asString()).isEqualTo("not_available");
		// The hold time stays shared.
		assertThat(on.get("holdMinutes").asInt())
			.isEqualTo(bookingForm().get("formSettings").get("payment").get("holdMinutes").asInt());
	}

	@Test
	void theTransferSettingsSaveItsOwnValuesAndKeepThemWhenLeftOut() throws Exception {
		Client owner = loggedIn("owner@example.com");
		transferRules(true, "{\"depositType\":\"percent\",\"depositValue\":25,\"allowFullPayment\":true}");
		// An old hub tab (no onlineEnabled, no payment in rules): both kept.
		transferSettings("");
		JsonNode rules = JSON.readTree(owner.get("/api/config/transfer-settings").body()).get("rules");
		assertThat(rules.get("onlineEnabled").asBoolean()).isTrue();
		assertThat(rules.get("payment").get("depositValue").decimalValue()).isEqualByComparingTo("25");
		// Saved off with a fixed rule.
		transferSettings(",\"onlineEnabled\":false,\"payment\":{\"depositType\":\"fixed\",\"depositValue\":15,"
				+ "\"allowFullPayment\":true}");
		rules = JSON.readTree(owner.get("/api/config/transfer-settings").body()).get("rules");
		assertThat(rules.get("onlineEnabled").asBoolean()).isFalse();
		assertThat(rules.get("payment").get("depositType").asString()).isEqualTo("fixed");
		// "default" is gone; a non-boolean switch is refused.
		HttpResponse<String> def = owner.put("/api/config/transfer-settings",
				settingsBody(",\"payment\":{\"depositType\":\"default\"}"));
		assertThat(def.statusCode()).isEqualTo(400);
		assertThat(def.body()).contains("rules.payment.depositType: one of none, fixed, percent");
		HttpResponse<String> yes = owner.put("/api/config/transfer-settings", settingsBody(",\"onlineEnabled\":\"yes\""));
		assertThat(yes.statusCode()).isEqualTo(400);
		assertThat(yes.body()).contains("rules.onlineEnabled: true or false");
		// The booking form's settings keep their shape and mean the booking form only.
		JsonNode fs = JSON.readTree(owner.get("/api/config/form-settings").body()).get("payment");
		assertThat(fs.has("onlineEnabled")).isTrue();
		assertThat(fs.has("defaultRule")).isTrue();
	}

	@Test
	void theMigrationCopiesTodaysValuesSoNothingChanges() throws Exception {
		String v84 = Files.readString(Path.of("src/main/resources/db/migration/V84__transfer_own_online_payment.sql"));
		// Case 1: the transfer rule is "default" and has no switch: today's shared switch (on) and rule (40 %).
		bookingPayment(true, "{\"depositType\":\"percent\",\"depositValue\":40,\"allowFullPayment\":false}");
		this.jdbc.update("""
				UPDATE transfer_settings SET settings = jsonb_set(settings, '{rules}', (settings -> 'rules') - 'onlineEnabled'
				  || '{"payment": {"depositType": "default", "depositValue": null, "allowFullPayment": true}}') WHERE id = 1""");
		this.jdbc.execute(v84);
		JsonNode rules = rules();
		assertThat(rules.get("onlineEnabled").asBoolean()).isTrue();
		assertThat(rules.get("payment").get("depositType").asString()).isEqualTo("percent");
		assertThat(rules.get("payment").get("depositValue").decimalValue()).isEqualByComparingTo("40");
		assertThat(rules.get("payment").get("allowFullPayment").asBoolean()).isFalse();
		// Case 2: the transfer had its own rule (fixed 10): kept; the switch (off today) is copied.
		bookingPayment(false, "{\"depositType\":\"percent\",\"depositValue\":40,\"allowFullPayment\":true}");
		this.jdbc.update("""
				UPDATE transfer_settings SET settings = jsonb_set(settings, '{rules}', (settings -> 'rules') - 'onlineEnabled'
				  || '{"payment": {"depositType": "fixed", "depositValue": 10, "allowFullPayment": true}}') WHERE id = 1""");
		this.jdbc.execute(v84);
		rules = rules();
		assertThat(rules.get("onlineEnabled").asBoolean()).isFalse();
		assertThat(rules.get("payment").get("depositType").asString()).isEqualTo("fixed");
		assertThat(rules.get("payment").get("depositValue").decimalValue()).isEqualByComparingTo("10");
		// Case 3: no rule at all and no payment part in the form settings: off, none.
		this.jdbc.update("UPDATE form_settings SET settings = settings - 'payment' WHERE id = 1");
		this.jdbc.update("""
				UPDATE transfer_settings SET settings = jsonb_set(settings, '{rules}',
				  (settings -> 'rules') - 'onlineEnabled' - 'payment') WHERE id = 1""");
		this.jdbc.execute(v84);
		rules = rules();
		assertThat(rules.get("onlineEnabled").asBoolean()).isFalse();
		assertThat(rules.get("payment").get("depositType").asString()).isEqualTo("none");
	}

	@Test
	void theHoldTimeIsTheOnlyTimeToPay() throws Exception {
		// Owner, 2026-12-31: "Time to pay" left the hub; the public objects keep timeToPayMinutes = the hold time.
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings || '{"version": 3}', '{payment}',
				  '{"onlineEnabled": true, "defaultRule": {"depositType": "percent", "depositValue": 30,
				    "allowFullPayment": true}, "timeToPayMinutes": 120, "holdMinutes": 20}') WHERE id = 1""");
		transferRules(true, "{\"depositType\":\"percent\",\"depositValue\":30,\"allowFullPayment\":true}");
		assertThat(bookingForm().get("formSettings").get("payment").get("timeToPayMinutes").asInt()).isEqualTo(20);
		assertThat(transferPayment().get("timeToPayMinutes").asInt()).isEqualTo(20);
		// A save without timeToPayMinutes works and keeps the stored value; an old tab that still sends it works.
		Client owner = loggedIn("owner@example.com");
		JsonNode fs = JSON.readTree(owner.get("/api/config/form-settings").body());
		tools.jackson.databind.node.ObjectNode body = JSON.createObjectNode();
		body.put("version", 3);
		body.set("dates", fs.get("dates"));
		body.set("tickets", fs.get("tickets"));
		body.set("contact", fs.get("contact"));
		body.set("help", fs.get("help"));
		tools.jackson.databind.node.ObjectNode payment = ((tools.jackson.databind.node.ObjectNode) fs.get("payment")
			.deepCopy());
		payment.remove("timeToPayMinutes");
		body.set("payment", payment);
		HttpResponse<String> without = owner.put("/api/config/form-settings", JSON.writeValueAsString(body));
		assertThat(without.statusCode()).as(without.body()).isEqualTo(200);
		assertThat(JSON.readTree(without.body()).get("payment").get("timeToPayMinutes").asInt()).isEqualTo(120);
		payment.put("timeToPayMinutes", 45);
		assertThat(owner.put("/api/config/form-settings", JSON.writeValueAsString(body)).statusCode()).isEqualTo(200);
	}

	// ---------------------------------------------------------------- helpers

	private JsonNode rules() {
		return JSON.readTree(this.jdbc.queryForObject("SELECT settings -> 'rules' FROM transfer_settings WHERE id = 1",
				String.class));
	}

	private void bookingPayment(boolean on, String rule) {
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings || '{"version": 3}', '{payment}',
				  jsonb_build_object('onlineEnabled', ?::boolean, 'defaultRule', ?::jsonb, 'timeToPayMinutes', 30,
				  'holdMinutes', 15)) WHERE id = 1""", on, rule);
	}

	private void transferRules(boolean on, String rule) {
		this.jdbc.update("""
				UPDATE transfer_settings SET settings = jsonb_set(settings, '{rules}', settings -> 'rules'
				  || jsonb_build_object('onlineEnabled', ?::boolean, 'payment', ?::jsonb)) WHERE id = 1""", on, rule);
	}

	private JsonNode bookingForm() throws Exception {
		return JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId).body());
	}

	private JsonNode transferPayment() throws Exception {
		return JSON.readTree(client().get("/api/public/transfer/settings?brand=" + BRAND).body()).get("payment");
	}

	private void transferSettings(String moreRules) throws Exception {
		HttpResponse<String> saved = loggedIn("owner@example.com").put("/api/config/transfer-settings",
				settingsBody(moreRules));
		assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
	}

	private String settingsBody(String moreRules) {
		return """
				{"version":1,
				 "general":{"active":true,"offMessage":"Paused","types":{"airport":true,"cityToCity":true,"inCity":true,
				   "golf":true},"roundTrip":true,"roundTripDiscountPercent":0,"roundingStep":1},
				 "window":{"minNoticeHours":6,"maxMonthsAhead":12,"serviceHours":{"from":"00:00","to":"23:59"}},
				 "places":{"airports":[{"id":"%s","code":"TST","name":"Test airport","lat":31.6,"lng":-8.0,"fee":0}],
				   "golfCourses":[],"serviceArea":[{"name":"Marrakech","lat":31.65,"lng":-8.0,"radiusKm":40}],"inCityMaxKm":10},
				 "prices":[{"vehicleClassId":"%s","baseFare":40,"perKm":1,"minimumFare":60,"active":true}],
				 "night":{"enabled":false,"from":"22:00","to":"06:00","type":"percent","value":20},
				 "extras":[],
				 "rules":{"flightRequiredForAirportPickup":true,"freeCancellationHours":24%s},
				 "texts":{"trustLine":"","intro":"","infoBox":"","thankYou":"Thanks","termsLegalPageId":null}}"""
			.formatted(AIRPORT, this.sedan, moreRules);
	}

	private String trip() {
		return """
				{"type":"airport","tripType":"oneWay","from":{"kind":"airport","airportId":"%s"},
				 "to":{"kind":"address","label":"Riad Yasmine, Medina","lat":31.7,"lng":-8.0},
				 "pickup":{"date":"%s","time":"10:00"},"adults":2,"children":0}""".formatted(AIRPORT, this.day);
	}

	private String request(String payment) {
		String t = trip();
		return t.substring(0, t.lastIndexOf('}')) + """
				,"vehicleClassId":"%s","payment":"%s","fullName":"Emma Laurent",
				 "phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com","language":"en","website":"",
				 "startedAt":"%s"}""".formatted(this.sedan, payment, java.time.Instant.now().minusSeconds(60));
	}

	private String bookingRequest(String payment) throws Exception {
		String optionId = JSON.readTree(loggedIn("owner@example.com").get("/api/products/" + this.productId).body())
			.get("options").get(0).get("id").asString();
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":2},
				 "payment":"%s","fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},
				 "email":"emma@example.com","language":"en","website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, optionId, this.day, payment, java.time.Instant.now().minusSeconds(60));
	}

}
