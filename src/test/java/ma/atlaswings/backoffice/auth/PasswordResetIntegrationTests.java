package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;

/** ACC-04 / ACC-06: forgot password, reset link, password rules. */
class PasswordResetIntegrationTests extends IntegrationTestBase {

	private static final String NEW_PASSWORD = "a-brand-new-secret-42";

	@Test
	void forgotPasswordEmailsAOneHourLink() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);

		HttpResponse<String> response = client().post("/api/auth/forgot-password", json("email", "OWNER@example.com"));

		assertThat(response.statusCode()).isEqualTo(202);
		MailMessage mail = this.mails.to("owner@example.com").get(0);
		assertThat(mail.subject()).isEqualTo("Reset your Atlas Wings password");
		assertThat(mail.text()).contains("http://localhost:3000/reset-password?token=").contains("1 hour");
		assertThat(this.jdbc.queryForObject("SELECT token_hash FROM password_reset_tokens", String.class))
			.hasSize(64)
			.isNotEqualTo(tokenFromLastMailTo("owner@example.com"));
		assertThat(events(owner)).containsExactly("PASSWORD_RESET_REQUESTED");
	}

	@Test
	void forgotPasswordForUnknownEmailIs202AndSendsNothing() throws Exception {
		HttpResponse<String> response = client().post("/api/auth/forgot-password", json("email", "nobody@example.com"));

		assertThat(response.statusCode()).isEqualTo(202);
		assertThat(this.mails.count()).isZero();
	}

	@Test
	void resetLinkWorksOnce() throws Exception {
		user("owner@example.com", Role.OWNER);
		client().post("/api/auth/forgot-password", json("email", "owner@example.com"));
		String token = tokenFromLastMailTo("owner@example.com");

		HttpResponse<String> reset = client().post("/api/auth/reset-password",
				json("token", token, "newPassword", NEW_PASSWORD));
		assertThat(reset.statusCode()).isEqualTo(204);

		assertThat(client().login("owner@example.com", PASSWORD).statusCode()).isEqualTo(401);
		assertThat(client().login("owner@example.com", NEW_PASSWORD).statusCode()).isEqualTo(200);

		HttpResponse<String> again = client().post("/api/auth/reset-password",
				json("token", token, "newPassword", "another-good-secret-77"));
		assertThat(again.statusCode()).isEqualTo(400);
		assertThat(again.body()).contains("\"error\":\"invalid_or_expired_token\"");
	}

	@Test
	void expiredLinkIsRejected() throws Exception {
		user("owner@example.com", Role.OWNER);
		client().post("/api/auth/forgot-password", json("email", "owner@example.com"));
		String token = tokenFromLastMailTo("owner@example.com");

		this.clock.advance(Duration.ofHours(1).plusSeconds(1));

		HttpResponse<String> reset = client().post("/api/auth/reset-password",
				json("token", token, "newPassword", NEW_PASSWORD));
		assertThat(reset.statusCode()).isEqualTo(400);
		assertThat(reset.body()).contains("\"error\":\"invalid_or_expired_token\"");
		assertThat(client().login("owner@example.com", PASSWORD).statusCode()).isEqualTo(200);
	}

	@Test
	void unknownTokenIsRejected() throws Exception {
		HttpResponse<String> reset = client().post("/api/auth/reset-password",
				json("token", "not-a-real-token", "newPassword", NEW_PASSWORD));

		assertThat(reset.statusCode()).isEqualTo(400);
	}

	@Test
	void resetLogsOutEverySessionAndUnlocks() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client phone = loggedIn("owner@example.com");
		Client laptop = loggedIn("owner@example.com");
		for (int i = 0; i < 5; i++) {
			client().login("owner@example.com", "wrong-password-123");
		}
		client().post("/api/auth/forgot-password", json("email", "owner@example.com"));

		HttpResponse<String> reset = client().post("/api/auth/reset-password",
				json("token", tokenFromLastMailTo("owner@example.com"), "newPassword", NEW_PASSWORD));

		assertThat(reset.statusCode()).isEqualTo(204);
		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(laptop.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(owner)).isZero();
		assertThat(client().login("owner@example.com", NEW_PASSWORD).statusCode()).isEqualTo(200);
		assertThat(events(owner)).contains("PASSWORD_RESET");
	}

	@Test
	void weakPasswordIsRefusedWithReasonsAndTheLinkStillWorks() throws Exception {
		user("owner@example.com", Role.OWNER);
		client().post("/api/auth/forgot-password", json("email", "owner@example.com"));
		String token = tokenFromLastMailTo("owner@example.com");

		HttpResponse<String> tooShort = client().post("/api/auth/reset-password",
				json("token", token, "newPassword", "short"));
		assertThat(tooShort.statusCode()).isEqualTo(422);
		assertThat(tooShort.body()).contains("\"error\":\"weak_password\"").contains("\"reasons\":[\"too_short\"]");

		HttpResponse<String> common = client().post("/api/auth/reset-password",
				json("token", token, "newPassword", "Password123"));
		assertThat(common.statusCode()).isEqualTo(422);
		assertThat(common.body()).contains("too_common");

		HttpResponse<String> email = client().post("/api/auth/reset-password",
				json("token", token, "newPassword", "Owner@Example.com"));
		assertThat(email.statusCode()).isEqualTo(422);
		assertThat(email.body()).contains("same_as_email");

		assertThat(client().post("/api/auth/reset-password", json("token", token, "newPassword", NEW_PASSWORD))
			.statusCode()).isEqualTo(204);
	}

	@Test
	void forgotPasswordIsLimitedTo3PerWindow() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = client();
		for (int i = 0; i < 5; i++) {
			assertThat(client.post("/api/auth/forgot-password", json("email", "owner@example.com")).statusCode())
				.isEqualTo(202);
		}
		assertThat(this.mails.to("owner@example.com")).hasSize(3);
	}

}
