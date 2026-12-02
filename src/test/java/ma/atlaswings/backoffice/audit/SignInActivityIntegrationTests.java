package ma.atlaswings.backoffice.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GET /api/me/sign-ins and GET /api/users/{id}/sign-ins. */
class SignInActivityIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String EDGE = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
			+ "Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0";

	@Test
	void countsPerCasablancaDayWithTotalsAndLastSignIn() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		User other = user("other@example.com", Role.FLEET);
		// Times are Casablanca local times (the offset changes during the year).
		log(driver, "LOGIN_SUCCESS", "2026-10-20T00:30", "203.0.113.1", "test-browser");
		log(driver, "LOGIN_SUCCESS", "2026-10-20T11:00", "203.0.113.2", EDGE);
		log(driver, "LOGIN_FAILED", "2026-10-20T23:59", "203.0.113.3", "x");
		log(driver, "ACCOUNT_LOCKED", "2026-10-21T08:00", "203.0.113.3", "x");
		log(driver, "LOGIN_BLOCKED", "2026-10-21T08:05", "203.0.113.3", "x");
		log(driver, "LOGOUT", "2026-10-21T09:00", "203.0.113.2", EDGE);
		log(driver, "LOGIN_SUCCESS", "2025-12-31T23:30", "203.0.113.4", "x");
		log(other, "LOGIN_SUCCESS", "2026-10-20T11:00", "198.51.100.1", "x");

		JsonNode result = get(loggedIn("owner@example.com"),
				"/api/users/" + driver.getId() + "/sign-ins?from=2026-01-01&to=2026-12-31");

		assertThat(result.get("from").asString()).isEqualTo("2026-01-01");
		assertThat(result.get("to").asString()).isEqualTo("2026-12-31");
		assertThat(result.get("days").toString()).isEqualTo("[{\"date\":\"2026-10-20\",\"ok\":2,\"failed\":1},"
				+ "{\"date\":\"2026-10-21\",\"ok\":0,\"failed\":2}]");
		assertThat(result.get("totals").toString()).isEqualTo("{\"daysWithSignIn\":1,\"signIns\":2,\"failed\":3}");
		JsonNode last = result.get("last");
		assertThat(Instant.parse(last.get("at").asString())).isEqualTo(local("2026-10-20T11:00"));
		assertThat(last.get("device").asString()).isEqualTo("Edge on Windows");
		assertThat(last.get("userAgent").asString()).isEqualTo(EDGE);
		assertThat(last.get("ip").asString()).isEqualTo("203.0.113.2");
		assertThat(result.get("joinedAt").isNull()).isFalse();

		// 23:30 on 31 Dec belongs to 2025, not to 1 Jan 2026.
		JsonNode lastYear = get(loggedIn("owner@example.com"),
				"/api/users/" + driver.getId() + "/sign-ins?from=2025-12-31&to=2025-12-31");
		assertThat(lastYear.get("totals").get("signIns").asLong()).isEqualTo(1);
		JsonNode newYear = get(loggedIn("owner@example.com"),
				"/api/users/" + driver.getId() + "/sign-ins?from=2026-01-01&to=2026-01-01");
		assertThat(newYear.get("totals").get("signIns").asLong()).isEqualTo(0);
	}

	@Test
	void mySignIns() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = client().header("X-Forwarded-For", "203.0.113.9");
		client.login("manager@example.com", PASSWORD);
		String today = LocalDate.ofInstant(this.clock.instant(), SignInActivity.ZONE).toString();

		JsonNode result = get(client, "/api/me/sign-ins?from=" + today + "&to=" + today);

		assertThat(result.get("days").toString()).isEqualTo("[{\"date\":\"" + today + "\",\"ok\":1,\"failed\":0}]");
		assertThat(result.get("totals").toString()).isEqualTo("{\"daysWithSignIn\":1,\"signIns\":1,\"failed\":0}");
		assertThat(result.get("last").get("ip").asString()).isEqualTo("203.0.113.9");
		assertThat(result.get("last").get("device").asString()).isEqualTo("Browser");
		assertThat(Instant.parse(result.get("joinedAt").asString()))
			.isBetween(manager.getActivatedAt().minusMillis(1), manager.getActivatedAt().plusMillis(1));
	}

	@Test
	void newUserHasNothingYet() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);

		JsonNode result = get(loggedIn("owner@example.com"),
				"/api/users/" + driver.getId() + "/sign-ins?from=2026-01-01&to=2026-12-31");

		assertThat(result.get("days").size()).isZero();
		assertThat(result.get("totals").toString()).isEqualTo("{\"daysWithSignIn\":0,\"signIns\":0,\"failed\":0}");
		assertThat(result.get("last").isNull()).isTrue();
	}

	@Test
	void rangeIsChecked() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("manager@example.com");

		for (String query : new String[] { "", "?from=2026-01-01", "?to=2026-01-01", "?from=2026-02-01&to=2026-01-31",
				"?from=2026-01-01&to=2027-01-02", "?from=01/01/2026&to=2026-12-31", "?from=2026-13-01&to=2026-12-31" }) {
			HttpResponse<String> response = client.get("/api/me/sign-ins" + query);
			assertThat(response.statusCode()).as(query).isEqualTo(400);
			assertThat(response.body()).as(query).contains("\"error\":\"invalid_range\"");
		}
		// A leap year is 366 days: allowed.
		assertThat(client.get("/api/me/sign-ins?from=2028-01-01&to=2028-12-31").statusCode()).isEqualTo(200);
	}

	@Test
	void otherUsersAreForTheOwnerOnly() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		String path = "/api/users/" + driver.getId() + "/sign-ins?from=2026-01-01&to=2026-12-31";

		assertThat(loggedIn("manager@example.com").get(path).statusCode()).isEqualTo(403);
		assertThat(loggedIn("driver@example.com").get(path).statusCode()).isEqualTo(403);
		assertThat(loggedIn("driver@example.com").get("/api/me/sign-ins?from=2026-01-01&to=2026-12-31").statusCode())
			.isEqualTo(200);
		assertThat(loggedIn("owner@example.com")
			.get("/api/users/" + java.util.UUID.randomUUID() + "/sign-ins?from=2026-01-01&to=2026-12-31")
			.statusCode()).isEqualTo(404);
		assertThat(client().get("/api/me/sign-ins?from=2026-01-01&to=2026-12-31").statusCode()).isEqualTo(401);
	}

	private void log(User user, String action, String at, String ip, String userAgent) {
		this.jdbc.update("""
				INSERT INTO audit_log (created_at, actor_type, actor_id, actor_email, action, category, target_type,
				                       target_id, client_ip, peer_ip, user_agent)
				VALUES (?, 'USER', ?, ?, ?, 'ACCESS', 'USER', ?, ?, ?, ?)""", Timestamp.from(local(at)),
				user.getId(), user.getEmail(), action, user.getId().toString(), ip, ip, userAgent);
	}

	/** A local date-time in Africa/Casablanca. */
	private static Instant local(String localDateTime) {
		return LocalDateTime.parse(localDateTime).atZone(SignInActivity.ZONE).toInstant();
	}

	private static JsonNode get(Client client, String path) throws Exception {
		HttpResponse<String> response = client.get(path);
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

}
