package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** Table settings per user and table: GET/PUT/DELETE /api/me/table-prefs/{tableId}. */
class TablePrefsIntegrationTests extends IntegrationTestBase {

	private static final String PATH = "/api/me/table-prefs/action-log";

	private static final String EMPTY = "{\"version\":1,\"order\":[],\"hidden\":[]}";

	private static final String SAVED = "{\"version\":1,\"order\":[\"when\",\"who\",\"ip\",\"what\"],\"hidden\":[\"ip\"]}";

	@Test
	void nothingSavedGivesEmptyLists() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> response = client.get(PATH);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(EMPTY);
	}

	@Test
	void saveIsKeptPerTableAndFollowsTheUserToOtherDevices() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client laptop = loggedIn("owner@example.com");

		HttpResponse<String> saved = laptop.put(PATH, SAVED);

		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).isEqualTo(SAVED);
		assertThat(loggedIn("owner@example.com").get(PATH).body()).isEqualTo(SAVED);
		assertThat(laptop.get("/api/me/table-prefs/bookings").body()).isEqualTo(EMPTY);
		// A second PUT replaces everything.
		String other = "{\"version\":1,\"order\":[\"what\"],\"hidden\":[]}";
		assertThat(laptop.put(PATH, other).body()).isEqualTo(other);
		assertThat(laptop.get(PATH).body()).isEqualTo(other);
		// Noise: not in the action log.
		assertThat(events(owner)).containsOnly("LOGIN_SUCCESS");
	}

	@Test
	void fleetUsersCanSaveTheirOwnToo() throws Exception {
		user("driver@example.com", Role.FLEET);
		Client client = loggedIn("driver@example.com");

		assertThat(client.put("/api/me/table-prefs/trips", SAVED).statusCode()).isEqualTo(200);
		assertThat(client.get("/api/me/table-prefs/trips").body()).isEqualTo(SAVED);
	}

	@Test
	void deleteAndEmptyListsResetTheTable() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		client.put(PATH, SAVED);
		assertThat(client.delete(PATH).statusCode()).isEqualTo(204);
		assertThat(client.get(PATH).body()).isEqualTo(EMPTY);
		assertThat(client.delete(PATH).statusCode()).isEqualTo(204);

		client.put(PATH, SAVED);
		assertThat(client.put(PATH, EMPTY).body()).isEqualTo(EMPTY);
		assertThat(client.get(PATH).body()).isEqualTo(EMPTY);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM user_table_prefs", Integer.class)).isZero();
	}

	@Test
	void badBodiesAreRefusedAndNothingIsSaved() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[\"When\"],\"hidden\":[]}",
				"order: every column id must be 1 to 40 of a-z, 0-9 and -");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[],\"hidden\":[\"a b\"]}", "hidden: every column id");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[\"\"],\"hidden\":[]}", "order: every column id");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[\"" + "a".repeat(41) + "\"],\"hidden\":[]}",
				"order: every column id");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[1],\"hidden\":[]}", "order: every column id");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[\"who\",\"who\"],\"hidden\":[]}",
				"order: column \\\"who\\\" is listed twice");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":" + columns(31) + ",\"hidden\":[]}",
				"order: at most 30 columns");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":\"who\",\"hidden\":[]}",
				"order: must be a list of column ids");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[]}", "hidden: must be a list of column ids");
		assertBadRequest(client, PATH, "{\"version\":2,\"order\":[],\"hidden\":[]}", "version: must be 1");
		assertBadRequest(client, PATH, "{\"order\":[],\"hidden\":[]}", "version: must be 1");
		assertBadRequest(client, PATH, "{\"version\":1,\"order\":[],\"hidden\":[],\"widths\":{}}",
				"widths: unknown setting");
		assertBadRequest(client, PATH, "[]", "body: must be a JSON object");
		assertThat(client.put(PATH, "{not json").statusCode()).isEqualTo(400);
		assertThat(client.put(PATH, "{\"version\":1,\"order\":" + columns(30) + ",\"hidden\":" + columns(30) + "}")
			.statusCode()).isEqualTo(200);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM user_table_prefs", Integer.class)).isOne();
	}

	@Test
	void badTableIdsAreRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		for (String tableId : new String[] { "Action-Log", "action_log", "a".repeat(41), "act%20log" }) {
			String path = "/api/me/table-prefs/" + tableId;
			assertBadRequest(client, path, SAVED, "tableId: must be 1 to 40 of a-z, 0-9 and -");
			assertThat(client.get(path).statusCode()).as(tableId).isEqualTo(400);
			assertThat(client.delete(path).statusCode()).as(tableId).isEqualTo(400);
		}
		assertThat(client.put("/api/me/table-prefs/" + "a".repeat(40), SAVED).statusCode()).isEqualTo(200);
	}

	@Test
	void atMost50TablesPerUser() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		for (int i = 1; i <= 50; i++) {
			assertThat(client.put("/api/me/table-prefs/table-" + i, SAVED).statusCode()).isEqualTo(200);
		}

		HttpResponse<String> tooMany = client.put("/api/me/table-prefs/table-51", SAVED);
		assertThat(tooMany.statusCode()).isEqualTo(400);
		assertThat(tooMany.body()).contains("\"error\":\"too_many_tables\"");
		// Changing a saved table is still fine.
		assertThat(client.put("/api/me/table-prefs/table-50", EMPTY).statusCode()).isEqualTo(200);
		assertThat(client.put("/api/me/table-prefs/table-51", SAVED).statusCode()).isEqualTo(200);
	}

	@Test
	void anotherUserCannotReadOrChangeThem() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client ownerClient = loggedIn("owner@example.com");
		Client manager = loggedIn("manager@example.com");
		ownerClient.put(PATH, SAVED);

		assertThat(manager.get(PATH).body()).isEqualTo(EMPTY);
		assertThat(manager.put(PATH, "{\"version\":1,\"order\":[\"what\"],\"hidden\":[]}").statusCode())
			.isEqualTo(200);
		assertThat(manager.delete(PATH).statusCode()).isEqualTo(204);
		assertThat(manager.get("/api/users/" + owner.getId() + "/table-prefs/action-log").statusCode())
			.isGreaterThanOrEqualTo(400);

		assertThat(ownerClient.get(PATH).body()).isEqualTo(SAVED);
	}

	@Test
	void notLoggedInGets401() throws Exception {
		Client client = client();

		HttpResponse<String> get = client.get(PATH);
		assertThat(get.statusCode()).isEqualTo(401);
		assertThat(get.body()).contains("\"error\":\"unauthorized\"");
		assertThat(client.put(PATH, SAVED).statusCode()).isEqualTo(401);
		assertThat(client.delete(PATH).statusCode()).isEqualTo(401);
	}

	@Test
	void saveWithoutCsrfTokenIsRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		assertThat(client.putWithoutCsrf(PATH, SAVED).statusCode()).isEqualTo(403);
		assertThat(client.get(PATH).body()).isEqualTo(EMPTY);
	}

	private static String columns(int count) {
		StringBuilder json = new StringBuilder("[");
		for (int i = 0; i < count; i++) {
			json.append((i > 0) ? "," : "").append("\"col-").append(i).append('"');
		}
		return json.append(']').toString();
	}

	private void assertBadRequest(Client client, String path, String body, String reason) throws Exception {
		HttpResponse<String> response = client.put(path, body);
		assertThat(response.statusCode()).as(body).isEqualTo(400);
		assertThat(response.body()).as(body).contains("\"error\":\"invalid_table_prefs\"").contains(reason);
	}

}
