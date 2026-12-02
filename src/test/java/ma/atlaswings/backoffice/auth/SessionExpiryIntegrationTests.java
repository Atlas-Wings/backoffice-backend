package ma.atlaswings.backoffice.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;

/** ACC-02: a session ends after 12 hours idle, and 12 hours after login in any case. */
class SessionExpiryIntegrationTests extends IntegrationTestBase {

	private static final long TWELVE_HOURS_MS = Duration.ofHours(12).toMillis();

	@Test
	void sessionIdleTimeoutIs12Hours() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		loggedIn("owner@example.com");

		Integer maxInactive = this.jdbc.queryForObject(
				"SELECT max_inactive_interval FROM spring_session WHERE principal_name = ?", Integer.class,
				owner.getId().toString());
		assertThat(maxInactive).isEqualTo(12 * 60 * 60);
	}

	@Test
	void sessionEndsAfter12HoursIdle() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(200);

		// Make the session look last used 12 hours and 1 minute ago.
		long back = TWELVE_HOURS_MS + Duration.ofMinutes(1).toMillis();
		this.jdbc.update("UPDATE spring_session SET last_access_time = last_access_time - ?, "
				+ "expiry_time = expiry_time - ? WHERE principal_name = ?", back, back, owner.getId().toString());

		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(401);
	}

	@Test
	void sessionStillWorksAfter11HoursIdle() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		long back = Duration.ofHours(11).toMillis();
		this.jdbc.update("UPDATE spring_session SET last_access_time = last_access_time - ?, "
				+ "expiry_time = expiry_time - ? WHERE principal_name = ?", back, back, owner.getId().toString());

		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(200);
	}

	@Test
	void sessionEnds12HoursAfterLoginEvenWhenActive() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		this.clock.advance(Duration.ofHours(12).minusMinutes(1));
		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(200);

		this.clock.advance(Duration.ofMinutes(1));
		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(owner)).isZero();
	}

}
