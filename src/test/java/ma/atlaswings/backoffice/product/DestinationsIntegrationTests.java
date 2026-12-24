package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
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
 * Destinations (design/batch-5, section 4): CRUD like labels, colours named or hex, product
 * destinationIds, the public form, the keys and the action log.
 */
class DestinationsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testdest1";

	private String categoryId;

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM destinations");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@BeforeEach
	void category() {
		clean();
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Tours', 1, true, NULL, now(), now())""", id);
		this.categoryId = id.toString();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Dest Tours', 'https://dest-tours.example', true, now(), now())""", UUID.randomUUID(),
				BRAND);
	}

	@Test
	void createEditTurnOffAndListDestinations() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		JsonNode marrakech = created(owner.post("/api/destinations",
				"{\"name\":\"  Marrakech   Medina \",\"colour\":\"#B4461F\"}"));
		assertThat(marrakech.get("name").asString()).isEqualTo("Marrakech Medina");
		assertThat(marrakech.get("colour").asString()).isEqualTo("#b4461f");
		assertThat(marrakech.get("active").asBoolean()).isTrue();
		assertThat(marrakech.get("productCount").asLong()).isZero();
		JsonNode agafay = created(owner.post("/api/destinations", "{\"name\":\"Agafay\"}"));
		assertThat(agafay.get("colour").asString()).isEqualTo("gray");

		assertError(owner.post("/api/destinations", "{\"name\":\"agafay\"}"), 409, "destination_name_taken");
		HttpResponse<String> bad = owner.post("/api/destinations",
				"{\"name\":\"" + "x".repeat(61) + "\",\"colour\":\"gold\",\"x\":1}");
		assertError(bad, 400, "invalid_destination");
		assertThat(bad.body()).contains("name: 1 to 60 characters", "colour: one of gray, red",
				"or a hex colour like #b4461f", "x: unknown field");
		assertThat(owner.post("/api/destinations", "{\"name\":\"" + "y".repeat(60) + "\"}").statusCode())
			.isEqualTo(201);

		String id = marrakech.get("id").asString();
		// Editable like labels (owner, 2026-12-21: the batch-10 lock is undone): only what is sent changes.
		JsonNode recoloured = ok(owner.put("/api/destinations/" + id, "{\"colour\":\"teal\"}"));
		assertThat(recoloured.get("colour").asString()).isEqualTo("teal");
		assertThat(recoloured.get("name").asString()).isEqualTo("Marrakech Medina");
		JsonNode renamed = ok(owner.patch("/api/destinations/" + id, "{\"name\":\" Marrakech  \"}"));
		assertThat(renamed.get("name").asString()).isEqualTo("Marrakech");
		assertThat(renamed.get("colour").asString()).isEqualTo("teal");
		// A name used by another destination (any case): 409. Bad values: 400. The same values: no change.
		assertError(owner.patch("/api/destinations/" + id, "{\"name\":\"AGAFAY\"}"), 409, "destination_name_taken");
		HttpResponse<String> badEdit = owner.patch("/api/destinations/" + id, "{\"name\":\"\",\"colour\":\"gold\"}");
		assertError(badEdit, 400, "invalid_destination");
		assertThat(badEdit.body()).contains("name: 1 to 60 characters", "colour: one of gray, red");
		assertThat(ok(owner.put("/api/destinations/" + id, "{\"name\":\"Marrakech\",\"colour\":\"teal\"}"))
			.get("name").asString()).isEqualTo("Marrakech");
		assertError(owner.patch("/api/destinations/" + UUID.randomUUID(), "{\"name\":\"X\"}"), 404,
				"destination_not_found");
		assertThat(this.jdbc.queryForObject("""
				SELECT old_value::text || ' -> ' || new_value::text FROM audit_log
				WHERE action = 'DESTINATION_UPDATED' AND target_id = ? ORDER BY id DESC LIMIT 1""", String.class, id))
			.contains("\"name\": \"Marrakech Medina\"", "\"name\": \"Marrakech\"");
		assertThat(ok(owner.patch("/api/destinations/" + id + "/active", "{\"active\":false}")).get("active")
			.asBoolean()).isFalse();
		assertError(owner.get("/api/destinations/" + UUID.randomUUID()), 404, "destination_not_found");

		assertThat(names(ok(owner.get("/api/destinations?active=true")))).containsExactly("Agafay", "y".repeat(60));
		assertThat(names(ok(owner.get("/api/destinations?active=false")))).containsExactly("Marrakech");
		assertThat(this.jdbc.queryForList(
				"SELECT action FROM audit_log WHERE target_type = 'DESTINATION' AND target_id = ? ORDER BY id",
				String.class, id))
			.containsExactly("DESTINATION_CREATED", "DESTINATION_UPDATED", "DESTINATION_UPDATED",
					"DESTINATION_DEACTIVATED");
	}

	@Test
	void productsCarryDestinationsAndThePublicFormShowsTheActiveOnes() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String agafay = created(owner.post("/api/destinations", "{\"name\":\"Agafay\",\"colour\":\"amber\"}"))
			.get("id").asString();
		String medina = created(owner.post("/api/destinations", "{\"name\":\"Medina\",\"colour\":\"#123456\"}"))
			.get("id").asString();

		JsonNode product = created(owner.post("/api/products", withDestinations(product("Desert dinner"), medina,
				agafay, agafay)));
		String productId = product.get("id").asString();
		assertThat(names(product.get("destinations"))).containsExactly("Agafay", "Medina");
		assertThat(product.get("destinations").get(1).get("colour").asString()).isEqualTo("#123456");
		assertThat(ok(owner.get("/api/destinations/" + agafay)).get("productCount").asLong()).isEqualTo(1);
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value::text FROM audit_log WHERE action = 'PRODUCT_DESTINATIONS_CHANGED' AND target_id = ?
				ORDER BY id DESC LIMIT 1""", String.class, productId))
			.contains("Agafay", "Medina");

		// Unknown ids are refused; every save needs at least one (batch 10).
		HttpResponse<String> unknown = owner.post("/api/products",
				withDestinations(product("Other"), UUID.randomUUID().toString()));
		assertError(unknown, 400, "invalid_product");
		assertThat(unknown.body()).contains("destinationIds[0]: unknown destination");
		HttpResponse<String> none = owner.put("/api/products/" + productId,
				withDestinations(product("Desert dinner")).replace("\"destinationIds\":[]", "\"destinationIds\":[]"));
		assertError(none, 400, "invalid_product");
		assertThat(none.body()).contains("destinationIds: required");
		JsonNode same = ok(owner.put("/api/products/" + productId, withDestinations(product("Desert dinner"), agafay,
				medina)));
		assertThat(names(same.get("destinations"))).containsExactly("Agafay", "Medina");
		// A rename shows on the product at once (it keeps the destination by id).
		ok(owner.patch("/api/destinations/" + medina, "{\"name\":\"Old Medina\"}"));
		assertThat(names(ok(owner.get("/api/products/" + productId)).get("destinations")))
			.containsExactly("Agafay", "Old Medina");

		// Public form: the active ones, {name, colour}.
		ok(owner.patch("/api/destinations/" + medina + "/active", "{\"active\":false}"));
		JsonNode form = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)).get("product");
		assertThat(form.get("destinations").toString()).isEqualTo("[{\"name\":\"Agafay\",\"colour\":\"amber\"}]");
		// A turned-off destination stays on the product but can't be added to another one.
		assertThat(owner.put("/api/products/" + productId, withDestinations(product("Desert dinner"), medina))
			.statusCode()).isEqualTo(200);
		assertThat(owner.post("/api/products", withDestinations(product("Third"), medina)).body())
			.contains("destinationIds[0]: this destination is turned off");

		// The products list (batch 7): rows carry destinations; destinationId filters (any of them).
		String other = created(owner.post("/api/products", withDestinations(product("No place"), agafay))).get("id")
			.asString();
		created(owner.post("/api/products", product("Nowhere")));
		JsonNode rows = ok(owner.get("/api/products?sort=name")).get("items");
		JsonNode desert = null;
		for (JsonNode row : rows) {
			if (row.get("id").asString().equals(productId)) {
				desert = row;
			}
		}
		assertThat(desert).isNotNull();
		// (Only Old Medina is left on it since the last save.)
		assertThat(names(desert.get("destinations"))).containsExactly("Old Medina");
		assertThat(desert.get("destinations").get(0).get("colour").asString()).isEqualTo("#123456");
		assertThat(ok(owner.get("/api/products?destinationId=" + medina)).get("items")).hasSize(1);
		assertThat(ok(owner.get("/api/products?destinationId=" + medina + "&destinationId=" + agafay)).get("items"))
			.hasSize(2);
		assertThat(ok(owner.get("/api/products?destinationId=" + agafay)).get("items")).hasSize(1);
		assertThat(other).isNotBlank();

		// Deleting removes it from its products.
		JsonNode removed = ok(owner.delete("/api/destinations/" + medina));
		assertThat(removed.get("removedFromProducts").asInt()).isEqualTo(1);
		assertThat(ok(owner.get("/api/products/" + productId)).get("destinations")).isEmpty();
	}

	@Test
	void managersNeedTheDestinationKeys() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/destinations", "{\"name\":\"Essaouira\"}")).get("id").asString();
		Client client = loggedIn("manager@example.com");

		// Day-one keys: none for destinations; reading is allowed with products.view (the product editor).
		assertThat(client.get("/api/destinations").statusCode()).isEqualTo(200);
		assertError(client.post("/api/destinations", "{\"name\":\"X\"}"), 403, "missing_permission");
		assertError(client.put("/api/destinations/" + id, "{\"colour\":\"red\"}"), 403, "missing_permission");
		assertError(client.delete("/api/destinations/" + id), 403, "missing_permission");

		ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"destinations.create\",\"destinations.edit\",\"destinations.delete\"]}"));
		assertThat(client.post("/api/destinations", "{\"name\":\"Fes\"}").statusCode()).isEqualTo(201);
		assertThat(client.put("/api/destinations/" + id, "{\"colour\":\"red\"}").statusCode()).isEqualTo(200);
		assertThat(client.delete("/api/destinations/" + id).statusCode()).isEqualTo(200);
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"bookings.view\"]}"));
		assertError(client.get("/api/destinations"), 403, "missing_permission");

		JsonNode catalog = ok(owner.get("/api/permissions/catalogue"));
		assertThat(catalog.toString()).contains("\"destinations.view\"", "\"destinations.create\"",
				"\"destinations.edit\"", "\"destinations.delete\"");
	}

	// ---------------------------------------------------------------- helpers

	private String product(String name) {
		return """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}}""".formatted(name, this.categoryId);
	}

	private static String withDestinations(String product, String... ids) {
		List<String> quoted = new ArrayList<>();
		for (String id : ids) {
			quoted.add("\"" + id + "\"");
		}
		return product.substring(0, product.lastIndexOf('}')) + ",\"destinationIds\":[" + String.join(",", quoted)
				+ "]}";
	}

	private static List<String> names(JsonNode list) {
		List<String> names = new ArrayList<>();
		list.forEach((item) -> names.add(item.get("name").asString()));
		return names;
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
