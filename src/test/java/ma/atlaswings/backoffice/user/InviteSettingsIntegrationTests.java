package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** The 2 OWNER-only settings of an invite: twoFactorRequired and passwordResetAllowed. */
class InviteSettingsIntegrationTests extends IntegrationTestBase {

	private static final String INVITE = "/api/users/invitations";

	@Test
	void defaultsWhenLeftOut() throws Exception {
		user("owner@example.com", Role.OWNER);
		HttpResponse<String> invited = loggedIn("owner@example.com").post(INVITE,
				InvitationIntegrationTests.invite("karim@example.com", "MANAGER", null));

		assertThat(invited.statusCode()).isEqualTo(201);
		assertThat(invited.body()).contains("\"twoFactorRequired\":false").contains("\"passwordResetAllowed\":true");
	}

	@Test
	void ownerSetsThemShownOnTheRowLoggedAndAppliedOnAccept() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> invited = client.post(INVITE, withSettings(
				InvitationIntegrationTests.invite("karim@example.com", "MANAGER", null), "true", "false"));

		assertThat(invited.statusCode()).isEqualTo(201);
		assertThat(invited.body()).contains("\"status\":\"INVITED\"")
			.contains("\"twoFactorRequired\":true")
			.contains("\"passwordResetAllowed\":false");
		User karim = this.users.findByEmail("karim@example.com").orElseThrow();
		assertThat(client.get("/api/users?status=INVITED").body()).contains("\"twoFactorRequired\":true")
			.contains("\"passwordResetAllowed\":false");
		assertThat(client.get("/api/users/" + karim.getId() + "/details").body())
			.contains("\"required\":true")
			.contains("\"passwordResetAllowed\":false");
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value::text FROM audit_log WHERE action = 'USER_INVITED' AND target_id = ?""",
				String.class, karim.getId().toString()))
			.contains("\"twoFactorRequired\": true")
			.contains("\"passwordResetAllowed\": false");
		assertThat(this.jdbc.queryForObject(
				"SELECT actor_id FROM audit_log WHERE action = 'USER_INVITED' AND target_id = ?", UUID.class,
				karim.getId().toString()))
			.isEqualTo(owner.getId());

		// Accepting the invite: two-factor must be set up before the account can be used.
		HttpResponse<String> accepted = client().post("/api/auth/accept-invite",
				json("token", inviteTokenFromLastMailTo("karim@example.com"), "password", "sahara-dunes-at-night"));
		assertThat(accepted.statusCode()).isEqualTo(200);
		assertThat(accepted.body()).isEqualTo("{\"status\":\"2fa_setup_required\"}");

		// And "forgot password" sends nothing to this account (and says so).
		this.mails.clear();
		assertThat(client().post("/api/auth/forgot-password", json("email", "karim@example.com")).statusCode())
			.isEqualTo(403);
		assertThat(this.mails.to("karim@example.com")).isEmpty();
	}

	@Test
	void managerMayOnlySendTheDefaults() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client manager = loggedIn("manager@example.com");

		String driver = InvitationIntegrationTests.invite("d1@example.com", "FLEET", "DRIVER");
		assertThat(manager.post(INVITE, withSettings(driver, "true", "true")).statusCode()).isEqualTo(403);
		assertThat(manager.post(INVITE, withSettings(driver, "false", "false")).statusCode()).isEqualTo(403);
		assertThat(this.users.findByEmail("d1@example.com")).isEmpty();

		HttpResponse<String> defaults = manager.post(INVITE, withSettings(driver, "false", "true"));
		assertThat(defaults.statusCode()).isEqualTo(201);
		assertThat(defaults.body()).contains("\"twoFactorRequired\":false").contains("\"passwordResetAllowed\":true");
	}

	@Test
	void wrongTypesAreRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		assertThat(client.post(INVITE, withSettings(InvitationIntegrationTests.invite("x@example.com", "MANAGER", null),
				"\"yes\"", "true")).statusCode()).isEqualTo(400);
	}

	private static String withSettings(String inviteJson, String twoFactorRequired, String passwordResetAllowed) {
		return inviteJson.substring(0, inviteJson.length() - 1) + ",\"twoFactorRequired\":" + twoFactorRequired
				+ ",\"passwordResetAllowed\":" + passwordResetAllowed + "}";
	}

}
