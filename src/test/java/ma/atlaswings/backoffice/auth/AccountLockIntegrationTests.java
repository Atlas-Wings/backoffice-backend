package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;

/** ACC-05: 5 wrong passwords in a row lock the account for 15 minutes. */
class AccountLockIntegrationTests extends IntegrationTestBase {

	private static final String WRONG = "wrong-password-123";

	@Test
	void fiveWrongPasswordsLockTheAccountFor15Minutes() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = client();
		for (int i = 1; i <= 4; i++) {
			assertThat(client.login("owner@example.com", WRONG).statusCode()).isEqualTo(401);
		}

		HttpResponse<String> fifth = client.login("owner@example.com", WRONG);
		assertThat(fifth.statusCode()).isEqualTo(423);
		assertThat(fifth.body()).contains("\"error\":\"locked\"").containsPattern("\"retryAfterSeconds\":(89\\d|900)");
		assertThat(fifth.headers().firstValue("Retry-After")).isPresent();

		// Locked: even the right password is refused.
		HttpResponse<String> rightButLocked = client.login("owner@example.com", PASSWORD);
		assertThat(rightButLocked.statusCode()).isEqualTo(423);

		this.clock.advance(Duration.ofMinutes(14));
		assertThat(client.login("owner@example.com", PASSWORD).statusCode()).isEqualTo(423);

		this.clock.advance(Duration.ofMinutes(1));
		assertThat(client.login("owner@example.com", PASSWORD).statusCode()).isEqualTo(200);
		assertThat(this.users.findById(owner.getId()).orElseThrow().getFailedAttempts()).isZero();
		assertThat(events(owner)).containsExactly("LOGIN_FAILED", "LOGIN_FAILED", "LOGIN_FAILED", "LOGIN_FAILED",
				"ACCOUNT_LOCKED", "LOGIN_BLOCKED", "LOGIN_BLOCKED", "LOGIN_SUCCESS");
	}

	@Test
	void aGoodLoginResetsTheCounter() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = client();
		for (int i = 0; i < 4; i++) {
			client.login("owner@example.com", WRONG);
		}
		assertThat(client.login("owner@example.com", PASSWORD).statusCode()).isEqualTo(200);

		for (int i = 0; i < 4; i++) {
			assertThat(client().login("owner@example.com", WRONG).statusCode()).isEqualTo(401);
		}
		assertThat(client().login("owner@example.com", PASSWORD).statusCode()).isEqualTo(200);
	}

	@Test
	void unknownEmailIsLockedTheSameWay() throws Exception {
		Client client = client();
		for (int i = 1; i <= 4; i++) {
			assertThat(client.login("nobody@example.com", WRONG).statusCode()).isEqualTo(401);
		}

		HttpResponse<String> fifth = client.login("nobody@example.com", WRONG);
		assertThat(fifth.statusCode()).isEqualTo(423);
		assertThat(fifth.body()).contains("\"error\":\"locked\"").contains("\"retryAfterSeconds\":");

		this.clock.advance(Duration.ofMinutes(15));
		assertThat(client.login("nobody@example.com", WRONG).statusCode()).isEqualTo(401);
	}

}
