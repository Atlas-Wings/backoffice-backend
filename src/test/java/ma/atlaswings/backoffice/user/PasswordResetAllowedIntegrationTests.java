package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** Per-user "forgot password allowed" flag, set by the OWNER. */
class PasswordResetAllowedIntegrationTests extends IntegrationTestBase {

	private static final String FORGOT = "/api/auth/forgot-password";

	@Test
	void onByDefaultAndShownInListAndDetails() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");

		assertThat(owner.get("/api/users").body()).contains("\"passwordResetAllowed\":true");
		assertThat(owner.get("/api/users/" + driver.getId() + "/details").body())
			.contains("\"passwordResetAllowed\":true");
	}

	@Test
	void whenOffForgotPasswordSendsNothingButAnswersTheSame() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> off = client.put("/api/users/" + driver.getId() + "/password-reset", "{\"allowed\":false}");
		assertThat(off.statusCode()).isEqualTo(200);
		assertThat(off.body()).contains("\"passwordResetAllowed\":false");
		assertThat(client.get("/api/users/" + driver.getId() + "/details").body())
			.contains("\"passwordResetAllowed\":false");

		HttpResponse<String> blocked = client().post(FORGOT, json("email", "driver@example.com"));
		HttpResponse<String> unknown = client().post(FORGOT, json("email", "nobody@example.com"));
		// Owner decision: the user is told clearly (this shows that the account exists).
		assertThat(blocked.statusCode()).isEqualTo(403);
		assertThat(blocked.body()).contains("\"error\":\"password_reset_disabled\"");
		// Unknown emails keep the neutral answer.
		assertThat(unknown.statusCode()).isEqualTo(202);
		assertThat(events(driver)).contains("PASSWORD_RESET_BLOCKED").doesNotContain("PASSWORD_RESET_REQUESTED");
		assertThat(this.mails.to("driver@example.com")).isEmpty();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens", Integer.class)).isZero();

		assertThat(this.jdbc.queryForList("""
				SELECT actor_id::text || ' ' || old_value::text || ' ' || new_value::text FROM audit_log
				WHERE action = 'PASSWORD_RESET_ALLOWED_CHANGED' AND target_id = ?""", String.class,
				driver.getId().toString()))
			.containsExactly(owner.getId() + " {\"allowed\": true} {\"allowed\": false}");

		// Back on: the email is sent again.
		client.put("/api/users/" + driver.getId() + "/password-reset", "{\"allowed\":true}");
		assertThat(client().post(FORGOT, json("email", "driver@example.com")).statusCode()).isEqualTo(202);
		assertThat(this.mails.to("driver@example.com")).hasSize(1);
	}

	@Test
	void ownerOnlyAndNotOnYourOwnAccount() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		Client manager = loggedIn("manager@example.com");
		Client ownerClient = loggedIn("owner@example.com");

		assertThat(manager.put("/api/users/" + driver.getId() + "/password-reset", "{\"allowed\":false}")
			.statusCode()).isEqualTo(403);
		assertThat(loggedIn("driver@example.com").put("/api/users/" + driver.getId() + "/password-reset",
				"{\"allowed\":false}").statusCode()).isEqualTo(403);
		assertThat(ownerClient.put("/api/users/" + owner.getId() + "/password-reset", "{\"allowed\":false}")
			.statusCode()).isEqualTo(403);
		assertThat(ownerClient.put("/api/users/" + driver.getId() + "/password-reset", "{}").statusCode())
			.isEqualTo(400);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM users WHERE password_reset_allowed = false",
				Integer.class)).isZero();
		// The action log is never cleaned between tests: only count rows about these users.
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log
				WHERE action = 'PASSWORD_RESET_ALLOWED_CHANGED' AND target_id IN (?, ?)""", Integer.class,
				driver.getId().toString(), owner.getId().toString()))
			.isZero();
	}

}
