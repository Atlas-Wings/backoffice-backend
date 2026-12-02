package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GET /api/me/sessions and DELETE /api/me/sessions/{id}. */
class MySessionsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void listsMySignedInSessionsWithoutSecrets() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("other@example.com", Role.MANAGER);
		Client phone = client().header("X-Forwarded-For", "203.0.113.5");
		phone.login("owner@example.com", PASSWORD);
		Client laptop = client().header("X-Forwarded-For", "198.51.100.7");
		laptop.login("owner@example.com", PASSWORD);
		loggedIn("other@example.com");

		HttpResponse<String> response = phone.get("/api/me/sessions");

		assertThat(response.statusCode()).isEqualTo(200);
		JsonNode list = JSON.readTree(response.body());
		assertThat(list.size()).isEqualTo(2);
		assertThat(list.get(0).get("current").asBoolean()).isTrue();
		assertThat(list.get(0).get("ip").asString()).isEqualTo("203.0.113.5");
		assertThat(list.get(0).get("userAgent").asString()).isEqualTo("test-browser");
		assertThat(list.get(0).get("createdAt").isNull()).isFalse();
		assertThat(list.get(0).get("lastSeenAt").isNull()).isFalse();
		assertThat(list.get(1).get("current").asBoolean()).isFalse();
		assertThat(list.get(1).get("ip").asString()).isEqualTo("198.51.100.7");
		assertThat(list.get(0).get("id").asString()).isNotEqualTo(list.get(1).get("id").asString());
		// Never the session cookie, encoded or not.
		for (Client client : new Client[] { phone, laptop }) {
			String cookie = client.cookie("SESSION");
			String sessionId = new String(Base64.getDecoder().decode(cookie), StandardCharsets.UTF_8);
			assertThat(response.body()).doesNotContain(cookie).doesNotContain(sessionId);
		}
	}

	@Test
	void signOutAnotherSession() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client phone = loggedIn("owner@example.com");
		Client laptop = loggedIn("owner@example.com");
		String laptopId = idOf(laptop, true);

		assertThat(phone.delete("/api/me/sessions/" + laptopId).statusCode()).isEqualTo(204);

		assertThat(laptop.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(phone.get("/api/me/sessions").body()).size()).isEqualTo(1);
		assertThat(events(owner)).contains("SESSION_REVOKED");
		assertThat(this.jdbc.queryForObject(
				"SELECT new_value::text FROM audit_log WHERE action = 'SESSION_REVOKED' AND actor_id = ?", String.class,
				owner.getId()))
			.contains("\"sessionId\": \"" + laptopId + "\"");
	}

	@Test
	void cannotSignOutTheCurrentOneAnUnknownOneOrSomeoneElses() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("other@example.com", Role.MANAGER);
		Client phone = loggedIn("owner@example.com");
		Client other = loggedIn("other@example.com");

		HttpResponse<String> current = phone.delete("/api/me/sessions/" + idOf(phone, true));
		assertThat(current.statusCode()).isEqualTo(409);
		assertThat(current.body()).contains("\"error\":\"current_session\"");
		assertThat(phone.delete("/api/me/sessions/no-such-session").statusCode()).isEqualTo(404);
		assertThat(phone.delete("/api/me/sessions/" + idOf(other, true)).statusCode()).isEqualTo(404);
		assertThat(other.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(200);
	}

	@Test
	void sessionsFromBeforeThisFeatureGetAnId() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client phone = loggedIn("owner@example.com");
		Client old = loggedIn("owner@example.com");
		this.jdbc.update("DELETE FROM spring_session_attributes WHERE attribute_name LIKE 'backoffice.session%'");

		JsonNode list = JSON.readTree(phone.get("/api/me/sessions").body());

		assertThat(list.size()).isEqualTo(2);
		String oldId = list.get(1).get("id").asString();
		assertThat(oldId).isNotBlank();
		assertThat(list.get(1).get("ip").isNull()).isTrue();
		assertThat(JSON.readTree(phone.get("/api/me/sessions").body()).get(1).get("id").asString()).isEqualTo(oldId);
		assertThat(phone.delete("/api/me/sessions/" + oldId).statusCode()).isEqualTo(204);
		assertThat(old.get("/api/auth/me").statusCode()).isEqualTo(401);
	}

	@Test
	void parallelListCallsOnOldSessionsAllWorkAndAgree() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client phone = loggedIn("owner@example.com");
		loggedIn("owner@example.com");
		loggedIn("owner@example.com");
		this.jdbc.update("DELETE FROM spring_session_attributes WHERE attribute_name LIKE 'backoffice.session%'");

		List<CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			calls.add(CompletableFuture.supplyAsync(() -> {
				try {
					return phone.get("/api/me/sessions");
				}
				catch (Exception ex) {
					throw new IllegalStateException(ex);
				}
			}));
		}
		Set<String> answers = new HashSet<>();
		for (CompletableFuture<HttpResponse<String>> call : calls) {
			HttpResponse<String> response = call.get(30, TimeUnit.SECONDS);
			assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
			List<String> ids = new ArrayList<>();
			JSON.readTree(response.body()).forEach((session) -> ids.add(session.get("id").asString()));
			assertThat(ids).hasSize(3).doesNotHaveDuplicates();
			ids.sort(null);
			answers.add(String.join(",", ids));
		}
		assertThat(answers).hasSize(1);
	}

	@Test
	void signOutAllOtherSessionsInOneCall() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User other = user("other@example.com", Role.MANAGER);
		Client phone = loggedIn("owner@example.com");
		Client laptop = loggedIn("owner@example.com");
		Client tablet = loggedIn("owner@example.com");
		Client otherUser = loggedIn("other@example.com");

		HttpResponse<String> response = phone.post("/api/me/sessions/sign-out-others", null);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo("{\"signedOut\":2}");
		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(laptop.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(tablet.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(otherUser.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(sessionCount(owner)).isOne();
		assertThat(sessionCount(other)).isOne();
		assertThat(this.jdbc.queryForList(
				"SELECT new_value::text FROM audit_log WHERE action = 'LOGOUT_OTHERS' AND actor_id = ?", String.class,
				owner.getId()))
			.containsExactly("{\"count\": 2}");

		// Again: nothing left to sign out.
		assertThat(phone.post("/api/me/sessions/sign-out-others", null).body()).isEqualTo("{\"signedOut\":0}");
		assertThat(client().post("/api/me/sessions/sign-out-others", null).statusCode()).isEqualTo(401);
		assertThat(phone.postWithoutCsrf("/api/me/sessions/sign-out-others", null).statusCode()).isEqualTo(403);
	}

	@Test
	void logOutEverywhereStillWorks() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client phone = loggedIn("owner@example.com");
		Client laptop = loggedIn("owner@example.com");

		assertThat(phone.post("/api/auth/logout-all", null).statusCode()).isEqualTo(204);

		assertThat(laptop.get("/api/me/sessions").statusCode()).isEqualTo(401);
		assertThat(sessionCount(owner)).isZero();
	}

	@Test
	void notLoggedInGets401() throws Exception {
		assertThat(client().get("/api/me/sessions").statusCode()).isEqualTo(401);
		assertThat(client().delete("/api/me/sessions/x").statusCode()).isEqualTo(401);
	}

	/** The public id of this client's session (as seen by itself). */
	private static String idOf(Client client, boolean current) throws Exception {
		for (JsonNode session : JSON.readTree(client.get("/api/me/sessions").body())) {
			if (session.get("current").asBoolean() == current) {
				return session.get("id").asString();
			}
		}
		throw new AssertionError("No current session");
	}

}
