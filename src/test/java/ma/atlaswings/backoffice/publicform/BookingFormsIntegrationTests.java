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
			{"name":"Transfer form","description":"","active":true}""";

	@BeforeEach
	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("DELETE FROM booking_forms WHERE key NOT IN ('booking', 'transfer')");
		this.jdbc.update("""
				UPDATE booking_forms SET active = TRUE, name = CASE key WHEN 'transfer' THEN 'Transfer form'
				  ELSE 'Booking form' END,
				  description = CASE key WHEN 'transfer' THEN '' ELSE 'Tours, day trips, circuits and more.' END,
				  url = CASE key WHEN 'transfer' THEN 'https://transfer.atlaswings.ma'
				  ELSE 'https://book.atlaswings.ma' END""");
	}

	@Test
	void theFormsAreATableWithCreateEditAndDelete() throws Exception {
		// The audit log is append-only: only this test's rows count.
		long auditStart = this.jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM audit_log", Long.class);
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		created(owner.post("/api/config/categories", "{\"name\":\"Airport\",\"bookingFormKey\":\"transfer\"}"));

		JsonNode list = ok(owner.get("/api/config/booking-forms"));
		assertThat(list).hasSize(2);
		assertThat(list.get(0).get("key").asString()).isEqualTo("booking");
		assertThat(list.get(0).get("url").asString()).isEqualTo("https://book.atlaswings.ma");
		assertThat(list.get(1).get("key").asString()).isEqualTo("transfer");
		assertThat(list.get(1).get("url").asString()).isEqualTo("https://transfer.atlaswings.ma");
		assertThat(list.get(1).get("categoryCount").asLong()).isEqualTo(1);

		// Create.
		JsonNode golf = created(owner.post("/api/config/booking-forms",
				"{\"key\":\"golf\",\"name\":\" Golf  form \",\"url\":\"https://golf.atlaswings.ma\"}"));
		assertThat(golf.get("name").asString()).isEqualTo("Golf form");
		assertThat(golf.get("active").asBoolean()).isTrue();
		assertThat(ok(owner.get("/api/config/booking-forms")).get(2).get("key").asString()).isEqualTo("golf");
		assertError(owner.post("/api/config/booking-forms",
				"{\"key\":\"golf\",\"name\":\"Golf\",\"url\":\"https://golf.atlaswings.ma\"}"), 409,
				"booking_form_key_taken");
		HttpResponse<String> bad = owner.post("/api/config/booking-forms",
				"{\"key\":\"Golf Form\",\"name\":\"\",\"url\":\"http://golf.ma\",\"x\":1}");
		assertError(bad, 400, "invalid_booking_form");
		assertThat(bad.body()).contains("key: 2 to 30 small letters, digits or -", "name: 1 to 40 characters",
				"url: an https address", "x: unknown field");

		// Edit (url left out = unchanged), on/off.
		JsonNode edited = ok(owner.put("/api/config/booking-forms/transfer",
				"{\"name\":\"  Airport   transfer \",\"description\":\"\",\"active\":false}"));
		assertThat(edited.get("name").asString()).isEqualTo("Airport transfer");
		assertThat(edited.get("url").asString()).isEqualTo("https://transfer.atlaswings.ma");
		assertThat(edited.get("active").asBoolean()).isFalse();
		// Form-off (2026-12-30): turning the transfer form on from the table passes the Transfer tab's checks.
		HttpResponse<String> notReady = owner.patch("/api/config/booking-forms/transfer/active", "{\"active\":true}");
		assertError(notReady, 400, "invalid_booking_form");
		assertThat(notReady.body()).contains("general.active: give at least one vehicle class a price first");
		assertThat(ok(owner.get("/api/config/transfer-settings")).get("general").get("active").asBoolean()).isFalse();
		assertThat(ok(owner.put("/api/config/booking-forms/golf",
				"{\"name\":\"Golf\",\"url\":\"https://golf2.atlaswings.ma\",\"active\":true}")).get("url").asString())
			.isEqualTo("https://golf2.atlaswings.ma");
		assertError(owner.put("/api/config/booking-forms/cruise", TRANSFER), 404, "booking_form_not_found");

		// Delete: only when no category uses it.
		assertError(owner.delete("/api/config/booking-forms/transfer"), 409, "booking_form_in_use");
		assertThat(owner.delete("/api/config/booking-forms/golf").statusCode()).isEqualTo(204);
		assertThat(this.jdbc.queryForList("""
				SELECT action FROM audit_log WHERE target_type = 'BOOKING_FORM' AND target_id IN ('golf', 'transfer')
				  AND id > ? ORDER BY id""", String.class, auditStart)).containsExactly("BOOKING_FORM_CREATED", "BOOKING_FORM_UPDATED",
						"BOOKING_FORM_UPDATED", "BOOKING_FORM_DELETED");
	}

	@Test
	void mainCategoriesHaveAFormAndSubCategoriesMayFollowTheirs() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/config/categories",
				"{\"name\":\"Boats\",\"bookingFormKey\":\"cruise\"}");
		assertError(bad, 400, "validation_error");
		assertThat(bad.body()).contains("bookingFormKey: one of booking, transfer");
		// A main category without a form gets the booking form.
		JsonNode tours = created(owner.post("/api/config/categories", "{\"name\":\"Tours\"}"));
		assertThat(tours.get("bookingFormKey").asString()).isEqualTo("booking");
		String toursId = tours.get("id").asString();
		// A sub-category: none = same as its main category; or its own.
		JsonNode same = created(owner.post("/api/config/categories",
				"{\"name\":\"Desert\",\"parentId\":\"" + toursId + "\"}"));
		assertThat(same.get("bookingFormKey").isNull()).isTrue();
		assertThat(same.get("effectiveBookingFormKey").asString()).isEqualTo("booking");
		JsonNode own = created(owner.post("/api/config/categories",
				"{\"name\":\"Airport runs\",\"parentId\":\"" + toursId + "\",\"bookingFormKey\":\"transfer\"}"));
		assertThat(own.get("effectiveBookingFormKey").asString()).isEqualTo("transfer");

		// A sub with none moved to the top gets the booking form.
		JsonNode moved = ok(owner.put("/api/config/categories/" + same.get("id").asString() + "/move",
				"{\"parentId\":null}"));
		assertThat(moved.get("bookingFormKey").asString()).isEqualTo("booking");
	}

	@Test
	void aFormTurnedOffHidesItsCategoriesFromThePublicForm() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Form Tours', 'https://form-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
		String main = created(owner.post("/api/config/categories", "{\"name\":\"Tours\",\"bookingFormKey\":\"booking\"}"))
			.get("id").asString();
		// A sub-category without its own form: the public form uses its main category's (the effective one).
		String tours = created(owner.post("/api/config/categories",
				"{\"name\":\"Desert\",\"parentId\":\"" + main + "\"}")).get("id").asString();
		JsonNode category = ok(owner.get("/api/config/categories/" + tours));
		assertThat(category.get("visible").asBoolean()).isTrue();
		String productId = created(owner.post("/api/products", """
				{"name":"Ourika valley","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}}""".formatted(tours)))
			.get("id").asString();

		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)).get("product");
		assertThat(form.get("bookingForm").toString()).isEqualTo(
				"{\"key\":\"booking\",\"name\":\"Booking form\",\"description\":\"Tours, day trips, circuits and more.\","
						+ "\"url\":\"https://book.atlaswings.ma\"}");
		// The sub-category's own form wins.
		ok(owner.put("/api/config/categories/" + tours, "{\"name\":\"Desert\",\"bookingFormKey\":\"transfer\"}"));
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)).get("product")
			.get("bookingForm").get("key").asString()).isEqualTo("transfer");
		ok(owner.put("/api/config/categories/" + tours, "{\"name\":\"Desert\"}"));

		// Form-off (2026-12-30): the form refuses new requests; its categories are not hidden.
		ok(owner.patch("/api/config/booking-forms/booking/active", "{\"active\":false}"));
		assertThat(ok(owner.get("/api/config/categories/" + tours)).get("visible").asBoolean()).isTrue();
		HttpResponse<String> off = client().get("/api/public/form?brand=" + BRAND + "&product=" + productId);
		assertThat(off.statusCode()).isEqualTo(410);
		assertThat(off.body()).contains("\"error\":\"form_off\"", "\"brand\"", "\"appearance\"", "\"languages\"",
				"\"helpWhatsapp\"").doesNotContain("\"options\"", "\"prices\"");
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
