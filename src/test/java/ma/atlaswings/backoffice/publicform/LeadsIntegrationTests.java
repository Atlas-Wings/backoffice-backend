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

/** Batch 21: unfinished bookings (leads): saved by the form, converted by the request, worked by staff. */
class LeadsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testleads";

	@Autowired
	private PublicFormController form;

	private UUID category;

	private LocalDate day;

	private ma.atlaswings.backoffice.user.User manager;

	private String productId;

	private String optionId;

	@BeforeEach
	void setUp() {
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test leads', 98, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Safe Tours', 'https://safe-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		this.manager = user("manager@example.com", Role.MANAGER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM booking_leads");
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name = 'Lead van'");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test leads'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	private String extraId;

	private UUID vehicleId;

	private void product() throws Exception {
		JsonNode created = created(loggedIn("owner@example.com").post("/api/products", product("null")
			.replace("\"faqs\":[]", "\"faqs\":[],\"extras\":[{\"name\":\"Quad ride\",\"type\":\"other\","
					+ "\"pricing\":\"perPerson\",\"price\":25}]")));
		this.productId = created.get("id").asString();
		this.optionId = created.get("options").get(0).get("id").asString();
		this.extraId = created.get("extras").get(0).get("id").asString();
		this.vehicleId = UUID.randomUUID();
		this.jdbc.update("INSERT INTO vehicle_classes (id, name, capacity, display_order, active, created_at, updated_at) "
				+ "VALUES (?, 'Lead van', 8, 99, true, now(), now())", this.vehicleId);
	}

	@Test
	void aLeadIsSavedUpdatedAndConvertedByTheRequest() throws Exception {
		product();
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> made = client().post("/api/public/leads?brand=" + BRAND, lead(this.day, ""));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		String token = JSON.readTree(made.body()).get("token").asString();
		assertThat(token).isNotBlank();

		// Step 3: only what is sent changes; bad values say why and save nothing.
		HttpResponse<String> bad = client().put("/api/public/leads/" + token,
				"{\"email\":\"not-an-email\",\"phone\":{\"country\":\"FR\",\"e164\":\"12\"},\"step\":4}");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(JSON.readTree(bad.body()).get("reasons").toString()).contains("\"email\":\"invalid\"",
				"\"phone.e164\":\"invalid\"", "\"step\":\"invalid\"");
		assertThat(client().put("/api/public/leads/" + token, """
				{"fullName":"Emma Laurent","email":"emma@example.com","step":3}""").statusCode()).isEqualTo(204);
		assertThat(client().put("/api/public/leads/" + token, """
				{"phone":{"country":"FR","e164":"+33612345678"},"language":"FR","pickup":"later",
				 "extras":[{"id":"%s","quantity":2}],"safety":[{"kind":"child_seat","quantity":1}],
				 "vehicleClassId":"%s"}""".formatted(this.extraId, this.vehicleId)).statusCode())
			.isEqualTo(204);
		assertThat(client().put("/api/public/leads/" + token, "{\"extras\":[{\"id\":\"" + UUID.randomUUID()
				+ "\",\"quantity\":1}],\"vehicleClassId\":\"" + UUID.randomUUID() + "\"}").body())
			.contains("\"extras\":\"invalid\"", "\"vehicleClassId\":\"invalid\"");
		assertThat(client().put("/api/public/leads/nope", "{\"fullName\":\"X\"}").statusCode()).isEqualTo(404);

		JsonNode page = ok(owner.get("/api/bookings/leads"));
		assertThat(page.get("totalItems").asLong()).isEqualTo(1);
		assertThat(page.get("counts").get("NEW").asLong()).isEqualTo(1);
		JsonNode row = page.get("items").get(0);
		assertThat(row.get("product").get("name").asString()).isEqualTo("Family tour");
		assertThat(row.get("optionName").asString()).isEqualTo("Morning");
		assertThat(row.get("time").asString()).isEqualTo("09:00");
		assertThat(row.get("peopleCount").asInt()).isEqualTo(2);
		assertThat(row.get("people").get(0).get("label").asString()).isEqualTo("Traveler");
		assertThat(row.get("estimatedTotal").decimalValue()).isEqualByComparingTo("40");
		assertThat(row.get("fullName").asString()).isEqualTo("Emma Laurent");
		assertThat(row.get("email").asString()).isEqualTo("emma@example.com");
		assertThat(row.get("phone").asString()).isEqualTo("+33612345678");
		assertThat(row.get("language").asString()).isEqualTo("fr");
		assertThat(row.get("lastStep").asInt()).isEqualTo(3);
		assertThat(row.get("choices").get("pickup").asString()).isEqualTo("later");
		// Names kept at capture time: add-ons, safety items, the vehicle.
		JsonNode choices = row.get("choices");
		assertThat(choices.get("extras").get(0).get("name").asString()).isEqualTo("Quad ride");
		assertThat(choices.get("extras").get(0).get("quantity").asInt()).isEqualTo(2);
		assertThat(choices.get("safety").get(0).get("name").asString()).isEqualTo("Child seat");
		assertThat(choices.get("vehicle").get("name").asString()).isEqualTo("Lead van");
		assertThat(row.get("status").asString()).isEqualTo("NEW");

		// The request with the token: the lead is converted and leaves the table; a bad token never fails a booking.
		HttpResponse<String> sent = client().post("/api/public/requests", request("\"" + token + "\"", "emma@"));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(ok(owner.get("/api/bookings/leads")).get("totalItems").asLong()).isZero();
		JsonNode converted = ok(owner.get("/api/bookings/leads?status=CONVERTED")).get("items").get(0);
		assertThat(converted.get("bookingId").asString()).isEqualTo(this.jdbc.queryForObject(
				"SELECT id::text FROM bookings WHERE reference = ?", String.class,
				JSON.readTree(sent.body()).get("reference").asString()));
		assertThat(client().put("/api/public/leads/" + token, "{\"fullName\":\"Later\"}").statusCode())
			.isEqualTo(204);
		assertThat(ok(owner.get("/api/bookings/leads?status=CONVERTED")).get("items").get(0).get("fullName")
			.asString()).isEqualTo("Emma Laurent");
		assertThat(client().post("/api/public/requests", request("\"bogus-token\"", "other@")).statusCode())
			.isEqualTo(201);
	}

	@Test
	void oneOpenLeadPerVisitorProductAndDay() throws Exception {
		product();
		String first = JSON.readTree(client().post("/api/public/leads?brand=" + BRAND, lead(this.day, "")).body())
			.get("token").asString();
		HttpResponse<String> again = client().post("/api/public/leads?brand=" + BRAND,
				lead(this.day, ",\"fullName\":\"Emma\""));
		assertThat(again.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(again.body()).get("token").asString()).isEqualTo(first);
		HttpResponse<String> otherDay = client().post("/api/public/leads?brand=" + BRAND, lead(this.day.plusDays(1), ""));
		assertThat(otherDay.statusCode()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM booking_leads", Integer.class)).isEqualTo(2);
		assertThat(this.jdbc.queryForObject("SELECT full_name FROM booking_leads WHERE token = ?", String.class, first))
			.isEqualTo("Emma");
		// The trip is checked like a hold.
		HttpResponse<String> bad = client().post("/api/public/leads?brand=" + BRAND,
				lead(this.day, "").replace(this.optionId, UUID.randomUUID().toString()));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("optionId");
		// 60 creates and updates per IP per 10 minutes.
		this.form.clearLimits();
		int last = 0;
		for (int i = 0; i < 61; i++) {
			last = client().put("/api/public/leads/" + first, "{\"step\":3}").statusCode();
		}
		assertThat(last).isEqualTo(429);
	}

	@Test
	void staffFilterMarkAndDeleteLeads() throws Exception {
		product();
		Client owner = loggedIn("owner@example.com");
		String withContact = JSON.readTree(client().post("/api/public/leads?brand=" + BRAND,
				lead(this.day, ",\"fullName\":\"Noah Smith\",\"email\":\"noah@example.com\"")).body())
			.get("token").asString();
		client().post("/api/public/leads?brand=" + BRAND, lead(this.day.plusDays(1), ""));
		client().post("/api/public/leads?brand=" + BRAND, lead(this.day.plusDays(2), ""));
		assertThat(ok(owner.get("/api/bookings/leads?hasContact=true")).get("totalItems").asLong()).isEqualTo(1);
		assertThat(ok(owner.get("/api/bookings/leads?hasContact=false")).get("totalItems").asLong()).isEqualTo(2);
		assertThat(ok(owner.get("/api/bookings/leads?search=noah")).get("totalItems").asLong()).isEqualTo(1);
		assertThat(ok(owner.get("/api/bookings/leads?search=family")).get("totalItems").asLong()).isEqualTo(3);
		assertThat(owner.get("/api/bookings/leads?status=WHATEVER").statusCode()).isEqualTo(400);
		String id = this.jdbc.queryForObject("SELECT id::text FROM booking_leads WHERE token = ?", String.class,
				withContact);

		// Marked: the NEW badge count goes down; the status filter works; CONVERTED can't be set by hand.
		JsonNode marked = ok(owner.patch("/api/bookings/leads/" + id, "{\"status\":\"CONTACTED\"}"));
		assertThat(marked.get("status").asString()).isEqualTo("CONTACTED");
		assertThat(marked.get("updatedBy").get("id").asString()).isNotBlank();
		JsonNode page = ok(owner.get("/api/bookings/leads?status=CONTACTED"));
		assertThat(page.get("totalItems").asLong()).isEqualTo(1);
		assertThat(page.get("counts").get("NEW").asLong()).isEqualTo(2);
		assertThat(page.get("counts").get("CONTACTED").asLong()).isEqualTo(1);
		assertThat(owner.patch("/api/bookings/leads/" + id, "{\"status\":\"CONVERTED\"}").body())
			.contains("invalid_lead");
		assertThat(owner.patch("/api/bookings/leads/" + UUID.randomUUID(), "{\"status\":\"NEW\"}").statusCode())
			.isEqualTo(404);

		// A manager with bookings.view only reads; bookings.edit changes and deletes.
		ok(owner.put("/api/users/" + this.manager.getId() + "/permissions", "{\"permissions\":[\"bookings.view\"]}"));
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/bookings/leads").statusCode()).isEqualTo(200);
		assertThat(manager.patch("/api/bookings/leads/" + id, "{\"status\":\"NEW\"}").statusCode()).isEqualTo(403);
		assertThat(manager.delete("/api/bookings/leads/" + id).statusCode()).isEqualTo(403);

		// Delete one, then the rest in bulk (unknown ids skipped); each is in the action log.
		assertThat(owner.delete("/api/bookings/leads/" + id).statusCode()).isEqualTo(204);
		assertThat(owner.delete("/api/bookings/leads/" + id).statusCode()).isEqualTo(404);
		List<String> rest = this.jdbc.queryForList("SELECT id::text FROM booking_leads", String.class);
		JsonNode bulk = ok(owner.post("/api/bookings/leads/delete", "{\"ids\":[\"" + String.join("\",\"", rest)
				+ "\",\"" + UUID.randomUUID() + "\"]}"));
		assertThat(bulk.get("deleted").asInt()).isEqualTo(2);
		assertThat(owner.post("/api/bookings/leads/delete", "{\"ids\":[]}").statusCode()).isEqualTo(400);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'LEADS_DELETED' "
				+ "AND created_at > now() - interval '1 hour'", Integer.class)).isGreaterThanOrEqualTo(2);
	}

	private String lead(LocalDate date, String more) {
		return """
				{"productId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":2},
				 "estimatedTotal":40,"step":2%s}""".formatted(this.productId, this.optionId, date, more);
	}

	private String request(String leadToken, String email) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":2},
				 "leadToken":%s,
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"%sexample.com",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, leadToken, email, Instant.now().minusSeconds(60));
	}

	private String product(String safety) {
		return """
				{"name":"Family tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"safety":%s,
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}"""
			.formatted(this.category, safety);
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
