package ma.atlaswings.backoffice.product;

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

/** The website slug: made from the name, chosen, kept, checked, unique, public. */
class ProductSlugIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private String categoryId;

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = 'brand_slugtest'");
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
	void madeFromTheNameOrChosenAndKeptOnRename() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		JsonNode first = created(owner.post("/api/products", product("Valet Éureka", null)));
		assertThat(first.get("slug").asString()).isEqualTo("valet-eureka");
		assertThat(created(owner.post("/api/products", product("Valet Eureka", null))).get("slug").asString())
			.isEqualTo("valet-eureka-2");
		assertThat(created(owner.post("/api/products", product("New", ""))).get("slug").asString())
			.isEqualTo("new-2");
		JsonNode chosen = created(owner.post("/api/products", product("Desert", "  Sahara_Trip 3 Days ")));
		assertThat(chosen.get("slug").asString()).isEqualTo("sahara-trip-3-days");

		// The list has it too.
		JsonNode rows = ok(owner.get("/api/products?search=desert")).get("items");
		assertThat(rows.get(0).get("slug").asString()).isEqualTo("sahara-trip-3-days");

		// Renamed, slug left out: kept.
		String id = first.get("id").asString();
		assertThat(ok(owner.put("/api/products/" + id, product("Another name", null))).get("slug").asString())
			.isEqualTo("valet-eureka");
		// Its own slug is fine; another product's is taken; a new one is saved.
		assertThat(owner.put("/api/products/" + id, product("Another name", "valet-eureka")).statusCode())
			.isEqualTo(200);
		HttpResponse<String> taken = owner.put("/api/products/" + id, product("Another name", "Sahara Trip 3 Days"));
		assertError(taken, 400, "invalid_product");
		assertThat(taken.body()).contains("slug: already taken");
		assertThat(ok(owner.put("/api/products/" + id, product("Another name", "eureka-valet"))).get("slug")
			.asString()).isEqualTo("eureka-valet");
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value ->> 'slug' FROM audit_log WHERE action = 'PRODUCT_UPDATED' AND target_id = ?
				ORDER BY id DESC LIMIT 1""", String.class, id)).isEqualTo("eureka-valet");

		// Chosen but taken on create: an error (no number added).
		assertThat(owner.post("/api/products", product("Tour X", "eureka-valet")).body()).contains("slug: already taken");
		HttpResponse<String> bad = owner.post("/api/products", product("Tour X", "a-"));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("slug: invalid (a-z, 0-9 and single hyphens, 3 to 80 characters)");
		assertThat(owner.post("/api/products", product("Tour X", "Admin")).body()).contains("slug: reserved word");
	}

	@Test
	void theCheckWhileTyping() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/products", product("Valet Eureka", null))).get("id").asString();

		assertThat(ok(owner.get("/api/products/slug-available?slug=Sahara%20Trip")).toString())
			.isEqualTo("{\"available\":true,\"normalized\":\"sahara-trip\",\"reason\":null}");
		assertThat(ok(owner.get("/api/products/slug-available?slug=VALET%20eureka")).get("reason").asString())
			.isEqualTo("taken");
		assertThat(ok(owner.get("/api/products/slug-available?slug=valet-eureka&excludeId=" + id)).get("available")
			.asBoolean()).isTrue();
		assertThat(ok(owner.get("/api/products/slug-available?slug=api")).get("reason").asString())
			.isEqualTo("reserved");
		JsonNode invalid = ok(owner.get("/api/products/slug-available?slug=%21%21"));
		assertThat(invalid.get("reason").asString()).isEqualTo("invalid");
		assertThat(invalid.get("normalized").isNull()).isTrue();

		// Permissions: a manager with only products.view can't use it.
		User manager = user("manager@example.com", Role.MANAGER);
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"products.view\"]}"));
		assertError(loggedIn("manager@example.com").get("/api/products/slug-available?slug=abc"), 403,
				"missing_permission");
	}

	@Test
	void thePublicFormHasTheSlug() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/products", product("Valet Eureka", null))).get("id").asString();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, 'brand_slugtest', 'Slug Tours', 'https://slug-tours.example', true, now(), now())""",
				UUID.randomUUID());
		assertThat(ok(client().get("/api/public/form?brand=brand_slugtest&product=" + id)).get("product").get("slug")
			.asString()).isEqualTo("valet-eureka");
	}

	/** @param slug the slug to send, or null to leave it out */
	private String product(String name, String slug) {
		return """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}%s}""".formatted(name, this.categoryId,
				(slug != null) ? ",\"slug\":\"" + slug + "\"" : "");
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
