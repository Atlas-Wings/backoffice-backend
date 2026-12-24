package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Product FAQ: create, replace, reorder, keep when left out, limits, reasons, public form. */
class ProductFaqIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private String categoryId;

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands WHERE public_id = 'brand_faqtest1'");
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
	void createReplaceReorderAndKeepWhenLeftOut() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		JsonNode created = created(owner.post("/api/products", product("Ourika", """
				[{"question":"  Is lunch included? ","answer":" Yes, a Berber lunch.\\r\\nVegetarian on request. "},
				 {"id":"ignored","question":"Can I bring\\nmy dog?","answer":"No."}]""")));
		String id = created.get("id").asString();
		assertThat(questions(created)).containsExactly("Is lunch included?", "Can I bring my dog?");
		assertThat(created.get("faqs").get(0).get("answer").asString())
			.isEqualTo("Yes, a Berber lunch.\nVegetarian on request.");
		assertThat(created.get("faqs").get(1).get("id").asString()).isNotEqualTo("ignored");
		String firstId = created.get("faqs").get(0).get("id").asString();

		// Left out on update: kept (and the ids stay).
		JsonNode kept = ok(owner.put("/api/products/" + id, product("Ourika 2", null)));
		assertThat(questions(kept)).containsExactly("Is lunch included?", "Can I bring my dog?");
		assertThat(kept.get("faqs").get(0).get("id").asString()).isEqualTo(firstId);

		// Reorder = send the list in the new order (it replaces it).
		JsonNode reordered = ok(owner.put("/api/products/" + id, product("Ourika 2", """
				[{"question":"Can I bring my dog?","answer":"No."},
				 {"question":"Is lunch included?","answer":"Yes, a Berber lunch.\\nVegetarian on request."}]""")));
		assertThat(questions(reordered)).containsExactly("Can I bring my dog?", "Is lunch included?");

		// Replace with one, then [] removes them all.
		assertThat(questions(ok(owner.put("/api/products/" + id, product("Ourika 2",
				"[{\"question\":\"Pickup?\",\"answer\":\"Yes.\"}]"))))).containsExactly("Pickup?");
		assertThat(ok(owner.put("/api/products/" + id, product("Ourika 2", "[]"))).get("faqs")).isEmpty();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_faqs", Integer.class)).isZero();

		// The action log: FAQ changes are in the product entries.
		List<String> updates = this.jdbc.queryForList("""
				SELECT new_value::text FROM audit_log WHERE action IN ('PRODUCT_CREATED', 'PRODUCT_UPDATED')
				AND target_id = ? ORDER BY id""", String.class, id);
		assertThat(updates.get(0)).contains("Is lunch included?");
		assertThat(updates.get(updates.size() - 1)).contains("\"faqs\": []");
		// Saving the same FAQ again doesn't rewrite it (same ids).
		ok(owner.put("/api/products/" + id, product("Ourika 2", "[{\"question\":\"Q\",\"answer\":\"A\"}]")));
		String faqId = this.jdbc.queryForObject("SELECT id::text FROM product_faqs", String.class);
		ok(owner.put("/api/products/" + id, product("Ourika 2", "[{\"question\":\"Q\",\"answer\":\"A\"}]")));
		assertThat(this.jdbc.queryForObject("SELECT id::text FROM product_faqs", String.class)).isEqualTo(faqId);
		// Deleting the product removes its FAQ.
		ok(owner.put("/api/products/" + id, product("Ourika 2", "[{\"question\":\"Q\",\"answer\":\"A\"}]")));
		assertThat(owner.delete("/api/products/" + id).statusCode()).isEqualTo(204);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_faqs", Integer.class)).isZero();
	}

	@Test
	void limitsAndReasonPaths() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		List<String> items = new ArrayList<>();
		for (int i = 0; i < 21; i++) {
			items.add("{\"question\":\"Q" + i + "\",\"answer\":\"A\"}");
		}
		HttpResponse<String> tooMany = owner.post("/api/products", product("Tour X", "[" + String.join(",", items) + "]"));
		assertError(tooMany, 400, "invalid_product");
		assertThat(tooMany.body()).contains("faqs: at most 20 questions");
		assertThat(owner.post("/api/products", product("Tour X", "[" + String.join(",", items.subList(0, 20)) + "]"))
			.statusCode()).isEqualTo(201);

		HttpResponse<String> bad = owner.post("/api/products", product("Tour Y", """
				[{"question":"Fine","answer":"Fine"},
				 {"question":" ","answer":"%s"},
				 {"question":"%s"}]""".formatted("a".repeat(2001), "q".repeat(201))));
		assertError(bad, 400, "invalid_product");
		assertThat(bad.body()).contains("faqs[1].question: required, 1 to 200 characters",
				"faqs[1].answer: required, 1 to 2000 characters", "faqs[2].question: required, 1 to 200 characters",
				"faqs[2].answer: required, 1 to 2000 characters");
		assertThat(bad.body()).doesNotContain("faqs[0]");
		assertThat(owner.post("/api/products", product("Tour Z", """
				[{"question":"%s","answer":"%s"}]""".formatted("q".repeat(200), "a".repeat(2000)))).statusCode())
			.isEqualTo(201);
	}

	@Test
	void thePublicFormShowsTheFaqWithoutIds() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/products", product("Ourika", """
				[{"question":"Is lunch included?","answer":"Yes."},{"question":"Dogs?","answer":"No."}]""")))
			.get("id")
			.asString();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, 'brand_faqtest1', 'Faq Tours', 'https://faq-tours.example', true, now(), now())""",
				UUID.randomUUID());
		JsonNode form = ok(client().get("/api/public/form?brand=brand_faqtest1&product=" + id));
		JsonNode faqs = form.get("product").get("faqs");
		assertThat(faqs.toString()).isEqualTo(
				"[{\"question\":\"Is lunch included?\",\"answer\":\"Yes.\"},{\"question\":\"Dogs?\",\"answer\":\"No.\"}]");
	}

	// ---------------------------------------------------------------- helpers

	/** @param faqs the JSON list, or null to leave it out */
	private String product(String name, String faqs) {
		return """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":20}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}%s}""".formatted(name, this.categoryId,
				(faqs != null) ? ",\"faqs\":" + faqs : "");
	}

	private static List<String> questions(JsonNode product) {
		List<String> questions = new ArrayList<>();
		product.get("faqs").forEach((faq) -> questions.add(faq.get("question").asString()));
		return questions;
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
