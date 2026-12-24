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

/** Product labels: the list, create/edit/turn off/delete, on products, the filter, keys, action log. */
class LabelsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private String categoryId;

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM labels");
		this.jdbc.update("DELETE FROM categories");
	}

	@BeforeEach
	void category() {
		clean();
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Tours', 1, true, NULL, now(), now())""", id);
		this.categoryId = id.toString();
	}

	@Test
	void createEditTurnOffAndListLabels() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		JsonNode best = created(owner.post("/api/labels", "{\"name\":\"  Best   seller \",\"colour\":\"Green\"}"));
		assertThat(best.get("name").asString()).isEqualTo("Best seller");
		assertThat(best.get("colour").asString()).isEqualTo("green");
		assertThat(best.get("active").asBoolean()).isTrue();
		assertThat(best.get("productCount").asLong()).isZero();
		JsonNode newer = created(owner.post("/api/labels", "{\"name\":\"New\"}"));
		assertThat(newer.get("colour").asString()).isEqualTo("gray");

		assertError(owner.post("/api/labels", "{\"name\":\"best SELLER\"}"), 409, "label_name_taken");
		HttpResponse<String> bad = owner.post("/api/labels", "{\"name\":\"" + "x".repeat(41) + "\",\"colour\":\"gold\",\"x\":1}");
		assertError(bad, 400, "invalid_label");
		assertThat(bad.body()).contains("name: 1 to 40 characters", "colour: one of gray, red", "x: unknown field");

		String id = best.get("id").asString();
		JsonNode renamed = ok(owner.patch("/api/labels/" + id, "{\"colour\":\"teal\"}"));
		assertThat(renamed.get("name").asString()).isEqualTo("Best seller");
		assertThat(renamed.get("colour").asString()).isEqualTo("teal");
		assertError(owner.patch("/api/labels/" + id, "{\"name\":\"new\"}"), 409, "label_name_taken");
		assertThat(ok(owner.patch("/api/labels/" + id + "/active", "{\"active\":false}")).get("active").asBoolean())
			.isFalse();
		assertError(owner.patch("/api/labels/" + id + "/active", "{\"active\":\"no\"}"), 400, "invalid_label");
		assertError(owner.get("/api/labels/" + UUID.randomUUID()), 404, "label_not_found");

		assertThat(names(ok(owner.get("/api/labels")))).containsExactly("Best seller", "New");
		assertThat(names(ok(owner.get("/api/labels?active=true")))).containsExactly("New");
		assertThat(names(ok(owner.get("/api/labels?active=false")))).containsExactly("Best seller");
		assertThat(this.jdbc.queryForList(
				"SELECT action FROM audit_log WHERE target_type = 'LABEL' AND target_id = ? ORDER BY id", String.class,
				id)).containsExactly("LABEL_CREATED", "LABEL_UPDATED", "LABEL_DEACTIVATED");
	}

	@Test
	void productsCarryLabelsAndTheListFiltersByThem() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String best = created(owner.post("/api/labels", "{\"name\":\"Best seller\",\"colour\":\"green\"}")).get("id")
			.asString();
		String fresh = created(owner.post("/api/labels", "{\"name\":\"New\",\"colour\":\"blue\"}")).get("id").asString();
		String old = created(owner.post("/api/labels", "{\"name\":\"Old\"}")).get("id").asString();

		JsonNode ourika = created(owner.post("/api/products", withLabels(product("Ourika"), best, fresh, best)));
		String ourikaId = ourika.get("id").asString();
		assertThat(names(ourika.get("labels"))).containsExactly("Best seller", "New");
		String desert = created(owner.post("/api/products", product("Desert"))).get("id").asString();
		// Batch 10: a product always has a label (the tests' default one when none is given).
		assertThat(names(ok(owner.get("/api/products/" + desert)).get("labels"))).containsExactly("Test default label");

		// The list: labels on every row, and the filter (any of).
		JsonNode rows = ok(owner.get("/api/products")).get("items");
		assertThat(rows).hasSize(2);
		assertThat(ok(owner.get("/api/products?labelIds=" + fresh)).get("items")).hasSize(1);
		assertThat(ok(owner.get("/api/products?labelIds=" + fresh + "," + old)).get("items").get(0).get("labels"))
			.hasSize(2);
		assertThat(ok(owner.get("/api/products?labelIds=" + old)).get("items")).isEmpty();
		assertThat(ok(owner.get("/api/labels/" + best)).get("productCount").asLong()).isEqualTo(1);

		// Batch 10: every save sends at least one label ([] is refused).
		JsonNode full = ok(owner.get("/api/products/" + ourikaId));
		String body = product("Ourika 2");
		assertThat(names(ok(owner.put("/api/products/" + ourikaId, withLabels(body, best, fresh))).get("labels")))
			.containsExactly("Best seller", "New");

		// A turned-off label can stay but can't be added.
		ok(owner.patch("/api/labels/" + best + "/active", "{\"active\":false}"));
		ok(owner.patch("/api/labels/" + old + "/active", "{\"active\":false}"));
		assertThat(names(ok(owner.put("/api/products/" + ourikaId, withLabels(body, best))).get("labels")))
			.containsExactly("Best seller");
		HttpResponse<String> refused = owner.put("/api/products/" + desert, withLabels(product("Desert"), old));
		assertError(refused, 400, "invalid_product");
		assertThat(refused.body()).contains("labelIds[0]: this label is turned off");
		assertThat(owner.put("/api/products/" + desert, withLabels(product("Desert"), UUID.randomUUID().toString()))
			.body()).contains("labelIds[0]: unknown label");
		assertThat(owner.put("/api/products/" + ourikaId, withLabels(body)).body()).contains("labelIds: required");
		assertThat(full.get("labels")).hasSize(2);

		// Action log: the product's label changes.
		List<String> changes = this.jdbc.queryForList("""
				SELECT new_value::text FROM audit_log WHERE action = 'PRODUCT_LABELS_CHANGED' AND target_id = ?
				ORDER BY id""", String.class, ourikaId);
		assertThat(changes).hasSize(2);
		assertThat(changes.get(1)).contains("\"removed\": [\"New\"]");
	}

	@Test
	void deletingAUsedLabelRemovesItFromItsProducts() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String label = created(owner.post("/api/labels", "{\"name\":\"Promo\",\"colour\":\"red\"}")).get("id").asString();
		for (String name : List.of("Tour A", "Tour B")) {
			created(owner.post("/api/products", withLabels(product(name), label)));
		}
		assertThat(ok(owner.get("/api/labels/" + label)).get("productCount").asLong()).isEqualTo(2);
		assertThat(ok(owner.delete("/api/labels/" + label)).get("removedFromProducts").asInt()).isEqualTo(2);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_labels", Integer.class)).isZero();
		assertError(owner.delete("/api/labels/" + label), 404, "label_not_found");
		assertThat(this.jdbc.queryForObject(
				"SELECT old_value::text FROM audit_log WHERE action = 'LABEL_DELETED' AND target_id = ?", String.class,
				label)).contains("\"productCount\": 2");
		// Deleting a product removes its links too.
		String other = created(owner.post("/api/labels", "{\"name\":\"Other\"}")).get("id").asString();
		String product = created(owner.post("/api/products", withLabels(product("Tour C"), other))).get("id").asString();
		assertThat(owner.delete("/api/products/" + product).statusCode()).isEqualTo(204);
		assertThat(ok(owner.get("/api/labels/" + other)).get("productCount").asLong()).isZero();
	}

	@Test
	void aLabelCanHaveACustomHexColour() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		JsonNode custom = created(owner.post("/api/labels", "{\"name\":\"Eco\",\"colour\":\" #B4461F \"}"));
		assertThat(custom.get("colour").asString()).isEqualTo("#b4461f");
		String id = custom.get("id").asString();
		assertThat(ok(owner.patch("/api/labels/" + id, "{\"colour\":\"0a7\"}")).get("colour").asString())
			.isEqualTo("#00aa77");
		assertThat(ok(owner.patch("/api/labels/" + id, "{\"colour\":\"pink\"}")).get("colour").asString())
			.isEqualTo("pink");
		for (String bad : new String[] { "#12345", "#gggggg", "rgb(1,2,3)", "" }) {
			HttpResponse<String> response = owner.patch("/api/labels/" + id, "{\"colour\":\"" + bad + "\"}");
			assertError(response, 400, "invalid_label");
			assertThat(response.body()).contains("or a hex colour like #b4461f");
		}
	}

	@Test
	void managersNeedTheLabelKeysButProductViewersCanRead() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		String label = created(owner.post("/api/labels", "{\"name\":\"Promo\"}")).get("id").asString();
		Client client = loggedIn("manager@example.com");

		// Day-one keys: products yes, labels no. Reading is allowed with products.view.
		assertThat(client.get("/api/labels").statusCode()).isEqualTo(200);
		assertError(client.post("/api/labels", "{\"name\":\"X\"}"), 403, "missing_permission");
		assertError(client.patch("/api/labels/" + label, "{\"colour\":\"red\"}"), 403, "missing_permission");
		assertError(client.patch("/api/labels/" + label + "/active", "{\"active\":false}"), 403, "missing_permission");
		assertError(client.delete("/api/labels/" + label), 403, "missing_permission");

		// With labels.create (inline from the product form): create only.
		ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"products.edit\",\"labels.create\"]}"));
		assertThat(client.post("/api/labels", "{\"name\":\"Inline\"}").statusCode()).isEqualTo(201);
		assertError(client.delete("/api/labels/" + label), 403, "missing_permission");
		// No products.view and no labels.view: no list.
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"bookings.view\"]}"));
		assertError(client.get("/api/labels"), 403, "missing_permission");
		// Fleet: never.
		user("driver@example.com", Role.FLEET);
		assertThat(loggedIn("driver@example.com").get("/api/labels").statusCode()).isEqualTo(403);
	}

	// ---------------------------------------------------------------- helpers

	private String product(String name) {
		return """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}}""".formatted(name, this.categoryId);
	}

	private static String withLabels(String product, String... ids) {
		List<String> quoted = new ArrayList<>();
		for (String id : ids) {
			quoted.add("\"" + id + "\"");
		}
		return product.substring(0, product.lastIndexOf('}')) + ",\"labelIds\":[" + String.join(",", quoted) + "]}";
	}

	private static List<String> names(JsonNode labels) {
		List<String> names = new ArrayList<>();
		labels.forEach((label) -> names.add(label.get("name").asString()));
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
