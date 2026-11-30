package ma.atlaswings.backoffice;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.TimeZone;

import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.Test;

/** Boots the full app against a real Postgres and calls it over HTTP. */
class ApplicationIntegrationTests extends IntegrationTestBase {

	@Test
	void healthIsUp() throws Exception {
		HttpResponse<String> response = client().get("/actuator/health");
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"UP\"");
	}

	@Test
	void livenessAndReadinessAreUp() throws Exception {
		assertThat(client().get("/actuator/health/liveness").statusCode()).isEqualTo(200);
		assertThat(client().get("/actuator/health/readiness").statusCode()).isEqualTo(200);
	}

	@Test
	void pingAnswersWithUtcTime() throws Exception {
		HttpResponse<String> response = client().get("/api/ping");
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"status\":\"ok\"");
		// API rule: times are sent in UTC (ISO-8601 ending with Z).
		assertThat(response.body()).containsPattern("\"time\":\"[0-9T:.-]+Z\"");
	}

	@Test
	void everythingElseNeedsLoginOrIsDenied() throws Exception {
		Client client = client();
		assertThat(client.get("/api/anything").statusCode()).isEqualTo(401);
		assertThat(client.get("/actuator/env").statusCode()).isEqualTo(401);
		assertThat(client.postWithoutCsrf("/api/ping", null).statusCode()).isEqualTo(403);
	}

	@Test
	void actuatorStaysClosedWhenLoggedIn() throws Exception {
		user("owner@example.com", Role.OWNER);
		assertThat(loggedIn("owner@example.com").get("/actuator/env").statusCode()).isEqualTo(403);
	}

	@Test
	void apiDocsAreOnLocally() throws Exception {
		HttpResponse<String> docs = client().get("/v3/api-docs");
		assertThat(docs.statusCode()).isEqualTo(200);
		assertThat(docs.body()).contains("\"/api/ping\"")
			.contains("\"/api/auth/login\"")
			.contains("\"/api/auth/logout-all\"")
			.contains("\"/api/auth/reset-password\"")
			.contains("Atlas Wings Back Office API");
		assertThat(client().get("/swagger-ui.html").statusCode()).isIn(200, 302);
		assertThat(client().get("/swagger-ui/index.html").statusCode()).isEqualTo(200);
	}

	@Test
	void flywayMigrationsRan() {
		Integer applied = this.jdbc.queryForObject(
				"SELECT count(*) FROM flyway_schema_history WHERE version IN ('1', '2', '3', '4') AND success",
				Integer.class);
		assertThat(applied).isEqualTo(4);
	}

	@Test
	void defaultTimeZoneIsCasablanca() {
		assertThat(TimeZone.getDefault().getID()).isEqualTo("Africa/Casablanca");
	}

}
