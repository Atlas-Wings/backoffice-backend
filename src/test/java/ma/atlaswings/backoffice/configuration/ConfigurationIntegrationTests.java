package ma.atlaswings.backoffice.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.configuration.logo.LogoFinder;
import ma.atlaswings.backoffice.configuration.logo.LogoPreviews;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Module 2, Configuration: access, categories, brands (+ logo), channels, tracking link, form settings. */
class ConfigurationIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13 };

	@org.springframework.beans.factory.annotation.Autowired
	private LogoPreviews previews;

	@BeforeEach
	void cleanConfiguration() {
		this.jdbc.update("DELETE FROM channel_visits_daily");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM brands");
		this.jdbc.update("DELETE FROM channels WHERE built_in = false");
		this.jdbc.update("UPDATE channels SET active = true");
		this.jdbc.update("""
				UPDATE form_settings SET updated_by = NULL, settings = '{"version": 1, "whatsappNote":
				{"enabled": true, "text": "We may contact you on WhatsApp at this number."}}'""");
	}

	@Test
	void ownerOnly() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client manager = loggedIn("manager@example.com");
		Client driver = loggedIn("driver@example.com");

		for (String path : List.of("/api/config/categories", "/api/config/brands", "/api/config/channels",
				"/api/config/form-settings", "/api/config/tracking-link?brandId=x&channelId=y",
				"/api/config/channels/stats?from=2026-01-01&to=2026-01-31")) {
			assertThat(manager.get(path).statusCode()).as(path).isEqualTo(403);
			assertThat(driver.get(path).statusCode()).as(path).isEqualTo(403);
			assertThat(client().get(path).statusCode()).as(path).isEqualTo(401);
		}
		assertThat(manager.post("/api/config/categories", "{\"name\":\"Transport\"}").statusCode()).isEqualTo(403);
		assertThat(manager.put("/api/config/form-settings", "{}").statusCode()).isEqualTo(403);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM categories", Integer.class)).isZero();
		assertThat(loggedIn("owner@example.com").get("/api/config/categories").statusCode()).isEqualTo(200);
	}

	@Test
	void categories() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		JsonNode transport = created(client.post("/api/config/categories",
				"{\"name\":\" Transport \",\"description\":\"Airport and city\",\"bookingFormKey\":\"transfer\"}"));
		JsonNode excursions = created(client.post("/api/config/categories", "{\"name\":\"Excursions\"}"));
		assertThat(transport.get("name").asString()).isEqualTo("Transport");
		assertThat(transport.get("displayOrder").asInt()).isEqualTo(1);
		assertThat(excursions.get("displayOrder").asInt()).isEqualTo(2);
		assertThat(transport.get("active").asBoolean()).isTrue();
		assertThat(transport.get("productCount").asLong()).isZero();
		assertThat(transport.get("updatedBy").get("id").asString()).isEqualTo(owner.getId().toString());

		assertError(client.post("/api/config/categories", "{\"name\":\"TRANSPORT\"}"), 409, "category_name_taken");
		assertError(client.post("/api/config/categories", "{\"name\":\"T\"}"), 400, "validation_error");
		assertError(client.post("/api/config/categories", "{\"name\":\"Ok\",\"description\":\"" + "x".repeat(201)
				+ "\"}"), 400, "validation_error");
		assertError(client.post("/api/config/categories", "{\"name\":\"Ok\",\"displayOrder\":0}"), 400,
				"validation_error");

		String transportId = transport.get("id").asString();
		String excursionsId = excursions.get("id").asString();
		JsonNode edited = json(client.put("/api/config/categories/" + transportId,
				"{\"name\":\"Transfers\",\"description\":null,\"bookingFormKey\":\"transfer\"}"));
		assertThat(edited.get("name").asString()).isEqualTo("Transfers");
		assertThat(edited.get("description").isNull()).isTrue();
		assertThat(edited.get("displayOrder").asInt()).isEqualTo(1);

		assertThat(json(client.post("/api/config/categories/" + excursionsId + "/deactivate", null)).get("active")
			.asBoolean()).isFalse();
		assertThat(json(client.post("/api/config/categories/" + excursionsId + "/activate", null)).get("active")
			.asBoolean()).isTrue();

		JsonNode reordered = json(client.put("/api/config/categories/order",
				"{\"ids\":[\"" + excursionsId + "\",\"" + transportId + "\"]}"));
		assertThat(reordered.get(0).get("id").asString()).isEqualTo(excursionsId);
		assertThat(reordered.get(0).get("displayOrder").asInt()).isEqualTo(1);
		assertThat(reordered.get(1).get("displayOrder").asInt()).isEqualTo(2);
		assertError(client.put("/api/config/categories/order", "{\"ids\":[\"" + excursionsId + "\"]}"), 400,
				"invalid_order");
		assertThat(ids(json(client.get("/api/config/categories")))).containsExactly(excursionsId, transportId);

		// Categories are never deleted, only deactivated (owner decision).
		assertThat(client.delete("/api/config/categories/" + excursionsId).statusCode()).isEqualTo(405);
		assertThat(json(client.get("/api/config/categories/" + excursionsId)).get("id").asString())
			.isEqualTo(excursionsId);
		assertError(client.get("/api/config/categories/" + java.util.UUID.randomUUID()), 404, "category_not_found");

		assertThat(configActions("CATEGORY")).containsExactly("CATEGORY_CREATED", "CATEGORY_CREATED",
				"CATEGORY_UPDATED", "CATEGORY_DEACTIVATED", "CATEGORY_ACTIVATED", "CATEGORIES_REORDERED");
	}

	@Test
	void brandsAndLogo() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		JsonNode brand = created(client.post("/api/config/brands",
				"{\"name\":\"Atlas Wings\",\"websiteUrl\":\"HTTPS://Www.AtlasWings.ma/\"}"));
		assertThat(brand.get("websiteUrl").asString()).isEqualTo("https://www.atlaswings.ma");
		String publicId = brand.get("publicId").asString();
		assertThat(publicId).matches("brand_[a-z0-9]{8}");
		assertThat(brand.get("logoUrl").isNull()).isTrue();
		assertThat(brand.get("requestCount").asLong()).isZero();

		assertError(client.post("/api/config/brands", "{\"name\":\"Other\",\"websiteUrl\":\"http://other.ma\"}"), 400,
				"invalid_website");
		assertError(client.post("/api/config/brands", "{\"name\":\"Other\",\"websiteUrl\":\"other.ma/page\"}"), 400,
				"invalid_website");
		assertError(client.post("/api/config/brands", "{\"name\":\"Other\",\"websiteUrl\":\"www.atlaswings.ma\"}"),
				409, "website_taken");
		assertError(client.post("/api/config/brands", "{\"name\":\"atlas wings\",\"websiteUrl\":\"b.ma\"}"), 409,
				"brand_name_taken");

		String id = brand.get("id").asString();
		JsonNode edited = json(client.put("/api/config/brands/" + id,
				"{\"name\":\"Atlas Wings Travel\",\"websiteUrl\":\"atlaswings.com\"}"));
		assertThat(edited.get("publicId").asString()).isEqualTo(publicId);
		assertThat(edited.get("websiteUrl").asString()).isEqualTo("https://atlaswings.com");

		JsonNode withLogo = json(client.putFile("/api/config/brands/" + id + "/logo", "logo.png", PNG));
		String logoUrl = withLogo.get("logoUrl").asString();
		assertThat(logoUrl).startsWith("/api/config/brands/" + id + "/logo?v=");
		HttpResponse<byte[]> image = client.getBytes(logoUrl);
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.headers().firstValue("Content-Type")).hasValue("image/png");
		assertThat(image.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("sandbox");
		assertThat(image.body()).isEqualTo(PNG);

		byte[] script = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"
			.getBytes(StandardCharsets.UTF_8);
		assertError(client.putFile("/api/config/brands/" + id + "/logo", "logo.svg", script), 400, "invalid_logo");
		assertError(client.putFile("/api/config/brands/" + id + "/logo", "logo.png", "hello".getBytes()), 400,
				"invalid_logo");
		byte[] big = new byte[LogoFiles.MAX_BYTES + 1];
		System.arraycopy(PNG, 0, big, 0, PNG.length);
		assertError(client.putFile("/api/config/brands/" + id + "/logo", "big.png", big), 413, "file_too_large");
		byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><circle r=\"4\"/></svg>".getBytes(StandardCharsets.UTF_8);
		assertThat(client.putFile("/api/config/brands/" + id + "/logo", "logo.svg", svg).statusCode()).isEqualTo(200);
		assertThat(client.getBytes("/api/config/brands/" + id + "/logo").headers().firstValue("Content-Type"))
			.hasValue("image/svg+xml");

		assertThat(json(client.delete("/api/config/brands/" + id + "/logo")).get("logoUrl").isNull()).isTrue();
		assertError(client.get("/api/config/brands/" + id + "/logo"), 404, "logo_not_found");

		assertThat(json(client.post("/api/config/brands/" + id + "/deactivate", null)).get("active").asBoolean())
			.isFalse();
		// Never deleted, only deactivated (owner decision).
		assertThat(client.delete("/api/config/brands/" + id).statusCode()).isEqualTo(405);
		assertThat(client.get("/api/config/brands/" + id).statusCode()).isEqualTo(200);
		assertThat(configActions("BRAND")).containsExactly("BRAND_CREATED", "BRAND_UPDATED", "BRAND_LOGO_CHANGED",
				"BRAND_LOGO_CHANGED", "BRAND_LOGO_REMOVED", "BRAND_DEACTIVATED");
	}

	@Test
	void logoFromWebsiteIsSavedWithItsToken() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User other = user("other-owner-like@example.com", Role.MANAGER);
		Client client = loggedIn("owner@example.com");

		// The preview endpoint: OWNER only, and it checks the website first (no network here).
		assertThat(loggedIn("other-owner-like@example.com")
			.post("/api/config/brands/logo-preview", "{\"websiteUrl\":\"atlas.ma\"}")
			.statusCode()).isEqualTo(403);
		assertError(client.post("/api/config/brands/logo-preview", "{\"websiteUrl\":\"http://atlas.ma\"}"), 400,
				"invalid_website");

		// A fetched logo (the fetch itself is tested in LogoFinderTests) is saved with the brand.
		String token = this.previews.put(owner.getId(),
				new LogoFinder.FoundLogo("image/png", PNG, "https://atlas.ma/apple-touch-icon.png"));
		JsonNode brand = created(client.post("/api/config/brands",
				"{\"name\":\"Atlas\",\"websiteUrl\":\"atlas.ma\",\"logoPreviewToken\":\"" + token + "\"}"));
		assertThat(brand.get("logoUrl").isNull()).isFalse();
		assertThat(client.getBytes(brand.get("logoUrl").asString()).body()).isEqualTo(PNG);
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value::text FROM audit_log WHERE action = 'BRAND_LOGO_CHANGED' AND target_id = ?""",
				String.class, brand.get("id").asString()))
			.contains("\"source\": \"website\"")
			.contains("https://atlas.ma/apple-touch-icon.png");

		// A token works once, for its own user, and a bad one changes nothing.
		String id = brand.get("id").asString();
		assertError(client.put("/api/config/brands/" + id,
				"{\"name\":\"Atlas\",\"websiteUrl\":\"atlas.ma\",\"logoPreviewToken\":\"" + token + "\"}"), 400,
				"logo_token_invalid");
		String othersToken = this.previews.put(other.getId(),
				new LogoFinder.FoundLogo("image/png", PNG, "https://atlas.ma/x.png"));
		assertError(client.post("/api/config/brands",
				"{\"name\":\"Bee\",\"websiteUrl\":\"b.ma\",\"logoPreviewToken\":\"" + othersToken + "\"}"), 400,
				"logo_token_invalid");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM brands", Integer.class)).isOne();
	}

	@Test
	void channelsAndBuiltInOnes() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		JsonNode list = json(client.get("/api/config/channels"));
		assertThat(list.size()).isEqualTo(2);
		assertThat(list.get(0).get("builtIn").asBoolean()).isTrue();
		List<String> codes = new ArrayList<>();
		list.forEach((channel) -> codes.add(channel.get("code").asString()));
		assertThat(codes).containsExactlyInAnyOrder("direct", "seo");

		for (JsonNode builtIn : list) {
			String id = builtIn.get("id").asString();
			assertError(client.put("/api/config/channels/" + id, "{\"name\":\"Other\",\"code\":\"other\"}"), 409,
					"channel_built_in");
			assertError(client.post("/api/config/channels/" + id + "/deactivate", null), 409, "channel_built_in");
			assertThat(client.delete("/api/config/channels/" + id).statusCode()).isEqualTo(405);
		}

		assertError(client.post("/api/config/channels", "{\"name\":\"Instagram\",\"code\":\"Insta Gram\"}"), 400,
				"invalid_channel_code");
		assertError(client.post("/api/config/channels", "{\"name\":\"Organic\",\"code\":\"seo\"}"), 409,
				"channel_code_taken");
		JsonNode instagram = created(client.post("/api/config/channels", "{\"name\":\"Instagram\",\"code\":\"ig\"}"));
		assertThat(instagram.get("builtIn").asBoolean()).isFalse();
		assertThat(instagram.get("requestCount30d").asLong()).isZero();
		String id = instagram.get("id").asString();
		assertThat(json(client.put("/api/config/channels/" + id, "{\"name\":\"Instagram\",\"code\":\"instagram\"}"))
			.get("code").asString()).isEqualTo("instagram");
		assertThat(client.delete("/api/config/channels/" + id).statusCode()).isEqualTo(405);
		assertThat(configActions("CHANNEL")).containsExactly("CHANNEL_CREATED", "CHANNEL_UPDATED");
	}

	@Test
	void channelStats() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		// Nothing writes visits yet (the dev profile seeds sample data, tests never use it).
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM channel_visits_daily", Integer.class)).isZero();
		JsonNode brand = created(client.post("/api/config/brands", "{\"name\":\"Atlas\",\"websiteUrl\":\"atlas.ma\"}"));
		String direct = this.jdbc.queryForObject("SELECT id::text FROM channels WHERE code = 'direct'", String.class);
		visits(direct, null, "2026-01-01", 10, 1);
		visits(direct, brand.get("id").asString(), "2026-01-01", 4, 2);
		visits(direct, null, "2026-01-03", 5, 0);
		visits(direct, null, "2026-01-05", 7, 1);
		visits(direct, null, "2025-12-31", 99, 9);

		JsonNode daily = json(client.get("/api/config/channels/stats?from=2026-01-01&to=2026-01-03"));
		assertThat(daily.get("bucket").asString()).isEqualTo("day");
		JsonNode line = line(daily, "direct");
		assertThat(line.get("visits").asLong()).isEqualTo(19);
		assertThat(line.get("requests").asLong()).isEqualTo(3);
		assertThat(line.get("series").toString()).isEqualTo("[{\"start\":\"2026-01-01\",\"visits\":14,\"requests\":3},"
				+ "{\"start\":\"2026-01-02\",\"visits\":0,\"requests\":0},{\"start\":\"2026-01-03\",\"visits\":5,\"requests\":0}]");
		assertThat(line(daily, "seo").get("visits").asLong()).isZero();
		assertThat(line(daily, "seo").get("series").size()).isEqualTo(3);

		JsonNode onlyBrand = json(client.get("/api/config/channels/stats?from=2026-01-01&to=2026-01-03&brandId="
				+ brand.get("id").asString()));
		assertThat(line(onlyBrand, "direct").get("visits").asLong()).isEqualTo(4);

		// Over 90 days: weeks (Monday start; the first week starts at from).
		JsonNode weekly = json(client.get("/api/config/channels/stats?from=2026-01-01&to=2026-04-30"));
		assertThat(weekly.get("bucket").asString()).isEqualTo("week");
		JsonNode series = line(weekly, "direct").get("series");
		assertThat(series.size()).isEqualTo(18);
		assertThat(series.get(0).toString()).isEqualTo("{\"start\":\"2026-01-01\",\"visits\":19,\"requests\":3}");
		assertThat(series.get(1).toString()).isEqualTo("{\"start\":\"2026-01-05\",\"visits\":7,\"requests\":1}");
		assertThat(series.get(17).get("start").asString()).isEqualTo("2026-04-27");

		assertError(client.get("/api/config/channels/stats?from=2026-01-01"), 400, "invalid_range");
		assertError(client.get("/api/config/channels/stats?from=2026-01-01&to=2027-01-02"), 400, "invalid_range");
		assertError(client.get("/api/config/channels/stats?from=2026-02-01&to=2026-01-01"), 400, "invalid_range");
	}

	private void visits(String channelId, String brandId, String day, int visits, int requests) {
		this.jdbc.update("""
				INSERT INTO channel_visits_daily (channel_id, brand_id, day, visits, requests)
				VALUES (?::uuid, ?::uuid, ?::date, ?, ?)""", channelId, brandId, day, visits, requests);
	}

	private static JsonNode line(JsonNode stats, String code) {
		for (JsonNode line : stats.get("channels")) {
			if (line.get("code").asString().equals(code)) {
				return line;
			}
		}
		throw new AssertionError("No channel " + code);
	}

	@Test
	void trackingLink() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		JsonNode brand = created(client.post("/api/config/brands", "{\"name\":\"Atlas\",\"websiteUrl\":\"atlas.ma\"}"));
		JsonNode channel = created(client.post("/api/config/channels", "{\"name\":\"Instagram\",\"code\":\"ig\"}"));
		String brandId = brand.get("id").asString();
		String channelId = channel.get("id").asString();
		String base = "/api/config/tracking-link?brandId=" + brandId + "&channelId=" + channelId;

		JsonNode link = json(client.get(base + "&path=/tours/marrakech&campaign=summer-2026"));
		assertThat(link.get("url").asString()).isEqualTo("https://atlas.ma/tours/marrakech?utm_source=ig&utm_medium=ig"
				+ "&utm_campaign=summer-2026&aw_brand=" + brand.get("publicId").asString());
		assertThat(link.get("path").asString()).isEqualTo("tours/marrakech");
		assertThat(json(client.get(base)).get("url").asString())
			.isEqualTo("https://atlas.ma/?utm_source=ig&utm_medium=ig&aw_brand=" + brand.get("publicId").asString());

		assertError(client.get(base + "&campaign=Summer"), 400, "invalid_campaign");
		assertError(client.get(base + "&path=a?b=1"), 400, "invalid_path");
		assertError(client.get("/api/config/tracking-link?brandId=" + brandId), 400, "validation_error");
		String seo = this.jdbc.queryForObject("SELECT id::text FROM channels WHERE code = 'seo'", String.class);
		assertError(client.get("/api/config/tracking-link?brandId=" + brandId + "&channelId=" + seo), 409,
				"channel_built_in");
		client.post("/api/config/channels/" + channelId + "/deactivate", null);
		assertError(client.get(base), 409, "channel_inactive");
		client.post("/api/config/channels/" + channelId + "/activate", null);
		client.post("/api/config/brands/" + brandId + "/deactivate", null);
		assertError(client.get(base), 409, "brand_inactive");
	}

	@Test
	void formSettings() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		JsonNode settings = json(client.get("/api/config/form-settings"));
		assertThat(settings.get("version").asInt()).isEqualTo(1);
		assertThat(settings.get("whatsappNote").toString())
			.isEqualTo("{\"enabled\":true,\"text\":\"We may contact you on WhatsApp at this number.\"}");

		JsonNode saved = json(client.put("/api/config/form-settings",
				"{\"version\":1,\"whatsappNote\":{\"text\":\"  Nous pouvons vous écrire sur WhatsApp.  \"}}"));
		assertThat(saved.get("whatsappNote").get("text").asString()).isEqualTo("Nous pouvons vous écrire sur WhatsApp.");
		assertThat(saved.get("whatsappNote").get("enabled").asBoolean()).isTrue();
		assertThat(saved.get("updatedBy").get("id").asString()).isEqualTo(owner.getId().toString());

		assertError(client.put("/api/config/form-settings",
				"{\"version\":1,\"whatsappNote\":{\"enabled\":false,\"text\":\"x\"}}"), 400, "invalid_form_settings");
		assertError(client.put("/api/config/form-settings", "{\"version\":1,\"whatsappNote\":{\"text\":\" \"}}"), 400,
				"invalid_form_settings");
		assertError(client.put("/api/config/form-settings",
				"{\"version\":1,\"whatsappNote\":{\"text\":\"x\"},\"currency\":\"MAD\"}"), 400, "invalid_form_settings");
		assertError(client.put("/api/config/form-settings", "{\"version\":2,\"whatsappNote\":{\"text\":\"x\"}}"), 400,
				"invalid_form_settings");

		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category FROM audit_log WHERE target_type = 'FORM_SETTINGS' AND actor_id = ?""",
				String.class, owner.getId())).containsExactly("FORM_SETTINGS_CHANGED CONFIG");
	}

	/** Actions on this target type since this test started (the action log is never cleaned). */
	private List<String> configActions(String targetType) {
		return this.jdbc.queryForList("""
				SELECT a.action FROM audit_log a JOIN users u ON u.id = a.actor_id
				WHERE a.target_type = ? AND a.category = 'CONFIG' ORDER BY a.id""", String.class, targetType);
	}

	private static List<String> ids(JsonNode list) {
		List<String> ids = new ArrayList<>();
		list.forEach((item) -> ids.add(item.get("id").asString()));
		return ids;
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode json(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
