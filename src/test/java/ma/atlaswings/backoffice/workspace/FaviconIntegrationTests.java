package ma.atlaswings.backoffice.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.imageio.ImageIO;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The workspace favicon: owner-only upload and removal, public read, file checks, action log. */
class FaviconIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String PATH = "/api/settings/favicon";

	@org.springframework.beans.factory.annotation.Autowired
	private ma.atlaswings.backoffice.storage.ImageStorage storage;

	@org.springframework.beans.factory.annotation.Autowired
	private FaviconFileMigration migration;

	@BeforeEach
	void noFavicon() {
		this.jdbc.update("""
				UPDATE workspace_settings SET favicon_bytes = NULL, favicon_key = NULL, favicon_content_type = NULL,
				       favicon_size_bytes = NULL, favicon_version = NULL WHERE id = 1""");
	}

	@Test
	void theOwnerSetsAPngEveryoneReadsItAndTheOwnerRemovesIt() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		Client visitor = client();
		long logStart = this.jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM audit_log", Long.class);
		assertThat(ok(visitor.get("/api/public/workspace")).get("faviconUrl").isNull()).isTrue();
		// The forms' header: "by Atlas Wings".
		assertThat(ok(visitor.get("/api/public/workspace")).get("companyName").asString()).isEqualTo("Atlas Wings");
		// The forms' look (Form settings > Appearance), the same object the forms get; cached 60 s.
		var ws = visitor.get("/api/public/workspace");
		JsonNode look = ok(ws).get("formAppearance");
		assertThat(look.get("accent").asString()).startsWith("#");
		assertThat(look.has("size")).isTrue();
		assertThat(look.has("font")).isTrue();
		assertThat(look.has("header")).isTrue();
		assertThat(look.has("corners")).isTrue();
		assertThat(look.has("background")).isTrue();
		assertThat(ws.headers().firstValue("Cache-Control").orElse("")).contains("max-age=60", "public");
		assertError(visitor.get("/api/public/favicon"), 404, "favicon_not_found");

		// A 400 x 300 PNG becomes a 256 x 256 PNG (centre crop).
		JsonNode set = ok(owner.postFile(PATH, "logo.png", png(400, 300)));
		assertThat(set.get("contentType").asString()).isEqualTo("image/png");
		String url = set.get("url").asString();
		assertThat(url).matches("/api/public/favicon\\?v=[a-z0-9]{10}");
		assertThat(ok(visitor.get("/api/public/workspace")).get("faviconUrl").asString()).isEqualTo(url);
		HttpResponse<byte[]> image = visitor.getBytes(url);
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.headers().firstValue("Content-Type")).hasValue("image/png");
		assertThat(image.headers().firstValue("Cache-Control").orElseThrow()).contains("public", "max-age=31536000",
				"immutable");
		assertThat(image.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
		BufferedImage read = ImageIO.read(new ByteArrayInputStream(image.body()));
		assertThat(read.getWidth()).isEqualTo(256);
		assertThat(read.getHeight()).isEqualTo(256);
		// Without the current version: a short cache.
		assertThat(visitor.getBytes("/api/public/favicon").headers().firstValue("Cache-Control").orElseThrow())
			.contains("max-age=300");

		// A new upload gives a new version (the cache breaks).
		String svg = ok(owner.postFile(PATH, "logo.svg",
				"<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"><rect width=\"10\" height=\"10\"/></svg>"
					.getBytes(StandardCharsets.UTF_8))).get("url").asString();
		assertThat(svg).isNotEqualTo(url);
		HttpResponse<byte[]> svgImage = visitor.getBytes(svg);
		assertThat(svgImage.headers().firstValue("Content-Type").orElseThrow()).startsWith("image/svg+xml");
		assertThat(svgImage.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("sandbox");
		assertThat(visitor.getBytes(url).statusCode()).isEqualTo(200); // the old ?v now gets the new one, short cache

		assertThat(owner.delete(PATH).statusCode()).isEqualTo(204);
		assertThat(ok(visitor.get("/api/public/workspace")).get("faviconUrl").isNull()).isTrue();
		assertError(visitor.get("/api/public/favicon"), 404, "favicon_not_found");
		assertThat(owner.delete(PATH).statusCode()).isEqualTo(204); // nothing to remove: still fine

		assertThat(this.jdbc.queryForList(
				"SELECT action FROM audit_log WHERE target_type = 'WORKSPACE' AND id > ? ORDER BY id", String.class,
				logStart))
			.containsExactly("FAVICON_CHANGED", "FAVICON_CHANGED", "FAVICON_REMOVED");
	}

	@Test
	void theBytesLiveInTheDatabase() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		byte[] ico = { 0, 0, 1, 0, 1, 0, 16, 16, 0, 0, 1, 0, 32, 0 };
		String first = ok(owner.postFile(PATH, "favicon.ico", ico)).get("url").asString();
		assertThat(this.jdbc.queryForObject("SELECT favicon_bytes FROM workspace_settings WHERE id = 1", byte[].class))
			.isEqualTo(ico);
		assertThat(this.jdbc.queryForObject("SELECT favicon_key FROM workspace_settings WHERE id = 1", String.class))
			.isNull();
		// A new upload: new bytes, new version.
		String second = ok(owner.postFile(PATH, "logo.png", png(16, 16))).get("url").asString();
		assertThat(second).isNotEqualTo(first);
		assertThat(client().getBytes(second).headers().firstValue("Content-Type")).hasValue("image/png");
		assertThat(owner.delete(PATH).statusCode()).isEqualTo(204);
		assertThat(this.jdbc.queryForObject("SELECT favicon_bytes IS NULL FROM workspace_settings WHERE id = 1",
				Boolean.class)).isTrue();
	}

	@Test
	void anOldFaviconFileMovesIntoTheDatabaseAtStartup() throws Exception {
		byte[] ico = { 0, 0, 1, 0, 1, 0, 16, 16, 0, 0, 1, 0, 32, 0 };
		this.storage.save("workspace/favicon-oldversion1.ico", ico);
		this.jdbc.update("""
				UPDATE workspace_settings SET favicon_key = 'workspace/favicon-oldversion1.ico',
				       favicon_content_type = 'image/x-icon', favicon_size_bytes = 14, favicon_version = 'oldversion1'
				WHERE id = 1""");
		// Before the move, it is not served.
		assertThat(client().get("/api/public/favicon").statusCode()).isEqualTo(404);

		assertThat(this.migration.run()).isEqualTo("moved");
		assertThat(this.storage.read("workspace/favicon-oldversion1.ico")).isEmpty();
		HttpResponse<byte[]> image = client().getBytes("/api/public/favicon?v=oldversion1");
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.body()).isEqualTo(ico);
		assertThat(ok(client().get("/api/public/workspace")).get("faviconUrl").asString())
			.isEqualTo("/api/public/favicon?v=oldversion1");
		// A second start: nothing to do.
		assertThat(this.migration.run()).isEqualTo("none");
	}

	@Test
	void aMissingOldFileClearsTheFavicon() throws Exception {
		this.jdbc.update("""
				UPDATE workspace_settings SET favicon_key = 'workspace/favicon-gone.png',
				       favicon_content_type = 'image/png', favicon_size_bytes = 100, favicon_version = 'gone000001'
				WHERE id = 1""");
		assertThat(this.migration.run()).isEqualTo("cleared");
		assertThat(this.jdbc.queryForObject(
				"SELECT favicon_key IS NULL AND favicon_content_type IS NULL AND favicon_version IS NULL "
						+ "FROM workspace_settings WHERE id = 1", Boolean.class))
			.isTrue();
		assertThat(ok(client().get("/api/public/workspace")).get("faviconUrl").isNull()).isTrue();
		assertThat(this.migration.run()).isEqualTo("none");
	}

	@Test
	void icoAndWebpAreKeptAsTheyAre() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		byte[] ico = { 0, 0, 1, 0, 1, 0, 16, 16, 0, 0, 1, 0, 32, 0 };
		assertThat(ok(owner.postFile(PATH, "favicon.ico", ico)).get("contentType").asString()).isEqualTo("image/x-icon");
		assertThat(client().getBytes("/api/public/favicon").body()).isEqualTo(ico);
		byte[] webp = { 'R', 'I', 'F', 'F', 30, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ' };
		assertThat(ok(owner.postFile(PATH, "favicon.webp", webp)).get("contentType").asString()).isEqualTo("image/webp");
	}

	@Test
	void badFilesAreRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		byte[] jpeg = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F' };
		for (byte[] bad : List.of(jpeg, "hello".getBytes(StandardCharsets.UTF_8),
				"<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>".getBytes(StandardCharsets.UTF_8),
				"<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"></svg>".getBytes(StandardCharsets.UTF_8),
				"<svg xmlns=\"http://www.w3.org/2000/svg\"><image href=\"https://evil.example/x.png\"/></svg>"
					.getBytes(StandardCharsets.UTF_8))) {
			assertError(owner.postFile(PATH, "x.svg", bad), 400, "invalid_favicon");
		}
		byte[] big = new byte[512 * 1024 + 1];
		System.arraycopy(png(8, 8), 0, big, 0, 8);
		assertError(owner.postFile(PATH, "big.png", big), 413, "file_too_large");
		assertThat(ok(client().get("/api/public/workspace")).get("faviconUrl").isNull()).isTrue();
	}

	@Test
	void onlyTheOwnerChangesIt() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		ma.atlaswings.backoffice.user.User manager = this.users.findByEmail("manager@example.com").orElseThrow();
		// Even a manager with every key.
		for (String key : ma.atlaswings.backoffice.permission.PermissionCatalog.KEYS) {
			this.jdbc.update("INSERT INTO user_permissions (user_id, permission_key) VALUES (?, ?) ON CONFLICT DO NOTHING",
					manager.getId(), key);
		}
		Client managerClient = loggedIn("manager@example.com");
		assertError(managerClient.postFile(PATH, "logo.png", png(16, 16)), 403, "owner_only");
		assertError(managerClient.delete(PATH), 403, "owner_only");
		Client driver = loggedIn("driver@example.com");
		assertThat(driver.postFile(PATH, "logo.png", png(16, 16)).statusCode()).isEqualTo(403);
		assertThat(driver.delete(PATH).statusCode()).isEqualTo(403);
		assertThat(client().postFile(PATH, "logo.png", png(16, 16)).statusCode()).isEqualTo(401);
		// Everyone may read it.
		ok(loggedIn("owner@example.com").postFile(PATH, "logo.png", png(16, 16)));
		assertThat(driver.getBytes("/api/public/favicon").statusCode()).isEqualTo(200);
	}

	private static byte[] png(int width, int height) throws Exception {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		image.setRGB(0, 0, 0xFFFF0000);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, "png", out);
		return out.toByteArray();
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
