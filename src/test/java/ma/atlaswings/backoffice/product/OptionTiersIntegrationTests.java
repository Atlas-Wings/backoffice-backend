package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Design t6e: a tier per product option; optional again (owner, 2026-12-24). */
class OptionTiersIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private UUID category;

	@BeforeEach
	void setUp() {
		clean();
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test tiers', 99, true, NULL, 'booking', now(), now())""", this.category);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test tiers'");
	}

	private static String option(String id, String name, String tier) {
		return """
				{%s"name":"%s","privacy":"shared","startTimes":["09:00"],%s
				 "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}"""
			.formatted((id != null) ? "\"id\":\"" + id + "\"," : "", name,
					(tier != null) ? "\"tier\":" + tier + "," : "");
	}

	private String product(String... options) {
		return """
				{"name":"Tiers tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[%s],"faqs":[]}""".formatted(this.category, String.join(",", options));
	}

	@Test
	void eachOptionHasAnOptionalTier() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Left out, null or "" all mean no tier.
		HttpResponse<String> none = owner.post("/api/products", product(option(null, "A", "\"PREMIUM\""),
				option(null, "C", null), option(null, "D", "\"\""), option(null, "E", "null")));
		assertThat(none.statusCode()).as(none.body()).isEqualTo(201);
		JsonNode n = JSON.readTree(none.body()).get("options");
		assertThat(n.get(0).get("tier").asString()).isEqualTo("PREMIUM");
		for (int i = 1; i <= 3; i++) {
			assertThat(n.get(i).get("tier").isNull()).as("option " + i).isTrue();
		}
		this.jdbc.update("DELETE FROM products WHERE id = ?::uuid", JSON.readTree(none.body()).get("id").asString());
		HttpResponse<String> made = owner.post("/api/products", product(option(null, "A", "\"PREMIUM\""),
				option(null, "B", "\"PREMIUM\"")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String id = p.get("id").asString();
		JsonNode o = p.get("options");
		// Two options may share a tier.
		assertThat(o.get(0).get("tier").asString()).isEqualTo("PREMIUM");
		assertThat(o.get(1).get("tier").asString()).isEqualTo("PREMIUM");
		assertThat(JSON.readTree(owner.get("/api/products/" + id).body()).get("options").get(0).get("tier").asString())
			.isEqualTo("PREMIUM");

		// Changed: saved and in the action log like the other option fields.
		HttpResponse<String> edited = owner.put("/api/products/" + id, product(
				option(o.get(0).get("id").asString(), "A", "\"MOST_POPULAR\""),
				option(o.get(1).get("id").asString(), "B", "\"STARTER\"")));
		assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
		JsonNode e = JSON.readTree(edited.body()).get("options");
		assertThat(e.get(0).get("tier").asString()).isEqualTo("MOST_POPULAR");
		assertThat(e.get(1).get("tier").asString()).isEqualTo("STARTER");
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'PRODUCT_UPDATED' AND target_id = ?
				  AND old_value -> 'options' -> 0 ->> 'tier' = 'PREMIUM'
				  AND new_value -> 'options' -> 0 ->> 'tier' = 'MOST_POPULAR'""", Integer.class, id)).isEqualTo(1);

		// Unknown tier: 400.
		HttpResponse<String> bad = owner.post("/api/products", product(option(null, "A", "\"GOLD\"")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains(
				"options[0].tier: null or one of STARTER, CLASSIC, MOST_POPULAR, PREMIUM, ULTIMATE");
		// An option stored before the rule keeps null (no data change) and the public form sends null.
		this.jdbc.update("UPDATE products SET options = jsonb_set(options, '{1,tier}', 'null') WHERE id = ?::uuid", id);
		assertThat(JSON.readTree(owner.get("/api/products/" + id).body()).get("options").get(1).get("tier").isNull())
			.isTrue();
		// Saving it again without a tier is fine.
		HttpResponse<String> kept = owner.put("/api/products/" + id, product(
				option(o.get(0).get("id").asString(), "A", "\"PREMIUM\""), option(o.get(1).get("id").asString(), "B", null)));
		assertThat(kept.statusCode()).as(kept.body()).isEqualTo(200);
		assertThat(JSON.readTree(kept.body()).get("options").get(1).get("tier").isNull()).isTrue();
		// The database refuses one too.
		assertThatThrownBy(() -> this.jdbc.update("""
				UPDATE products SET options = jsonb_set(options, '{0,tier}', '"GOLD"') WHERE id = ?::uuid""", id))
			.hasMessageContaining("products_option_tier_check");
	}

}
