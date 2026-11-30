package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;

/** ACC-01 / ACC-02: login, current user, logout, logout from all devices, CSRF. */
class AuthFlowIntegrationTests extends IntegrationTestBase {

	@Test
	void validLoginWorks() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = client();

		HttpResponse<String> login = client.login("Owner@Example.com ", PASSWORD);

		assertThat(login.statusCode()).isEqualTo(200);
		assertThat(login.body()).contains("\"id\":\"" + owner.getId() + "\"")
			.contains("\"email\":\"owner@example.com\"")
			.contains("\"role\":\"OWNER\"");
		HttpResponse<String> me = client.get("/api/auth/me");
		assertThat(me.statusCode()).isEqualTo(200);
		assertThat(me.body()).contains("\"email\":\"owner@example.com\"").contains("\"role\":\"OWNER\"");
		assertThat(events(owner)).containsExactly("LOGIN_SUCCESS");
	}

	@Test
	void sessionCookieIsHttpOnlyAndSameSiteLax() throws Exception {
		user("owner@example.com", Role.OWNER);

		HttpResponse<String> login = client().login("owner@example.com", PASSWORD);

		List<String> setCookies = login.headers().allValues("Set-Cookie");
		assertThat(setCookies).anySatisfy((cookie) -> assertThat(cookie).startsWith("SESSION=")
			.contains("HttpOnly")
			.contains("SameSite=Lax")
			.contains("Path=/"));
		assertThat(setCookies).anySatisfy((cookie) -> assertThat(cookie).startsWith("XSRF-TOKEN=")
			.doesNotContain("HttpOnly"));
	}

	@Test
	void wrongPasswordIsRejected() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = client();

		HttpResponse<String> login = client.login("owner@example.com", "wrong-password-123");

		assertThat(login.statusCode()).isEqualTo(401);
		assertThat(login.body()).contains("\"error\":\"invalid_credentials\"");
		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(events(owner)).containsExactly("LOGIN_FAILED");
	}

	@Test
	void unknownEmailGetsTheSameAnswerAsWrongPassword() throws Exception {
		user("owner@example.com", Role.OWNER);

		HttpResponse<String> unknown = client().login("nobody@example.com", PASSWORD);
		HttpResponse<String> wrong = client().login("owner@example.com", "wrong-password-123");

		assertThat(unknown.statusCode()).isEqualTo(wrong.statusCode()).isEqualTo(401);
		assertThat(unknown.body()).isEqualTo(wrong.body());
	}

	@Test
	void disabledUserCannotLogIn() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		this.jdbc.update("UPDATE users SET enabled = false WHERE id = ?", owner.getId());

		assertThat(client().login("owner@example.com", PASSWORD).statusCode()).isEqualTo(401);
	}

	@Test
	void notLoggedInCannotOpenProtectedEndpoints() throws Exception {
		Client client = client();

		HttpResponse<String> me = client.get("/api/auth/me");
		assertThat(me.statusCode()).isEqualTo(401);
		assertThat(me.body()).contains("\"error\":\"unauthorized\"");
		assertThat(client.get("/api/anything").statusCode()).isEqualTo(401);
		assertThat(client.post("/api/auth/logout-all", null).statusCode()).isEqualTo(401);
	}

	@Test
	void logoutEndsOnlyThisSession() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client phone = loggedIn("owner@example.com");
		Client laptop = loggedIn("owner@example.com");

		assertThat(phone.post("/api/auth/logout", null).statusCode()).isEqualTo(204);

		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(phone.get("/api/anything").statusCode()).isEqualTo(401);
		assertThat(laptop.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(sessionCount(owner)).isEqualTo(1);
		assertThat(events(owner)).contains("LOGOUT");
	}

	@Test
	void logoutWorksWhenNotLoggedIn() throws Exception {
		assertThat(client().post("/api/auth/logout", null).statusCode()).isEqualTo(204);
	}

	@Test
	void logoutAllEndsEverySession() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User other = user("other@example.com", Role.MANAGER);
		Client phone = loggedIn("owner@example.com");
		Client laptop = loggedIn("owner@example.com");
		Client otherUser = loggedIn("other@example.com");

		assertThat(phone.post("/api/auth/logout-all", null).statusCode()).isEqualTo(204);

		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(laptop.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(owner)).isZero();
		assertThat(otherUser.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(sessionCount(other)).isEqualTo(1);
		assertThat(events(owner)).contains("LOGOUT_ALL");
	}

	@Test
	void postWithoutCsrfTokenIsRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = client();

		HttpResponse<String> login = client.postWithoutCsrf("/api/auth/login",
				json("email", "owner@example.com", "password", PASSWORD));

		assertThat(login.statusCode()).isEqualTo(403);
		assertThat(login.body()).contains("\"error\":\"csrf_invalid\"");
	}

	@Test
	void loginRotatesTheSessionId() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String before = client.cookie("SESSION");

		client.login("owner@example.com", PASSWORD);

		assertThat(client.cookie("SESSION")).isNotNull().isNotEqualTo(before);
	}

	@Test
	void loginEventsKeepIpAndBrowser() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);

		loggedIn("owner@example.com");

		assertThat(this.jdbc.queryForMap("SELECT client_ip, peer_ip, user_agent FROM audit_log WHERE actor_id = ?",
				owner.getId()))
			.containsEntry("user_agent", "test-browser")
			.containsEntry("client_ip", "127.0.0.1")
			.containsEntry("peer_ip", "127.0.0.1");
	}

}
