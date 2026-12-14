package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Forms module (design/batch-5, section 5): the seeded types, editing them, category keys, and
 * a form turned off hiding its categories from the public form.
 */
class BookingFormsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testform1";

	private static final String TRANSFER = """
			{"name":"Transfer form","description":"From A to B: pickup, drop-off, flight number.","active":true}""";

	@BeforeEach
	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("""
				UPDATE booking_forms SET active = TRUE, name = CASE key WHEN 'transfer' THEN 'Transfer form'
				  WHEN 'circuit' THEN 'Circuit form' ELSE 'Day trip form' END,
				  description = CASE key WHEN 'transfer' THEN 'From A to B: pickup, drop-off, flight number.'
				  WHEN 'circuit' THEN 'Several days: start date, number of days, hotels.'
				  ELSE 'One day: date, pickup place, number of people.' END""");
	}

	@Test
	void theThreeTypesAreSeededAndCanBeEdited() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		created(owner.post("/api/config/categories", "{\"name\":\"Airport\",\"bookingFormKey\":\"transfer\"}"));

		JsonNode list = ok(owner.get("/api/config/booking-forms"));
		assertThat(list).hasSize(3);
		assertThat(list.get(0).get("key").asString()).isEqualTo("transfer");
		assertThat(list.get(0).get("name").asString()).isEqualTo("Transfer form");
		assertThat(list.get(0).get("categoryCount").asLong()).isEqualTo(1);
		assertThat(list.get(1).get("key").asString()).isEqualTo("circuit");
		assertThat(list.get(2).get("key").asString()).isEqualTo("day-trip");
		assertThat(list.get(2).get("description").asString()).isEqualTo("One day: date, pickup place, number of people.");

		JsonNode edited = ok(owner.put("/api/config/booking-forms/transfer",
				"{\"name\":\"  Airport   transfer \",\"description\":\"\",\"active\":false}"));
		assertThat(edited.get("name").asString()).isEqualTo("Airport transfer");
		assertThat(edited.get("description").asString()).isEmpty();
		assertThat(edited.get("active").asBoolean()).isFalse();
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'BOOKING_FORM_UPDATED' AND target_id = 'transfer'",
				Integer.class)).isEqualTo(1);

		HttpResponse<String> bad = owner.put("/api/config/booking-forms/circuit",
				"{\"name\":\"" + "x".repeat(41) + "\",\"description\":\"" + "y".repeat(161) + "\",\"x\":1}");
		assertError(bad, 400, "invalid_booking_form");
		assertThat(bad.body()).contains("name: 1 to 40 characters", "description: 160 characters at most",
				"active: true or false", "x: unknown field");
		assertError(owner.put("/api/config/booking-forms/cruise", TRANSFER), 404, "booking_form_not_found");
	}

	@Test
	void aCategoryMayOnlyPointToAnExistingForm() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/config/categories",
				"{\"name\":\"Boats\",\"bookingFormKey\":\"cruise\"}");
		assertError(bad, 400, "validation_error");
		assertThat(bad.body()).contains("bookingFormKey: one of transfer, circuit, day-trip");
		String id = created(owner.post("/api/config/categories", "{\"name\":\"Trips\",\"bookingFormKey\":\"day-trip\"}"))
			.get("id").asString();
		// A key saved before the forms table existed may stay as it is.
		this.jdbc.update("UPDATE categories SET booking_form_key = 'old-form' WHERE id = ?::uuid", id);
		assertThat(owner.put("/api/config/categories/" + id, "{\"name\":\"Trips 2\",\"bookingFormKey\":\"old-form\"}")
			.statusCode()).isEqualTo(200);
	}

	@Test
	void aFormTurnedOffHidesItsCategoriesFromThePublicForm() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Form Tours', 'https://form-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		String tours = created(owner.post("/api/config/categories", "{\"name\":\"Tours\",\"bookingFormKey\":\"day-trip\"}"))
			.get("id").asString();
		JsonNode category = ok(owner.get("/api/config/categories/" + tours));
		assertThat(category.get("visible").asBoolean()).isTrue();
		String productId = created(owner.post("/api/products", """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}}""".formatted(tours)))
			.get("id").asString();

		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)).get("product");
		assertThat(form.get("bookingForm").toString()).isEqualTo(
				"{\"key\":\"day-trip\",\"name\":\"Day trip form\",\"description\":\"One day: date, pickup place, number of people.\"}");

		ok(owner.put("/api/config/booking-forms/day-trip",
				"{\"name\":\"Day trip form\",\"description\":\"\",\"active\":false}"));
		assertThat(ok(owner.get("/api/config/categories/" + tours)).get("visible").asBoolean()).isFalse();
		HttpResponse<String> hidden = client().get("/api/public/form?brand=" + BRAND + "&product=" + productId);
		assertThat(hidden.statusCode()).isEqualTo(410);
		assertThat(hidden.body()).contains("product_inactive");
	}

	@Test
	void keysForReadingAndEditing() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		Client client = loggedIn("manager@example.com");
		assertError(client.get("/api/config/booking-forms"), 403, "missing_permission");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"categories.view\"]}"));
		assertThat(client.get("/api/config/booking-forms").statusCode()).isEqualTo(200);
		assertError(client.put("/api/config/booking-forms/transfer", TRANSFER), 403, "missing_permission");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"form-settings.edit\"]}"));
		assertThat(client.put("/api/config/booking-forms/transfer", TRANSFER).statusCode()).isEqualTo(200);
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
