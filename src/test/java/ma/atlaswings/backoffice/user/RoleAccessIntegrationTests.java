package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** ACC-15 / ACC-16: rights are enforced on the backend, by direct URL. */
class RoleAccessIntegrationTests extends IntegrationTestBase {

	@Test
	void fleetOnlyReachesAuthMeAndItsTrips() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("driver@example.com", Role.FLEET);
		Client driver = loggedIn("driver@example.com");

		assertThat(driver.get("/api/auth/me").statusCode()).isEqualTo(200);
		HttpResponse<String> me = driver.get("/api/me");
		assertThat(me.statusCode()).isEqualTo(200);
		assertThat(me.body()).contains("\"role\":\"FLEET\"").contains("\"fleetType\":\"DRIVER\"");
		HttpResponse<String> trips = driver.get("/api/fleet/trips");
		assertThat(trips.statusCode()).isEqualTo(200);
		assertThat(trips.body()).isEqualTo("[]");

		assertThat(driver.get("/api/users").statusCode()).isEqualTo(403);
		assertThat(driver.get("/api/users/" + owner.getId()).statusCode()).isEqualTo(403);
		assertThat(driver.post("/api/users/invitations", "{}").statusCode()).isEqualTo(403);
		assertThat(driver.post("/api/users/" + owner.getId() + "/disable", null).statusCode()).isEqualTo(403);
		assertThat(driver.get("/api/audit").statusCode()).isEqualTo(403);
		assertThat(driver.get("/api/anything").statusCode()).isEqualTo(403);
		assertThat(driver.get("/api/ping").statusCode()).isEqualTo(200);
		assertThat(driver.post("/api/auth/logout", null).statusCode()).isEqualTo(204);
	}

	@Test
	void managerNeverReachesOwnerOnlyEndpoints() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client manager = loggedIn("manager@example.com");

		assertThat(manager.put("/api/users/" + owner.getId() + "/role", "{\"role\":\"MANAGER\"}").statusCode())
			.isEqualTo(403);
		assertThat(manager.get("/api/users/" + owner.getId()).statusCode()).isEqualTo(403);
		assertThat(manager.post("/api/users/" + owner.getId() + "/disable", null).statusCode()).isEqualTo(403);
	}

	@Test
	void meShowsDisplayName() throws Exception {
		user("owner@example.com", Role.OWNER);
		HttpResponse<String> me = loggedIn("owner@example.com").get("/api/auth/me");
		assertThat(me.body()).contains("\"displayName\":\"owner\"").contains("\"fleetType\":null");
	}

}
