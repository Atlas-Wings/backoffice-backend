package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.mail.MailMessage;
import org.junit.jupiter.api.Test;

/** ACC-07 / ACC-08: no sign-up, invites by email, accept, resend, cancel. */
class InvitationIntegrationTests extends IntegrationTestBase {

	private static final String NEW_PASSWORD = "sahara-dunes-at-night";

	@Test
	void thereIsNoPublicSignUp() throws Exception {
		Client anonymous = client();
		assertThat(anonymous.post("/api/auth/register", json("email", "x@example.com", "password", NEW_PASSWORD))
			.statusCode()).isEqualTo(401);
		assertThat(anonymous.post("/api/users/invitations", invite("x@example.com", "MANAGER", null)).statusCode())
			.isEqualTo(401);
	}

	@Test
	void ownerInvitesAManagerWhoAcceptsAndIsLoggedIn() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client ownerClient = loggedIn("owner@example.com");

		HttpResponse<String> invited = ownerClient.post("/api/users/invitations",
				invite("Karim@Example.com", "MANAGER", null));

		assertThat(invited.statusCode()).isEqualTo(201);
		assertThat(invited.body()).contains("\"email\":\"karim@example.com\"")
			.contains("\"displayName\":\"Karim Alaoui\"")
			.contains("\"role\":\"MANAGER\"")
			.contains("\"status\":\"INVITED\"")
			.contains("\"invitedBy\":{\"id\":\"" + owner.getId() + "\",\"displayName\":\"owner\"}");
		MailMessage mail = this.mails.to("karim@example.com").get(0);
		assertThat(mail.text()).contains("http://localhost:3000/accept-invite?token=").contains("7 days");
		String token = inviteTokenFromLastMailTo("karim@example.com");
		assertThat(this.jdbc.queryForObject("SELECT token_hash FROM invitation_tokens", String.class)).hasSize(64)
			.isNotEqualTo(token);

		// Not active yet: cannot log in.
		assertThat(client().login("karim@example.com", NEW_PASSWORD).statusCode()).isEqualTo(401);

		HttpResponse<String> info = client().get("/api/auth/invitation?token=" + token);
		assertThat(info.statusCode()).isEqualTo(200);
		assertThat(info.body()).contains("\"email\":\"karim@example.com\"").contains("\"displayName\":\"Karim Alaoui\"");

		Client karim = client();
		HttpResponse<String> accepted = karim.post("/api/auth/accept-invite",
				json("token", token, "password", NEW_PASSWORD));
		assertThat(accepted.statusCode()).isEqualTo(200);
		assertThat(accepted.body()).contains("\"role\":\"MANAGER\"").contains("\"displayName\":\"Karim Alaoui\"");
		assertThat(karim.get("/api/auth/me").statusCode()).isEqualTo(200);

		User saved = this.users.findByEmail("karim@example.com").orElseThrow();
		assertThat(saved.status(this.clock.instant())).isEqualTo(UserStatus.ACTIVE);
		assertThat(saved.getEmailVerifiedAt()).isNotNull();
		assertThat(saved.getActivatedAt()).isNotNull();
		assertThat(saved.getLastLoginAt()).isNotNull();

		// Single use.
		assertThat(client().post("/api/auth/accept-invite", json("token", token, "password", "another-good-one-1"))
			.statusCode()).isEqualTo(400);
		assertThat(client().get("/api/auth/invitation?token=" + token).statusCode()).isEqualTo(400);
		assertThat(client().login("karim@example.com", NEW_PASSWORD).statusCode()).isEqualTo(200);
	}

	@Test
	void acceptUsesThePasswordRules() throws Exception {
		user("owner@example.com", Role.OWNER);
		loggedIn("owner@example.com").post("/api/users/invitations", invite("karim@example.com", "MANAGER", null));
		String token = inviteTokenFromLastMailTo("karim@example.com");

		HttpResponse<String> weak = client().post("/api/auth/accept-invite",
				json("token", token, "password", "karim@example.com"));
		assertThat(weak.statusCode()).isEqualTo(422);
		assertThat(weak.body()).contains("same_as_email");

		assertThat(client().post("/api/auth/accept-invite", json("token", token, "password", NEW_PASSWORD))
			.statusCode()).isEqualTo(200);
	}

	@Test
	void inviteExpiresAfter7Days() throws Exception {
		user("owner@example.com", Role.OWNER);
		loggedIn("owner@example.com").post("/api/users/invitations", invite("karim@example.com", "MANAGER", null));
		String token = inviteTokenFromLastMailTo("karim@example.com");

		this.clock.advance(Duration.ofDays(7).plusSeconds(1));

		assertThat(client().get("/api/auth/invitation?token=" + token).statusCode()).isEqualTo(400);
		HttpResponse<String> accept = client().post("/api/auth/accept-invite",
				json("token", token, "password", NEW_PASSWORD));
		assertThat(accept.statusCode()).isEqualTo(400);
		assertThat(accept.body()).contains("\"error\":\"invalid_or_expired_token\"");
	}

	@Test
	void resendKillsTheOldLink() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		owner.post("/api/users/invitations", invite("karim@example.com", "MANAGER", null));
		String oldToken = inviteTokenFromLastMailTo("karim@example.com");
		User karim = this.users.findByEmail("karim@example.com").orElseThrow();

		assertThat(owner.post("/api/users/" + karim.getId() + "/invitation/resend", null).statusCode())
			.isEqualTo(204);

		String newToken = inviteTokenFromLastMailTo("karim@example.com");
		assertThat(newToken).isNotEqualTo(oldToken);
		assertThat(this.mails.to("karim@example.com")).hasSize(2);
		assertThat(client().get("/api/auth/invitation?token=" + oldToken).statusCode()).isEqualTo(400);
		assertThat(client().post("/api/auth/accept-invite", json("token", newToken, "password", NEW_PASSWORD))
			.statusCode()).isEqualTo(200);
		// Accepted: nothing to resend or cancel any more.
		assertThat(owner.post("/api/users/" + karim.getId() + "/invitation/resend", null).statusCode())
			.isEqualTo(409);
		assertThat(owner.delete("/api/users/" + karim.getId() + "/invitation").statusCode()).isEqualTo(409);
	}

	@Test
	void cancelRemovesThePendingInvite() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		owner.post("/api/users/invitations", invite("karim@example.com", "MANAGER", null));
		String token = inviteTokenFromLastMailTo("karim@example.com");
		User karim = this.users.findByEmail("karim@example.com").orElseThrow();

		assertThat(owner.delete("/api/users/" + karim.getId() + "/invitation").statusCode()).isEqualTo(204);

		assertThat(this.users.findByEmail("karim@example.com")).isEmpty();
		assertThat(client().get("/api/auth/invitation?token=" + token).statusCode()).isEqualTo(400);
		// The email can be invited again.
		assertThat(owner.post("/api/users/invitations", invite("karim@example.com", "MANAGER", null)).statusCode())
			.isEqualTo(201);
	}

	@Test
	void inviteRulesPerRole() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		Client manager = loggedIn("manager@example.com");
		Client driver = loggedIn("driver@example.com");

		assertThat(owner.post("/api/users/invitations", invite("m2@example.com", "MANAGER", null)).statusCode())
			.isEqualTo(201);
		assertThat(owner.post("/api/users/invitations", invite("car1@example.com", "FLEET", "CAR")).statusCode())
			.isEqualTo(201);
		assertThat(owner.post("/api/users/invitations", invite("o2@example.com", "OWNER", null)).statusCode())
			.isEqualTo(403);

		// Owner decision: only the OWNER invites (Managers neither).
		assertThat(manager.post("/api/users/invitations", invite("d2@example.com", "FLEET", "DRIVER")).statusCode())
			.isEqualTo(403);
		assertThat(manager.post("/api/users/invitations", invite("m3@example.com", "MANAGER", null)).statusCode())
			.isEqualTo(403);
		assertThat(manager.post("/api/users/invitations", invite("o3@example.com", "OWNER", null)).statusCode())
			.isEqualTo(403);

		assertThat(driver.post("/api/users/invitations", invite("d3@example.com", "FLEET", "DRIVER")).statusCode())
			.isEqualTo(403);
	}

	@Test
	void inviteChecksFleetTypeAndDuplicateEmail() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");

		HttpResponse<String> noType = owner.post("/api/users/invitations", invite("d@example.com", "FLEET", null));
		assertThat(noType.statusCode()).isEqualTo(400);
		assertThat(noType.body()).contains("invalid_fleet_type");
		assertThat(owner.post("/api/users/invitations", invite("m@example.com", "MANAGER", "CAR")).statusCode())
			.isEqualTo(400);
		assertThat(owner.post("/api/users/invitations", invite("not-an-email", "MANAGER", null)).statusCode())
			.isEqualTo(400);

		HttpResponse<String> taken = owner.post("/api/users/invitations", invite("OWNER@example.com", "MANAGER", null));
		assertThat(taken.statusCode()).isEqualTo(409);
		assertThat(taken.body()).contains("email_taken");
	}

	static String invite(String email, String role, String fleetType) {
		return "{\"email\":\"" + email + "\",\"displayName\":\"Karim Alaoui\",\"role\":\"" + role + "\""
				+ ((fleetType != null) ? ",\"fleetType\":\"" + fleetType + "\"" : "") + "}";
	}

}
