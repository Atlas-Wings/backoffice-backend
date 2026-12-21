package ma.atlaswings.backoffice.legal;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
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

/** Legal pages: CRUD, slugs per brand, server-made HTML, permissions, action log, public fallback. */
class LegalPagesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String DOC = """
			{"type":"doc","content":[{"type":"heading","attrs":{"level":1},"content":[{"type":"text","text":"%s"}]},
			 {"type":"paragraph","content":[{"type":"text","text":"Hi <b>","marks":[{"type":"bold"}]}]}]}""";

	private UUID brandA;

	private UUID brandOff;

	@BeforeEach
	void setUp() {
		clean();
		this.brandA = brand("brand_legal001", true);
		this.brandOff = brand("brand_legal002", false);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM legal_pages");
		this.jdbc.update("DELETE FROM brands WHERE public_id LIKE 'brand_legal%'");
	}

	@Test
	void createEditDeleteWithServerHtmlAndTheActionLog() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		// Slug left out: made from the title. The HTML is made by the server; client HTML is ignored.
		JsonNode created = created(owner.post("/api/legal-pages", """
				{"title":"  Privacy   policy ","kind":"PRIVACY","content":%s,"html":"<script>alert(1)</script>"}"""
			.formatted(DOC.formatted("Privacy"))));
		String id = created.get("id").asString();
		assertThat(created.get("title").asString()).isEqualTo("Privacy policy");
		assertThat(created.get("slug").asString()).isEqualTo("privacy-policy");
		assertThat(created.get("brand").isNull()).isTrue();
		assertThat(created.get("active").asBoolean()).isTrue();
		assertThat(created.get("html").asString())
			.isEqualTo("<h1>Privacy</h1><p><strong>Hi &lt;b&gt;</strong></p>");
		assertThat(created.get("updatedBy").get("displayName").isNull()).isFalse();

		// The same title again: -2. For a brand (by publicId): the plain slug is free there.
		assertThat(created(owner.post("/api/legal-pages", page("Privacy policy", null, null))).get("slug").asString())
			.isEqualTo("privacy-policy-2");
		JsonNode forBrand = created(owner.post("/api/legal-pages", page("Privacy policy", null, "brand_legal001")));
		assertThat(forBrand.get("slug").asString()).isEqualTo("privacy-policy");
		assertThat(forBrand.get("brand").get("id").asString()).isEqualTo(this.brandA.toString());
		assertThat(forBrand.get("brand").get("publicId").asString()).isEqualTo("brand_legal001");
		// A taken slug for the same brand (brand given by id): 409.
		assertError(owner.post("/api/legal-pages", page("Other", "privacy-policy", this.brandA.toString())), 409,
				"legal_slug_taken");

		// Edit: left-out slug/brand/active stay; the log keeps only what changed.
		JsonNode edited = ok(owner.put("/api/legal-pages/" + id, """
				{"title":"Privacy notice","content":%s}""".formatted(DOC.formatted("Notice"))));
		assertThat(edited.get("slug").asString()).isEqualTo("privacy-policy");
		assertThat(edited.get("html").asString()).startsWith("<h1>Notice</h1>");
		String log = this.jdbc.queryForObject("""
				SELECT old_value::text || ' -> ' || new_value::text FROM audit_log
				WHERE action = 'LEGAL_PAGE_UPDATED' AND target_id = ?""", String.class, id);
		assertThat(log).contains("\"title\": \"Privacy policy\"", "\"title\": \"Privacy notice\"",
				"\"contentChanged\": true").doesNotContain("slug");
		// Saving the same again writes no log entry.
		ok(owner.put("/api/legal-pages/" + id, """
				{"title":"Privacy notice","content":%s}""".formatted(DOC.formatted("Notice"))));
		assertThat(count("LEGAL_PAGE_UPDATED", id)).isEqualTo(1);
		// Turn off, move to All brands explicitly.
		JsonNode off = ok(owner.put("/api/legal-pages/" + id, """
				{"title":"Privacy notice","content":%s,"active":false,"brandId":null}""".formatted(DOC.formatted("N"))));
		assertThat(off.get("active").asBoolean()).isFalse();

		JsonNode list = ok(owner.get("/api/legal-pages"));
		assertThat(list).hasSize(3);
		assertThat(list.get(0).has("content")).isFalse();
		assertThat(list.get(0).get("title").asString()).isEqualTo("Privacy notice");

		assertThat(owner.delete("/api/legal-pages/" + id).statusCode()).isEqualTo(204);
		assertError(owner.get("/api/legal-pages/" + id), 404, "legal_page_not_found");
		assertThat(count("LEGAL_PAGE_CREATED", id)).isEqualTo(1);
		assertThat(count("LEGAL_PAGE_DELETED", id)).isEqualTo(1);
	}

	@Test
	void theListSwitchTurnsAPageOnAndOffAndLogsIt() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/legal-pages", page("Terms", "terms", null))).get("id").asString();
		JsonNode off = ok(owner.patch("/api/legal-pages/" + id + "/active", "{\"active\":false}"));
		assertThat(off.get("active").asBoolean()).isFalse();
		assertError(client().get("/api/public/legal/terms"), 404, "not_found");
		// No change: no new log entry.
		ok(owner.patch("/api/legal-pages/" + id + "/active", "{\"active\":false}"));
		assertThat(count("LEGAL_PAGE_DEACTIVATED", id)).isEqualTo(1);
		ok(owner.patch("/api/legal-pages/" + id + "/active", "{\"active\":true}"));
		assertThat(count("LEGAL_PAGE_ACTIVATED", id)).isEqualTo(1);
		assertThat(ok(client().get("/api/public/legal/terms")).get("title").asString()).isEqualTo("Terms");

		assertError(owner.patch("/api/legal-pages/" + id + "/active", "{\"active\":\"no\"}"), 400,
				"invalid_legal_page");
		assertError(owner.patch("/api/legal-pages/" + id + "/active", "{\"active\":true,\"title\":\"x\"}"), 400,
				"invalid_legal_page");
		assertError(owner.patch("/api/legal-pages/" + UUID.randomUUID() + "/active", "{\"active\":true}"), 404,
				"legal_page_not_found");
		// Managers need legal.edit.
		Client managerClient = loggedIn("manager@example.com");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"legal.view\"]}"));
		assertError(managerClient.patch("/api/legal-pages/" + id + "/active", "{\"active\":false}"), 403,
				"missing_permission");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"legal.view\",\"legal.edit\"]}"));
		assertThat(ok(managerClient.patch("/api/legal-pages/" + id + "/active", "{\"active\":false}")).get("active")
			.asBoolean()).isFalse();
	}

	@Test
	void badBodiesGiveOneReasonEach() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/legal-pages", """
				{"title":"","slug":"Bad Slug!","brandId":"brand_nope","active":"yes","content":"<p>html</p>"}""");
		assertError(bad, 400, "invalid_legal_page");
		assertThat(bad.body()).contains("title: 1 to 120 characters",
				"slug: a-z, 0-9 and single hyphens, 1 to 80 characters", "brandId: unknown brand",
				"active: true or false", "content: a Tiptap document");
		assertThat(owner.post("/api/legal-pages", "{\"title\":\"T\"}").body()).contains("content: required");
		assertThat(owner.post("/api/legal-pages", page("T", null, "brand_legal002")).body())
			.contains("brandId: this brand is turned off");
		String big = "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\""
				+ "a".repeat(LegalContent.MAX_BYTES) + "\"}]}]}";
		assertThat(owner.post("/api/legal-pages", "{\"title\":\"T\",\"content\":" + big + "}").body())
			.contains("content: 500 KB at most");
	}

	@Test
	void aPageHasAKindFromTheFixedList() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		// Required on create; only the fixed values.
		HttpResponse<String> missing = owner.post("/api/legal-pages", """
				{"title":"Terms","content":%s}""".formatted(DOC.formatted("T")));
		assertError(missing, 400, "invalid_legal_page");
		assertThat(missing.body()).contains("kind: required");
		HttpResponse<String> unknown = owner.post("/api/legal-pages", """
				{"title":"Terms","kind":"FAQ","content":%s}""".formatted(DOC.formatted("T")));
		assertError(unknown, 400, "invalid_legal_page");
		assertThat(unknown.body()).contains("kind: unknown");
		assertThat(owner.post("/api/legal-pages", """
				{"title":"Terms","kind":3,"content":%s}""".formatted(DOC.formatted("T"))).body()).contains("kind: unknown");

		// Round trip: create, detail, list, public page and public list. Lower case is accepted.
		JsonNode created = created(owner.post("/api/legal-pages", """
				{"title":"Terms","slug":"terms","kind":"terms","content":%s}""".formatted(DOC.formatted("T"))));
		String id = created.get("id").asString();
		assertThat(created.get("kind").asString()).isEqualTo("TERMS");
		assertThat(ok(owner.get("/api/legal-pages/" + id)).get("kind").asString()).isEqualTo("TERMS");
		assertThat(ok(owner.get("/api/legal-pages")).get(0).get("kind").asString()).isEqualTo("TERMS");
		assertThat(ok(client().get("/api/public/legal/terms")).get("kind").asString()).isEqualTo("TERMS");
		assertThat(ok(client().get("/api/public/legal")).get(0).get("kind").asString()).isEqualTo("TERMS");

		// Edit: left out = kept; a new kind is saved and logged.
		assertThat(ok(owner.put("/api/legal-pages/" + id, """
				{"title":"Terms","content":%s}""".formatted(DOC.formatted("T")))).get("kind").asString()).isEqualTo("TERMS");
		assertThat(ok(owner.put("/api/legal-pages/" + id, """
				{"title":"Terms","kind":"CANCELLATION","content":%s}""".formatted(DOC.formatted("T")))).get("kind")
			.asString()).isEqualTo("CANCELLATION");
		assertThat(this.jdbc.queryForObject("""
				SELECT old_value::text || ' -> ' || new_value::text FROM audit_log
				WHERE action = 'LEGAL_PAGE_UPDATED' AND target_id = ?""", String.class, id))
			.contains("\"kind\": \"TERMS\"", "\"kind\": \"CANCELLATION\"");
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value ->> 'kind' FROM audit_log WHERE action = 'LEGAL_PAGE_CREATED' AND target_id = ?""",
				String.class, id)).isEqualTo("TERMS");
		assertError(owner.put("/api/legal-pages/" + id, """
				{"title":"Terms","kind":"NOPE","content":%s}""".formatted(DOC.formatted("T"))), 400, "invalid_legal_page");

		// The V56 default: a row saved without a kind is OTHER; the database refuses other values.
		UUID raw = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO legal_pages (id, title, slug, content, html, created_at, updated_at)
				VALUES (?, 'Old page', 'old-page', '{"type":"doc","content":[]}'::jsonb, '', now(), now())""", raw);
		assertThat(this.jdbc.queryForObject("SELECT kind FROM legal_pages WHERE id = ?", String.class, raw))
			.isEqualTo("OTHER");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> this.jdbc.update(
				"UPDATE legal_pages SET kind = 'FAQ' WHERE id = ?", raw))
			.isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
	}

	@Test
	void slugAvailableIsPerBrand() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String id = created(owner.post("/api/legal-pages", page("Terms", "terms", null))).get("id").asString();
		JsonNode taken = ok(owner.get("/api/legal-pages/slug-available?slug=Terms"));
		assertThat(taken.get("available").asBoolean()).isFalse();
		assertThat(taken.get("reason").asString()).isEqualTo("taken");
		assertThat(taken.get("normalized").asString()).isEqualTo("terms");
		assertThat(ok(owner.get("/api/legal-pages/slug-available?slug=terms&exceptId=" + id)).get("available")
			.asBoolean()).isTrue();
		assertThat(ok(owner.get("/api/legal-pages/slug-available?slug=terms&brandId=brand_legal001")).get("available")
			.asBoolean()).isTrue();
		assertThat(ok(owner.get("/api/legal-pages/slug-available?slug=%20%21")).get("reason").asString())
			.isEqualTo("invalid");
	}

	@Test
	void managersNeedTheLegalKeys() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client managerClient = loggedIn("manager@example.com");
		// None by default.
		assertError(managerClient.get("/api/legal-pages"), 403, "missing_permission");
		assertError(managerClient.post("/api/legal-pages", page("T", null, null)), 403, "missing_permission");
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"legal.view\",\"legal.create\"]}"));
		assertThat(ok(managerClient.get("/api/legal-pages"))).isEmpty();
		String id = created(managerClient.post("/api/legal-pages", page("T", null, null))).get("id").asString();
		assertError(managerClient.put("/api/legal-pages/" + id, page("T2", null, null)), 403, "missing_permission");
		assertError(managerClient.delete("/api/legal-pages/" + id), 403, "missing_permission");
		user("driver@example.com", Role.FLEET);
		assertThat(loggedIn("driver@example.com").get("/api/legal-pages").statusCode()).isEqualTo(403);
		assertThat(client().get("/api/legal-pages").statusCode()).isEqualTo(401);
	}

	@Test
	void websitesGetTheBrandPageElseTheAllBrandsPage() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		created(owner.post("/api/legal-pages", page("Privacy policy", "privacy", null)));
		created(owner.post("/api/legal-pages", page("Brand privacy", "privacy", "brand_legal001")));
		created(owner.post("/api/legal-pages", page("Cookies", "cookies", null)));
		String terms = created(owner.post("/api/legal-pages", page("Brand terms", "terms", "brand_legal001")))
			.get("id")
			.asString();
		created(owner.post("/api/legal-pages", """
				{"title":"Hidden","slug":"hidden","kind":"OTHER","active":false,"content":%s}""".formatted(DOC.formatted("H"))));

		Client site = client();
		HttpResponse<String> own = site.get("/api/public/legal/privacy?brand=brand_legal001");
		assertThat(own.headers().firstValue("Cache-Control").orElse("")).contains("max-age=60", "public");
		JsonNode page = ok(own);
		assertThat(page.get("title").asString()).isEqualTo("Brand privacy");
		assertThat(page.get("html").asString()).startsWith("<h1>");
		assertThat(page.get("content").get("type").asString()).isEqualTo("doc");
		assertThat(page.has("id")).isFalse();
		// Fallback to All brands; no brand, unknown brand, turned-off brand.
		assertThat(ok(site.get("/api/public/legal/cookies?brand=brand_legal001")).get("title").asString())
			.isEqualTo("Cookies");
		assertThat(ok(site.get("/api/public/legal/privacy")).get("title").asString()).isEqualTo("Privacy policy");
		assertThat(ok(site.get("/api/public/legal/privacy?brand=brand_nope")).get("title").asString())
			.isEqualTo("Privacy policy");
		assertThat(ok(site.get("/api/public/legal/privacy?brand=brand_legal002")).get("title").asString())
			.isEqualTo("Privacy policy");
		// Brand-only page: not for others. Inactive or missing: 404.
		assertError(site.get("/api/public/legal/terms"), 404, "not_found");
		assertError(site.get("/api/public/legal/hidden"), 404, "not_found");
		assertError(site.get("/api/public/legal/nope?brand=brand_legal001"), 404, "not_found");

		List<String> brandList = titles(ok(site.get("/api/public/legal?brand=brand_legal001")));
		assertThat(brandList).containsExactly("Brand privacy", "Brand terms", "Cookies");
		assertThat(titles(ok(site.get("/api/public/legal")))).containsExactly("Cookies", "Privacy policy");

		// A brand page turned off: the brand gets the All-brands page again.
		ok(owner.put("/api/legal-pages/" + terms, """
				{"title":"Brand terms","content":%s,"active":false}""".formatted(DOC.formatted("T"))));
		assertError(site.get("/api/public/legal/terms?brand=brand_legal001"), 404, "not_found");
	}

	// ---------------------------------------------------------------- helpers

	private String page(String title, String slug, String brandId) {
		return """
				{"title":"%s","kind":"OTHER",%s%s"content":%s}""".formatted(title, (slug != null) ? "\"slug\":\"" + slug + "\"," : "",
				(brandId != null) ? "\"brandId\":\"" + brandId + "\"," : "", DOC.formatted(title));
	}

	private UUID brand(String publicId, boolean active) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, now(), now())""", id, publicId, "Brand " + publicId,
				"https://" + publicId.replace('_', '-') + ".example", active);
		return id;
	}

	private int count(String action, String id) {
		return this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = ? AND target_id = ?",
				Integer.class, action, id);
	}

	private static List<String> titles(JsonNode list) {
		return java.util.stream.StreamSupport.stream(list.spliterator(), false)
			.map((row) -> row.get("title").asString())
			.toList();
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
