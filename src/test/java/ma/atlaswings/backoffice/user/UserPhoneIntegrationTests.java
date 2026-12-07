package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** Optional phone number, set on invite. */
class UserPhoneIntegrationTests extends IntegrationTestBase {

	private static final String INVITE = "/api/users/invitations";

	@Test
	void inviteWithPhoneIsNormalisedShownAndLogged() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");

		HttpResponse<String> invited = owner.post(INVITE,
				withPhone(InvitationIntegrationTests.invite("d1@example.com", "FLEET", "DRIVER"), "\"+212 6 12-34-56-78\""));

		assertThat(invited.statusCode()).isEqualTo(201);
		assertThat(invited.body()).contains("\"phone\":\"+212612345678\"");
		User driver = this.users.findByEmail("d1@example.com").orElseThrow();
		assertThat(owner.get("/api/users").body()).contains("\"phone\":\"+212612345678\"");
		assertThat(owner.get("/api/users/" + driver.getId() + "/details").body())
			.contains("\"phone\":\"+212612345678\"");
		// Owner decision: the Users page is OWNER only.
		assertThat(loggedIn("manager@example.com").get("/api/users/" + driver.getId()).statusCode()).isEqualTo(403);
		assertThat(this.jdbc.queryForObject(
				"SELECT new_value::text FROM audit_log WHERE action = 'USER_INVITED' AND target_id = ?", String.class,
				driver.getId().toString()))
			.contains("\"phone\": \"+212612345678\"");

		// The invited user sees it in /me after accepting.
		Client karim = client();
		HttpResponse<String> accepted = karim.post("/api/auth/accept-invite",
				json("token", inviteTokenFromLastMailTo("d1@example.com"), "password", "sahara-dunes-at-night"));
		assertThat(accepted.statusCode()).isEqualTo(200);
		assertThat(accepted.body()).contains("\"phone\":\"+212612345678\"");
		assertThat(karim.get("/api/me").body()).contains("\"phone\":\"+212612345678\"");
		assertThat(karim.get("/api/auth/me").body()).contains("\"phone\":\"+212612345678\"");
	}

	@Test
	void noPhoneIsNull() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		assertThat(owner.post(INVITE, InvitationIntegrationTests.invite("a@example.com", "MANAGER", null)).body())
			.contains("\"phone\":null");
		assertThat(owner.post(INVITE, withPhone(InvitationIntegrationTests.invite("b@example.com", "MANAGER", null),
				"\"  \"")).body()).contains("\"phone\":null");
		assertThat(owner.get("/api/auth/me").body()).contains("\"phone\":null");
	}

	@Test
	void badPhoneIs400AndNothingIsCreated() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		for (String bad : new String[] { "\"1234567\"", "\"+1234567890123456\"", "\"06 12 ab 34 56\"" }) {
			HttpResponse<String> response = owner.post(INVITE,
					withPhone(InvitationIntegrationTests.invite("c@example.com", "MANAGER", null), bad));
			assertThat(response.statusCode()).as(bad).isEqualTo(400);
			assertThat(response.body()).as(bad).contains("\"error\":\"invalid_phone\"");
		}
		assertThat(this.users.findByEmail("c@example.com")).isEmpty();
	}

	private static String withPhone(String inviteJson, String phoneJson) {
		return inviteJson.substring(0, inviteJson.length() - 1) + ",\"phone\":" + phoneJson + "}";
	}

}
