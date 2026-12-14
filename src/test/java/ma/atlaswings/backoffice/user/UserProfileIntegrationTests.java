package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Batch 7: the OWNER edits a user's name and email (PUT /api/users/{id}/profile). */
class UserProfileIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void theOwnerChangesANameAndAnEmail() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		Client driverClient = loggedIn("driver@example.com");
		assertThat(driverClient.get("/api/auth/me").statusCode()).isEqualTo(200);

		// The name only: the driver stays logged in.
		JsonNode renamed = ok(owner.put("/api/users/" + driver.getId() + "/profile",
				"{\"displayName\":\"  Karim   Driver \"}"));
		assertThat(renamed.get("displayName").asString()).isEqualTo("Karim Driver");
		assertThat(renamed.get("email").asString()).isEqualTo("driver@example.com");
		assertThat(driverClient.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(this.mails.count()).isZero();

		// The email: lower-cased, the driver is signed out, notices to the old and new address.
		JsonNode moved = ok(owner.put("/api/users/" + driver.getId() + "/profile",
				"{\"email\":\" Karim@Example.com \"}"));
		assertThat(moved.get("email").asString()).isEqualTo("karim@example.com");
		assertThat(driverClient.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(this.mails.to("driver@example.com")).hasSize(1);
		assertThat(this.mails.to("karim@example.com")).hasSize(1);
		assertThat(this.mails.to("karim@example.com").get(0).subject()).contains("login email changed");
		assertThat(client().login("karim@example.com", PASSWORD).statusCode()).isEqualTo(200);
		assertThat(client().login("driver@example.com", PASSWORD).statusCode()).isNotEqualTo(200);

		// The action log: old -> new of the changed fields only.
		assertThat(this.jdbc.queryForList("""
				SELECT old_value::text || ' -> ' || new_value::text FROM audit_log
				WHERE action = 'USER_PROFILE_CHANGED' AND target_id = ? ORDER BY id""", String.class,
				driver.getId().toString()))
			.containsExactly("{\"displayName\": \"driver\"} -> {\"displayName\": \"Karim Driver\"}",
					"{\"email\": \"driver@example.com\"} -> {\"email\": \"karim@example.com\"}");

		// Same values: nothing changes, no log.
		ok(owner.put("/api/users/" + driver.getId() + "/profile",
				"{\"displayName\":\"Karim Driver\",\"email\":\"karim@example.com\"}"));
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'USER_PROFILE_CHANGED'", Integer.class)).isEqualTo(2);
	}

	@Test
	void badValuesAndTakenEmails() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		String path = "/api/users/" + manager.getId() + "/profile";
		HttpResponse<String> bad = owner.put(path, "{\"displayName\":\"" + "x".repeat(81) + "\",\"email\":\"nope\"}");
		assertError(bad, 400, "invalid_profile");
		assertThat(bad.body()).contains("displayName: 1 to 80 characters", "email: a valid email address");
		assertThat(owner.put(path, "{}").body()).contains("body: give displayName and/or email");
		assertError(owner.put(path, "{\"email\":\"OWNER@example.com\"}"), 409, "email_taken");
		assertError(owner.put("/api/users/" + java.util.UUID.randomUUID() + "/profile", "{\"displayName\":\"X\"}"), 404,
				"user_not_found");
	}

	@Test
	void onlyTheOwner() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		Client client = loggedIn("manager@example.com");
		assertThat(client.put("/api/users/" + driver.getId() + "/profile", "{\"displayName\":\"X\"}").statusCode())
			.isEqualTo(403);
		assertThat(client.put("/api/users/" + manager.getId() + "/profile", "{\"displayName\":\"X\"}").statusCode())
			.isEqualTo(403);
		assertThat(loggedIn("driver@example.com").put("/api/users/" + driver.getId() + "/profile",
				"{\"displayName\":\"X\"}").statusCode()).isEqualTo(403);
	}

	@Test
	void aPendingInviteLinkStopsWorkingWhenTheEmailChanges() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		JsonNode invited = created(owner.post("/api/users/invitations",
				"{\"email\":\"new@example.com\",\"displayName\":\"New\",\"role\":\"FLEET\",\"fleetType\":\"DRIVER\"}"));
		String body = this.mails.to("new@example.com").get(0).text();
		String token = body.substring(body.indexOf("token=") + 6).split("\\s")[0];
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM invitation_tokens", Integer.class)).isEqualTo(1);
		ok(owner.put("/api/users/" + invited.get("id").asString() + "/profile", "{\"email\":\"other@example.com\"}"));
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM invitation_tokens", Integer.class)).isZero();
		assertThat(token).isNotBlank();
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
