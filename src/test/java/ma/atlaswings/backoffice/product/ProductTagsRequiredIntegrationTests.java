package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Batch 10: every product save needs at least one label and one destination. */
class ProductTagsRequiredIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private String categoryId;

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test tags'");
	}

	@BeforeEach
	void category() {
		clean();
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test tags', 90, true, NULL, 'booking', now(), now())""", id);
		this.categoryId = id.toString();
	}

	@Test
	void everySaveNeedsALabelAndADestination() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> none = owner.post("/api/products", product("[]", "[]"));
		assertThat(none.statusCode()).isEqualTo(400);
		assertThat(none.body()).contains("\"error\":\"invalid_product\"", "labelIds: required", "destinationIds: required");

		// With both: saved. An edit that empties one is refused too.
		JsonNode saved = JSON.readTree(owner.post("/api/products",
				product("[\"" + DEFAULT_LABEL_ID + "\"]", "[\"" + DEFAULT_DESTINATION_ID + "\"]")).body());
		String id = saved.get("id").asString();
		HttpResponse<String> edit = owner.put("/api/products/" + id, product("[\"" + DEFAULT_LABEL_ID + "\"]", "[]"));
		assertThat(edit.statusCode()).isEqualTo(400);
		assertThat(edit.body()).contains("destinationIds: required").doesNotContain("labelIds: required");
	}

	private String product(String labels, String destinations) {
		return """
				{"name":"Tagged tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30},
				 "labelIds":%s,"destinationIds":%s}""".formatted(this.categoryId, labels, destinations);
	}

}
