package ma.atlaswings.backoffice.configuration;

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

/** Turning a category or channel on/off needs categories.delete / channels.delete ("Turn on/off"), not .edit. */
class TurnOnOffKeysIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private UUID categoryId;

	private String channelId;

	private User manager;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.categoryId = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Test toggle', 99, true, NULL, now(), now())""", this.categoryId);
		user("owner@example.com", Role.OWNER);
		this.channelId = JSON.readTree(loggedIn("owner@example.com").post("/api/config/channels",
				"{\"name\":\"Test toggle\",\"code\":\"test-toggle\"}").body()).get("id").asString();
		this.manager = user("manager@example.com", Role.MANAGER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test toggle'");
		this.jdbc.update("DELETE FROM channels WHERE code = 'test-toggle'");
	}

	@Test
	void editAloneCanRenameButNotTurnOnOrOff() throws Exception {
		keys("categories.view", "categories.edit", "channels.view", "channels.edit");
		Client client = loggedIn("manager@example.com");
		String category = "/api/config/categories/" + this.categoryId;
		String channel = "/api/config/channels/" + this.channelId;
		assertError(client.post(category + "/deactivate", "{}"), 403, "missing_permission");
		assertError(client.post(channel + "/deactivate", "{}"), 403, "missing_permission");
		// Through the PUT too: a changed "active" needs the key; the same value (or none) does not.
		assertError(client.put(category, "{\"name\":\"Test toggle\",\"active\":false}"), 403, "missing_permission");
		assertError(client.put(channel, "{\"name\":\"Test toggle\",\"code\":\"test-toggle\",\"active\":false}"), 403,
				"missing_permission");
		assertThat(client.put(category, "{\"name\":\"Test toggle\",\"description\":\"x\",\"active\":true}").statusCode())
			.isEqualTo(200);
		assertThat(client.put(channel, "{\"name\":\"Test toggle\",\"code\":\"test-toggle\"}").statusCode())
			.isEqualTo(200);
		assertThat(this.jdbc.queryForObject("SELECT active FROM categories WHERE id = ?", Boolean.class,
				this.categoryId)).isTrue();
	}

	@Test
	void theDeleteKeyTurnsOnAndOff() throws Exception {
		keys("categories.view", "categories.delete", "channels.view", "channels.delete");
		Client client = loggedIn("manager@example.com");
		String category = "/api/config/categories/" + this.categoryId;
		String channel = "/api/config/channels/" + this.channelId;
		assertThat(ok(client.post(category + "/deactivate", "{}")).get("active").asBoolean()).isFalse();
		assertThat(ok(client.post(category + "/activate", "{}")).get("active").asBoolean()).isTrue();
		assertThat(ok(client.post(channel + "/deactivate", "{}")).get("active").asBoolean()).isFalse();
		assertThat(ok(client.post(channel + "/activate", "{}")).get("active").asBoolean()).isTrue();
		// The catalogue labels these keys "Turn on/off".
		JsonNode catalogue = ok(loggedIn("owner@example.com").get("/api/permissions/catalogue"));
		assertThat(catalogue.toString()).contains("{\"key\":\"categories.delete\",\"label\":\"Turn on/off\"}",
				"{\"key\":\"channels.delete\",\"label\":\"Turn on/off\"}");
	}

	private void keys(String... keys) throws Exception {
		HttpResponse<String> saved = loggedIn("owner@example.com").put("/api/users/" + this.manager.getId()
				+ "/permissions", "{\"permissions\":" + JSON.writeValueAsString(keys) + "}");
		assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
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
