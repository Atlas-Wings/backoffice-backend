package ma.atlaswings.backoffice.turnstile;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.FakeTurnstile;
import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Login needs a good Turnstile token; a refusal says nothing about the account. */
class TurnstileLoginIntegrationTests extends IntegrationTestBase {

	@Autowired
	private FakeTurnstile cloudflare;

	@Test
	void loginNeedsAGoodTokenAndARefusalTellsNothing() throws Exception {
		user("owner@example.com", Role.OWNER);
		int loginEvents = loginEvents();
		for (String[] body : new String[][] { { "owner@example.com", null }, { "owner@example.com", "fail-token" },
				{ "owner@example.com", "unreachable" }, { "nobody@example.com", "fail-token" },
				{ "owner@example.com", "" } }) {
			Client client = client();
			HttpResponse<String> response = client.post("/api/auth/login", (body[1] != null)
					? json("email", body[0], "password", "wrong-password", "turnstileToken", body[1])
					: json("email", body[0], "password", "wrong-password"));
			assertThat(response.statusCode()).as(body[0] + " " + body[1]).isEqualTo(400);
			assertThat(response.body()).contains("\"error\":\"captcha_failed\"")
				.doesNotContain("credentials")
				.doesNotContain("locked");
		}
		// The password was never checked: no wrong attempt counted, no sign-in event.
		assertThat(this.jdbc.queryForObject("SELECT failed_attempts FROM users WHERE email = 'owner@example.com'",
				Integer.class)).isZero();
		assertThat(loginEvents()).isEqualTo(loginEvents);

		// A good token: the normal login (the browser's IP goes to Cloudflare).
		Client client = client().header("X-Forwarded-For", "203.0.113.9");
		assertThat(client.login("owner@example.com", PASSWORD).statusCode()).isEqualTo(200);
		assertThat(this.cloudflare.lastRemoteIp).isEqualTo("203.0.113.9");
		// After the check, wrong passwords work as before.
		assertThat(client().login("owner@example.com", "wrong-password").statusCode()).isEqualTo(401);
	}

	private int loginEvents() {
		return this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action LIKE 'LOGIN%'", Integer.class);
	}

}
