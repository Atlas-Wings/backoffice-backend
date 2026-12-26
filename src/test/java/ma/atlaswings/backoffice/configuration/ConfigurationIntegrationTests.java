package ma.atlaswings.backoffice.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import ma.atlaswings.backoffice.IntegrationTestBase;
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

	@BeforeEach
	void cleanConfiguration() {
		this.jdbc.update("DELETE FROM channel_visits_daily");
		this.jdbc.update("DELETE FROM products");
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
		// The logo is fetched live from the website: the URL is always there (404 when there is none).
		assertThat(brand.get("logoUrl").asString()).startsWith("/api/config/brands/" + brand.get("id").asString()
				+ "/logo?v=w");
		assertThat(brand.get("logoSource").asString()).isEqualTo("website");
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
				"{\"name\":\"Atlas Wings Travel\",\"websiteUrl\":\"atlaswings.invalid\"}"));
		assertThat(edited.get("publicId").asString()).isEqualTo(publicId);
		assertThat(edited.get("websiteUrl").asString()).isEqualTo("https://atlaswings.invalid");
		// A new website gives a new logo URL (its logo is fetched next time).
		assertThat(edited.get("logoUrl").asString()).isNotEqualTo(brand.get("logoUrl").asString());

		JsonNode withLogo = json(client.putFile("/api/config/brands/" + id + "/logo", "logo.png", PNG));
		String logoUrl = withLogo.get("logoUrl").asString();
		assertThat(logoUrl).startsWith("/api/config/brands/" + id + "/logo?v=u");
		assertThat(withLogo.get("logoSource").asString()).isEqualTo("upload");
		HttpResponse<byte[]> image = client.getBytes(logoUrl);
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.headers().firstValue("X-Logo-Source")).hasValue("upload");
		assertThat(image.headers().firstValue("Cache-Control").orElseThrow()).contains("private");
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

		// Without the upload, the website's logo is shown: this site does not exist, so 404.
		assertThat(json(client.delete("/api/config/brands/" + id + "/logo")).get("logoSource").asString())
			.isEqualTo("website");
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
	void fetchedLogosAreNotStoredAndThePublicLogo() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("owner@example.com");

		// The preview endpoint: OWNER only, and it checks the website first (no network here).
		assertThat(loggedIn("manager@example.com")
			.post("/api/config/brands/logo-preview", "{\"websiteUrl\":\"atlas.ma\"}")
			.statusCode()).isEqualTo(403);
		assertError(client.post("/api/config/brands/logo-preview", "{\"websiteUrl\":\"http://atlas.ma\"}"), 400,
				"invalid_website");

		// A site with no logo: 404, quickly, and nothing is stored.
		JsonNode brand = created(client.post("/api/config/brands",
				"{\"name\":\"Atlas\",\"websiteUrl\":\"atlas-two.invalid\"}"));
		String id = brand.get("id").asString();
		String publicId = brand.get("publicId").asString();
		assertError(client.get("/api/config/brands/" + id + "/logo"), 404, "logo_not_found");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM brand_logos", Integer.class)).isZero();

		// The public logo for the booking form: no login, active brands only.
		Client anonymous = client();
		assertError(anonymous.get("/api/public/brands/" + publicId + "/logo"), 404, "logo_not_found");
		assertError(anonymous.get("/api/public/brands/brand_nothere1/logo"), 404, "logo_not_found");
		client.putFile("/api/config/brands/" + id + "/logo", "logo.png", PNG);
		HttpResponse<byte[]> image = anonymous.getBytes("/api/public/brands/" + publicId + "/logo");
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.body()).isEqualTo(PNG);
		assertThat(image.headers().firstValue("Cache-Control").orElseThrow()).contains("public");
		assertThat(image.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("sandbox");
		// Other public paths stay closed.
		assertThat(anonymous.get("/api/config/brands/" + id + "/logo").statusCode()).isEqualTo(401);
		client.post("/api/config/brands/" + id + "/deactivate", null);
		assertError(anonymous.get("/api/public/brands/" + publicId + "/logo"), 404, "logo_not_found");
	}

	@Test
	void theMigrationDropsFetchedLogosAndKeepsUploads() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String fetched = created(client.post("/api/config/brands", "{\"name\":\"Fetched\",\"websiteUrl\":\"f.invalid\"}"))
			.get("id").asString();
		String uploaded = created(client.post("/api/config/brands", "{\"name\":\"Uploaded\",\"websiteUrl\":\"u.invalid\"}"))
			.get("id").asString();
		String reUploaded = created(client.post("/api/config/brands", "{\"name\":\"Again\",\"websiteUrl\":\"a.invalid\"}"))
			.get("id").asString();
		for (String brand : List.of(fetched, uploaded, reUploaded)) {
			this.jdbc.update("INSERT INTO brand_logos (brand_id, content_type, bytes, updated_at) VALUES (?::uuid, 'image/png', ?, now())",
					brand, PNG);
		}
		// What the old code logged: a fetched logo has "source": "website", an upload has none.
		logoChanged(fetched, "{\"source\": \"website\", \"url\": \"https://f.invalid/i.png\"}");
		logoChanged(uploaded, "{\"contentType\": \"image/png\", \"bytes\": 12}");
		logoChanged(reUploaded, "{\"source\": \"website\"}");
		logoChanged(reUploaded, "{\"contentType\": \"image/png\", \"bytes\": 12}");

		String migration = new String(getClass().getResourceAsStream("/db/migration/V17__fetched_logos_not_stored.sql")
			.readAllBytes(), StandardCharsets.UTF_8);
		this.jdbc.execute(migration);

		assertThat(this.jdbc.queryForList("SELECT brand_id::text FROM brand_logos", String.class))
			.containsExactlyInAnyOrder(uploaded, reUploaded);
	}

	private void logoChanged(String brandId, String newValue) {
		this.jdbc.update("""
				INSERT INTO audit_log (created_at, actor_type, action, category, target_type, target_id, new_value)
				VALUES (clock_timestamp(), 'SYSTEM', 'BRAND_LOGO_CHANGED', 'CONFIG', 'BRAND', ?, ?::jsonb)""",
				brandId, newValue);
	}

	@Test
	void brandNameIsOptionalRefetchAndQuarters() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		JsonNode named = created(client.post("/api/config/brands",
				"{\"name\":\"Marrakech Go\",\"websiteUrl\":\"go.invalid\"}"));
		// No name: read from the site; a site that can't be read gives the domain (no network here).
		JsonNode fromDomain = created(client.post("/api/config/brands", "{\"websiteUrl\":\"www.brand-one.invalid\"}"));
		assertThat(fromDomain.get("name").asString()).isEqualTo("brand-one.invalid");
		assertError(client.post("/api/config/brands", "{\"name\":\"Go\"}"), 400, "invalid_website");
		// Editing with an empty name keeps the name.
		assertThat(json(client.put("/api/config/brands/" + named.get("id").asString(), "{\"websiteUrl\":\"go.invalid\"}"))
			.get("name").asString()).isEqualTo("Marrakech Go");

		// Fetch again: a site that does not answer gives a clear error, and nothing changes.
		HttpResponse<String> refetch = client.post("/api/config/brands/" + fromDomain.get("id").asString() + "/refetch",
				null);
		assertThat(refetch.statusCode()).isEqualTo(502);
		assertThat(refetch.body()).contains("\"error\":\"website_unreachable\"");
		assertError(client.post("/api/config/brands/" + java.util.UUID.randomUUID() + "/refetch", null), 404,
				"brand_not_found");

		// Requests per quarter: zeros until the booking forms exist, same series shape as channels.
		JsonNode stats = json(client.get("/api/config/brands/stats?year=2026"));
		assertThat(stats.get("year").asInt()).isEqualTo(2026);
		assertThat(stats.get("bucket").asString()).isEqualTo("quarter");
		JsonNode line = stats.get("brands").get(0);
		assertThat(line.get("requests").asLong()).isZero();
		assertThat(line.get("series").toString()).isEqualTo("[{\"start\":\"2026-01-01\",\"quarter\":1,\"requests\":0},"
				+ "{\"start\":\"2026-04-01\",\"quarter\":2,\"requests\":0},{\"start\":\"2026-07-01\",\"quarter\":3,"
				+ "\"requests\":0},{\"start\":\"2026-10-01\",\"quarter\":4,\"requests\":0}]");
		assertThat(stats.get("brands").size()).isEqualTo(2);
		assertThat(json(client.get("/api/config/brands/stats")).get("year").asInt()).isGreaterThanOrEqualTo(2026);
		assertError(client.get("/api/config/brands/stats?year=1999"), 400, "invalid_range");

		user("manager@example.com", Role.MANAGER);
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/config/brands/stats").statusCode()).isEqualTo(403);
		assertThat(manager.post("/api/config/brands/" + named.get("id").asString() + "/refetch", null).statusCode())
			.isEqualTo(403);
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
		// Visits come from POST /api/public/visits (VisitsIntegrationTests); here, rows written directly. Requests and
		// bookings come from the real form bookings, not from the table's requests column.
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
		assertThat(line.get("requests").asLong()).isZero();
		assertThat(line.get("series").toString()).isEqualTo("[{\"start\":\"2026-01-01\",\"visits\":14,\"requests\":0,"
				+ "\"bookings\":0},{\"start\":\"2026-01-02\",\"visits\":0,\"requests\":0,\"bookings\":0},"
				+ "{\"start\":\"2026-01-03\",\"visits\":5,\"requests\":0,\"bookings\":0}]");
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
		assertThat(series.get(0).toString())
			.isEqualTo("{\"start\":\"2026-01-01\",\"visits\":19,\"requests\":0,\"bookings\":0}");
		assertThat(series.get(1).toString())
			.isEqualTo("{\"start\":\"2026-01-05\",\"visits\":7,\"requests\":0,\"bookings\":0}");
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

		// A version 1 save (the old WhatsApp note) is read with the defaults (version 3 since batch 11).
		JsonNode settings = json(client.get("/api/config/form-settings"));
		assertThat(settings.get("version").asInt()).isEqualTo(3);
		assertThat(settings.get("dates").toString()).isEqualTo("{\"minNoticeHours\":24,\"maxMonthsAhead\":6,"
				+ "\"firstSlot\":\"08:00\",\"lastSlot\":\"20:00\",\"slotStepMinutes\":15}");
		assertThat(settings.get("tickets").toString()).isEqualTo("{\"maxPerBooking\":15,\"infantsCountTowardMax\":true}");
		assertThat(settings.get("contact").toString())
			.isEqualTo("{\"languages\":[\"en\",\"fr\",\"ar\",\"es\"],\"allowPasteConfirmEmail\":true}");
		assertThat(settings.get("help").get("whatsappNumber").isNull()).isTrue();
		assertThat(settings.has("whatsappNote")).isFalse();

		JsonNode saved = json(client.put("/api/config/form-settings", settings(
				"\"minNoticeHours\":12,\"maxMonthsAhead\":24,\"firstSlot\":\"07:30\",\"lastSlot\":\"22:00\",\"slotStepMinutes\":60",
				"\"maxPerBooking\":8,\"infantsCountTowardMax\":false", "[\"fr\",\"en\"]", "false",
				"\"+212 650-123456\"")));
		assertThat(saved.get("dates").get("firstSlot").asString()).isEqualTo("07:30");
		assertThat(saved.get("dates").get("maxMonthsAhead").asInt()).isEqualTo(24);
		assertThat(saved.get("tickets").get("maxPerBooking").asInt()).isEqualTo(8);
		assertThat(saved.get("contact").get("languages").toString()).isEqualTo("[\"fr\",\"en\"]");
		assertThat(saved.get("contact").get("allowPasteConfirmEmail").asBoolean()).isFalse();
		assertThat(saved.get("help").get("whatsappNumber").asString()).isEqualTo("+212650123456");
		assertThat(saved.get("updatedBy").get("id").asString()).isEqualTo(owner.getId().toString());
		assertThat(json(client.get("/api/config/form-settings")).get("dates").get("slotStepMinutes").asInt())
			.isEqualTo(60);
		// Saving the same again is not logged twice; an empty number is no number.
		client.put("/api/config/form-settings", settings(
				"\"minNoticeHours\":12,\"maxMonthsAhead\":24,\"firstSlot\":\"07:30\",\"lastSlot\":\"22:00\",\"slotStepMinutes\":60",
				"\"maxPerBooking\":8,\"infantsCountTowardMax\":false", "[\"fr\",\"en\"]", "false",
				"\"+212650123456\""));
		String good = "\"minNoticeHours\":24,\"maxMonthsAhead\":6,\"firstSlot\":\"08:00\",\"lastSlot\":\"20:00\","
				+ "\"slotStepMinutes\":15";
		String tickets = "\"maxPerBooking\":15,\"infantsCountTowardMax\":true";
		assertThat(json(client.put("/api/config/form-settings", settings(good, tickets, "[\"en\"]", "true", "\"\"")))
			.get("help").get("whatsappNumber").isNull()).isTrue();

		HttpResponse<String> bad = client.put("/api/config/form-settings", settings(
				"\"minNoticeHours\":721,\"maxMonthsAhead\":25,\"firstSlot\":\"20:00\",\"lastSlot\":\"08:00\",\"slotStepMinutes\":20",
				"\"maxPerBooking\":51,\"infantsCountTowardMax\":\"yes\"", "[\"en\",\"en\"]", "1", "\"0600\""));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_form_settings", "dates.minNoticeHours: 0 to 720",
				"dates.maxMonthsAhead: 1 to 24", "dates.lastSlot: must be after dates.firstSlot",
				"dates.slotStepMinutes: one of 15, 30, 60", "tickets.maxPerBooking: 1 to 50",
				"tickets.infantsCountTowardMax: true or false", "contact.languages: no repeats",
				"contact.allowPasteConfirmEmail: true or false", "help.whatsappNumber");
		assertError(client.put("/api/config/form-settings", settings(good, tickets, "[]", "true", "null")), 400,
				"invalid_form_settings");
		assertError(client.put("/api/config/form-settings", settings(good, tickets, "[\"xx\"]", "true", "null")), 400,
				"invalid_form_settings");
		assertError(client.put("/api/config/form-settings", settings("\"minNoticeHours\":24,\"maxMonthsAhead\":6,"
				+ "\"firstSlot\":\"8:00\",\"lastSlot\":\"24:00\",\"slotStepMinutes\":15", tickets, "[\"en\"]", "true",
				"null")), 400, "invalid_form_settings");
		// Removed settings and old versions are refused.
		assertError(client.put("/api/config/form-settings", settings(good, tickets, "[\"en\"]", "true", "null")
			.replace("\"contact\":{", "\"contact\":{\"messagingApps\":[\"whatsapp\"],")), 400, "invalid_form_settings");
		assertError(client.put("/api/config/form-settings", settings(good, tickets, "[\"en\"]", "true", "null")
			.replace("{\"version\":2,", "{\"version\":2,\"whatsappNote\":{\"text\":\"x\"},")), 400,
				"invalid_form_settings");
		assertError(client.put("/api/config/form-settings",
				"{\"version\":1,\"whatsappNote\":{\"text\":\"x\"}}"), 400, "invalid_form_settings");

		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category FROM audit_log WHERE target_type = 'FORM_SETTINGS' AND actor_id = ?""",
				String.class, owner.getId())).containsExactly("FORM_SETTINGS_CHANGED CONFIG", "FORM_SETTINGS_CHANGED CONFIG");
	}

	private static String settings(String dates, String tickets, String languages, String paste, String number) {
		return "{\"version\":2,\"dates\":{" + dates + "},\"tickets\":{" + tickets + "},\"contact\":{\"languages\":"
				+ languages + ",\"allowPasteConfirmEmail\":" + paste + "},\"help\":{\"whatsappNumber\":" + number + "}}";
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
