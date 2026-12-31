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

/** Owner, 2026-12-25: an optional ribbon text per product option ("Most popular"), on the option card. */
class OptionRibbonsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testribbon";

	private UUID category;

	@BeforeEach
	void setUp() {
		clean();
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test ribbons', 99, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Ribbon Tours', 'https://ribbon.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test ribbons'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	private static String option(String id, String name, String ribbon) {
		return """
				{%s"name":"%s","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],%s
				 "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}"""
			.formatted((id != null) ? "\"id\":\"" + id + "\"," : "", name,
					(ribbon != null) ? "\"ribbon\":" + ribbon + "," : "");
	}

	private String product(String... options) {
		return """
				{"name":"Ribbon tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[%s],"faqs":[]}""".formatted(this.category, String.join(",", options));
	}

	@Test
	void eachOptionHasAnOptionalRibbon() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> made = owner.post("/api/products", product(option(null, "A", "\"  Most popular  \""),
				option(null, "B", "\"   \""), option(null, "C", null), option(null, "D", "null")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String id = p.get("id").asString();
		JsonNode o = p.get("options");
		// Trimmed; blank, left out or null = none. The tier data stays as it is.
		assertThat(o.get(0).get("ribbon").asString()).isEqualTo("Most popular");
		assertThat(o.get(1).get("ribbon").isNull()).isTrue();
		assertThat(o.get(2).get("ribbon").isNull()).isTrue();
		assertThat(o.get(3).get("ribbon").isNull()).isTrue();
		assertThat(o.get(0).get("tier").asString()).isEqualTo("CLASSIC");
		assertThat(JSON.readTree(owner.get("/api/products/" + id).body()).get("options").get(0).get("ribbon")
			.asString()).isEqualTo("Most popular");

		// Changed: saved and in the action log.
		HttpResponse<String> edited = owner.put("/api/products/" + id,
				product(option(o.get(0).get("id").asString(), "A", "\"Best value\"")));
		assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
		assertThat(JSON.readTree(edited.body()).get("options").get(0).get("ribbon").asString()).isEqualTo("Best value");
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'PRODUCT_UPDATED' AND target_id = ?
				  AND old_value -> 'options' -> 0 ->> 'ribbon' = 'Most popular'
				  AND new_value -> 'options' -> 0 ->> 'ribbon' = 'Best value'""", Integer.class, id)).isEqualTo(1);

		// The booking form gets it.
		JsonNode form = JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + id).body());
		assertThat(form.get("product").get("options").get(0).get("ribbon").asString()).isEqualTo("Best value");

		// 24 characters at most (25 is refused), one line.
		HttpResponse<String> bad = owner.post("/api/products", product(option(null, "A", "\"" + "x".repeat(25) + "\""),
				option(null, "B", "\"Most\\npopular\""), option(null, "C", "\"" + "é".repeat(24) + "\"")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].ribbon: 24 characters at most",
				"options[1].ribbon: one line of plain text").doesNotContain("options[2].ribbon");
	}

	/** An option with a ribbon and these extra keys (raw JSON, e.g. "ribbonColor":"#AA0000"). */
	private static String styled(String id, String name, String extra) {
		String base = option(id, name, "\"Most popular\"");
		return base.substring(0, base.lastIndexOf('}')) + ((extra != null && !extra.isEmpty()) ? "," + extra : "")
				+ "}";
	}

	@Test
	void eachRibbonHasItsOwnColourAndFont() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Owner, 2026-12-30: a colour (saved lower case, no contrast rule) and a font of the form fonts; null = default.
		HttpResponse<String> made = owner.post("/api/products", product(
				styled(null, "A", "\"ribbonColor\":\"#FFF3B0\",\"ribbonFont\":\"playfair\""), styled(null, "B", "")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String id = p.get("id").asString();
		JsonNode a = p.get("options").get(0);
		String aId = a.get("id").asString();
		String bId = p.get("options").get(1).get("id").asString();
		assertThat(a.get("ribbonColor").asString()).isEqualTo("#fff3b0");
		assertThat(a.get("ribbonFont").asString()).isEqualTo("playfair");
		assertThat(p.get("options").get(1).get("ribbonColor").isNull()).isTrue();
		assertThat(p.get("options").get(1).get("ribbonFont").isNull()).isTrue();

		// The booking form gets both.
		JsonNode form = JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + id).body());
		assertThat(form.get("product").get("options").get(0).get("ribbonColor").asString()).isEqualTo("#fff3b0");
		assertThat(form.get("product").get("options").get(0).get("ribbonFont").asString()).isEqualTo("playfair");

		// An old hub tab (no keys) keeps them; the ribbon switched off keeps them too.
		HttpResponse<String> old = owner.put("/api/products/" + id, product(option(aId, "A", "null"),
				option(bId, "B", "\"Most popular\"")));
		assertThat(old.statusCode()).as(old.body()).isEqualTo(200);
		JsonNode kept = JSON.readTree(old.body()).get("options").get(0);
		assertThat(kept.get("ribbon").isNull()).isTrue();
		assertThat(kept.get("ribbonColor").asString()).isEqualTo("#fff3b0");
		assertThat(kept.get("ribbonFont").asString()).isEqualTo("playfair");

		// An explicit null clears; the change is in the action log.
		HttpResponse<String> cleared = owner.put("/api/products/" + id, product(
				styled(aId, "A", "\"ribbonColor\":null,\"ribbonFont\":\"inter\""), styled(bId, "B", "")));
		assertThat(cleared.statusCode()).as(cleared.body()).isEqualTo(200);
		JsonNode now = JSON.readTree(cleared.body()).get("options").get(0);
		assertThat(now.get("ribbonColor").isNull()).isTrue();
		assertThat(now.get("ribbonFont").asString()).isEqualTo("inter");
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'PRODUCT_UPDATED' AND target_id = ?
				  AND old_value -> 'options' -> 0 ->> 'ribbonColor' = '#fff3b0'
				  AND new_value -> 'options' -> 0 ->> 'ribbonFont' = 'inter'""", Integer.class, id)).isEqualTo(1);

		// Bad values: one reason each.
		HttpResponse<String> bad = owner.post("/api/products", product(
				styled(null, "A", "\"ribbonColor\":\"red\",\"ribbonFont\":\"comic-sans\"")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].ribbonColor: a colour like #008768",
				"options[0].ribbonFont: one of jakarta, inter");
	}

	@Test
	void eachRibbonMayHaveItsOwnTextColour() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Owner, 2026-12-31: null = automatic (dark or white by contrast); else "#rrggbb" saved lower case, no
		// contrast rule.
		HttpResponse<String> made = owner.post("/api/products", product(
				styled(null, "A", "\"ribbonColor\":\"#1E3A8A\",\"ribbonTextColor\":\" #FFFFFF \""), styled(null, "B", "")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String id = p.get("id").asString();
		String aId = p.get("options").get(0).get("id").asString();
		String bId = p.get("options").get(1).get("id").asString();
		assertThat(p.get("options").get(0).get("ribbonTextColor").asString()).isEqualTo("#ffffff");
		assertThat(p.get("options").get(1).get("ribbonTextColor").isNull()).isTrue();
		// The booking form gets it (null = automatic).
		JsonNode form = JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + id).body())
			.get("product").get("options");
		assertThat(form.get(0).get("ribbonTextColor").asString()).isEqualTo("#ffffff");
		assertThat(form.get(1).has("ribbonTextColor")).isTrue();
		assertThat(form.get(1).get("ribbonTextColor").isNull()).isTrue();
		// No contrast rule: white text on a white ribbon saves.
		assertThat(owner.put("/api/products/" + id, product(
				styled(aId, "A", "\"ribbonColor\":\"#ffffff\",\"ribbonTextColor\":\"#ffffff\""), styled(bId, "B", "")))
			.statusCode()).isEqualTo(200);
		// An old hub tab (no key) keeps it; the ribbon switched off keeps it too.
		JsonNode kept = JSON.readTree(owner.put("/api/products/" + id, product(option(aId, "A", "null"),
				option(bId, "B", "\"Most popular\""))).body()).get("options").get(0);
		assertThat(kept.get("ribbon").isNull()).isTrue();
		assertThat(kept.get("ribbonTextColor").asString()).isEqualTo("#ffffff");
		// An explicit null = automatic again.
		JsonNode cleared = JSON.readTree(owner.put("/api/products/" + id, product(
				styled(aId, "A", "\"ribbonTextColor\":null"), styled(bId, "B", ""))).body()).get("options").get(0);
		assertThat(cleared.get("ribbonTextColor").isNull()).isTrue();
		// A bad value: its own reason.
		HttpResponse<String> bad = owner.post("/api/products", product(
				styled(null, "A", "\"ribbonTextColor\":\"white\"")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].ribbonTextColor: a colour like #ffffff");
	}

}
