package ma.atlaswings.backoffice.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Settings › General is the owner's, and every user (and the login page) gets the same look. */
class WorkspaceAppearanceIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String LOOK = """
			{"version":4,"theme":"dark","template":"sage-garden","accent":"#b4461f","shape":"pill","sidebar":"lined",\
			"font":"dm-sans","textSize":"lg","iconSet":"iconsax","iconStyle":"bulk","density":"compact",\
			"reduceMotion":true,"activeMarker":true,"menuOpenOnHover":true,"stickyHeaders":false,"showTooltips":false,\
			"showNavCounts":false,"subMenuOpenOnHover":true,"productTabs":false,"optionsAccordion":true,\
			"navCountModules":{"bookings":false,"action-log":true},"customAccents":["#b4461f","#123456"]}""";

	@BeforeEach
	@AfterEach
	void defaultLook() {
		this.jdbc.update("UPDATE workspace_settings SET appearance = '{}' WHERE id = 1");
	}

	@Test
	void theOwnerSetsTheLookAndEveryoneGetsIt() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		long logStart = this.jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM audit_log", Long.class);

		assertThat(ok(client().get("/api/public/workspace")).get("appearance").get("template").asString())
			.isEqualTo("atlas");
		HttpResponse<String> saved = owner.put("/api/settings/appearance", LOOK);
		assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
		assertThat(saved.body()).isEqualTo(LOOK);

		// The login page (no login), and every role in /me: the same values.
		assertThat(ok(client().get("/api/public/workspace")).get("appearance").toString()).isEqualTo(LOOK);
		for (String email : new String[] { "owner@example.com", "manager@example.com", "driver@example.com" }) {
			assertThat(ok(loggedIn(email).get("/api/auth/me")).get("appearance").toString()).as(email).isEqualTo(LOOK);
		}

		// One action log entry with old and new; saving the same again writes nothing.
		ok(owner.put("/api/settings/appearance", LOOK));
		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category || ' ' || target_type FROM audit_log
				WHERE id > ? AND action = 'APPEARANCE_CHANGED'""", String.class, logStart))
			.containsExactly("APPEARANCE_CHANGED CONFIG WORKSPACE");
		String newValue = this.jdbc.queryForObject(
				"SELECT new_value::text FROM audit_log WHERE id > ? AND action = 'APPEARANCE_CHANGED'", String.class,
				logStart);
		assertThat(newValue).contains("\"template\": \"sage-garden\"");

		// The same rules as the user settings: removed values and bad colours are refused.
		HttpResponse<String> bad = owner.put("/api/settings/appearance",
				LOOK.replace("\"sage-garden\"", "\"solar-dusk\"").replace("\"#123456\"", "\"zz\""));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_preferences", "template: must be one of", "customAccents[1]");
		assertThat(ok(client().get("/api/public/workspace")).get("appearance").toString()).isEqualTo(LOOK);
	}

	@Test
	void onlyTheOwnerChangesIt() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		// Even a manager with every key.
		for (String key : ma.atlaswings.backoffice.permission.PermissionCatalog.KEYS) {
			this.jdbc.update("INSERT INTO user_permissions (user_id, permission_key) VALUES (?, ?) ON CONFLICT DO NOTHING",
					manager.getId(), key);
		}
		assertError(loggedIn("manager@example.com").put("/api/settings/appearance", LOOK), 403, "owner_only");
		assertThat(loggedIn("driver@example.com").put("/api/settings/appearance", LOOK).statusCode()).isEqualTo(403);
		assertThat(client().put("/api/settings/appearance", LOOK).statusCode()).isEqualTo(401);
		assertThat(ok(client().get("/api/public/workspace")).get("appearance").get("theme").asString())
			.isEqualTo("system");

		// The old per-user settings still answer (deprecated) and don't change the workspace look.
		Client driver = loggedIn("driver@example.com");
		assertThat(driver.put("/api/me/preferences", LOOK).statusCode()).isEqualTo(200);
		assertThat(ok(driver.get("/api/auth/me")).get("appearance").get("theme").asString()).isEqualTo("system");
	}

	@Test
	void theMigrationSeedsTheLookFromTheOwner() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?", LOOK, owner.getId());
		User manager = user("manager@example.com", Role.MANAGER);
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				LOOK.replace("\"sage-garden\"", "\"claude\""), manager.getId());
		// The UPDATE of V26, run again on this data.
		String sql = Files.readString(Path.of("src/main/resources/db/migration/V26__workspace_appearance.sql"));
		this.jdbc.update(sql.substring(sql.indexOf("UPDATE workspace_settings"), sql.lastIndexOf(';')));

		assertThat(ok(client().get("/api/public/workspace")).get("appearance").toString()).isEqualTo(LOOK);
		// The owner's own row is kept (not deleted).
		assertThat(this.jdbc.queryForObject("SELECT preferences::text FROM users WHERE id = ?", String.class,
				owner.getId())).contains("sage-garden");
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
