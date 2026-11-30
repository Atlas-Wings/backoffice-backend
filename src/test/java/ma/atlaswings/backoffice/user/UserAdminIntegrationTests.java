package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** ACC-09 / ACC-10 / ACC-15: list, disable, enable, change role; who can do what. */
class UserAdminIntegrationTests extends IntegrationTestBase {

	@Test
	void ownerSeesEveryoneManagerSeesOnlyFleet() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);

		HttpResponse<String> all = loggedIn("owner@example.com").get("/api/users");
		assertThat(all.statusCode()).isEqualTo(200);
		assertThat(all.body()).contains("owner@example.com", "manager@example.com", "driver@example.com")
			.contains("\"totalItems\":3")
			.contains("\"page\":0");

		Client managerClient = loggedIn("manager@example.com");
		HttpResponse<String> fleetOnly = managerClient.get("/api/users");
		assertThat(fleetOnly.body()).contains("driver@example.com")
			.doesNotContain("owner@example.com")
			.doesNotContain("\"email\":\"manager@example.com\"")
			.contains("\"totalItems\":1");
		// A filter cannot widen it.
		assertThat(managerClient.get("/api/users?role=OWNER").body()).contains("\"totalItems\":0");
		assertThat(managerClient.get("/api/users/" + driver.getId()).statusCode()).isEqualTo(200);
		assertThat(managerClient.get("/api/users/" + manager.getId()).statusCode()).isEqualTo(404);
	}

	@Test
	void listFiltersAndPages() throws Exception {
		user("owner@example.com", Role.OWNER);
		User a = user("amina@example.com", Role.FLEET);
		user("badr@example.com", Role.FLEET);
		user("chama@example.com", Role.MANAGER);
		this.jdbc.update("UPDATE users SET enabled = false WHERE id = ?", a.getId());
		Client owner = loggedIn("owner@example.com");

		assertThat(owner.get("/api/users?role=FLEET").body()).contains("\"totalItems\":2");
		assertThat(owner.get("/api/users?status=DISABLED").body()).contains("amina@example.com")
			.contains("\"totalItems\":1");
		assertThat(owner.get("/api/users?q=BADR").body()).contains("badr@example.com").contains("\"totalItems\":1");
		HttpResponse<String> page = owner.get("/api/users?size=2&page=1");
		assertThat(page.body()).contains("\"page\":1").contains("\"size\":2").contains("\"totalPages\":2")
			.contains("\"totalItems\":4");
		assertThat(owner.get("/api/users?role=PILOT").statusCode()).isEqualTo(400);
	}

	@Test
	void disableEndsSessionsAtOnceAndEnableLetsBackIn() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		Client driverPhone = loggedIn("driver@example.com");

		HttpResponse<String> disabled = owner.post("/api/users/" + driver.getId() + "/disable", null);
		assertThat(disabled.statusCode()).isEqualTo(200);
		assertThat(disabled.body()).contains("\"status\":\"DISABLED\"");

		assertThat(driverPhone.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(driver)).isZero();
		assertThat(client().login("driver@example.com", PASSWORD).statusCode()).isEqualTo(401);
		assertThat(this.users.findById(driver.getId())).isPresent();

		assertThat(owner.post("/api/users/" + driver.getId() + "/enable", null).body())
			.contains("\"status\":\"ACTIVE\"");
		assertThat(client().login("driver@example.com", PASSWORD).statusCode()).isEqualTo(200);
	}

	@Test
	void managerDisablesFleetOnly() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User otherManager = user("m2@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		user("manager@example.com", Role.MANAGER);
		Client manager = loggedIn("manager@example.com");

		assertThat(manager.post("/api/users/" + driver.getId() + "/disable", null).statusCode()).isEqualTo(200);
		assertThat(manager.post("/api/users/" + otherManager.getId() + "/disable", null).statusCode())
			.isEqualTo(404);
		assertThat(manager.post("/api/users/" + owner.getId() + "/disable", null).statusCode()).isEqualTo(404);
	}

	@Test
	void theOwnerCanNeverBeDisabledOrDemoted() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client ownerClient = loggedIn("owner@example.com");

		assertThat(ownerClient.post("/api/users/" + owner.getId() + "/disable", null).statusCode()).isEqualTo(403);
		assertThat(ownerClient.put("/api/users/" + owner.getId() + "/role", role("MANAGER", null)).statusCode())
			.isEqualTo(403);
		assertThat(this.users.findById(owner.getId()).orElseThrow().isEnabled()).isTrue();
		assertThat(this.users.findById(owner.getId()).orElseThrow().getRole()).isEqualTo(Role.OWNER);
	}

	@Test
	void ownerChangesRolesAndTheUserIsLoggedOut() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		Client managerClient = loggedIn("manager@example.com");

		HttpResponse<String> changed = owner.put("/api/users/" + manager.getId() + "/role", role("FLEET", "CAR"));

		assertThat(changed.statusCode()).isEqualTo(200);
		assertThat(changed.body()).contains("\"role\":\"FLEET\"").contains("\"fleetType\":\"CAR\"");
		assertThat(managerClient.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(manager)).isZero();
		// Back to MANAGER: the fleet type goes away.
		assertThat(owner.put("/api/users/" + manager.getId() + "/role", role("MANAGER", null)).body())
			.contains("\"fleetType\":null");
	}

	@Test
	void roleChangeRules() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		Client managerClient = loggedIn("manager@example.com");

		// Owner-only endpoint: a Manager never reaches it, even for a FLEET user.
		assertThat(managerClient.put("/api/users/" + driver.getId() + "/role", role("FLEET", "CAR")).statusCode())
			.isEqualTo(403);
		// Nobody becomes OWNER.
		assertThat(owner.put("/api/users/" + manager.getId() + "/role", role("OWNER", null)).statusCode())
			.isEqualTo(403);
		// FLEET needs a fleet type, other roles must not have one.
		assertThat(owner.put("/api/users/" + manager.getId() + "/role", role("FLEET", null)).statusCode())
			.isEqualTo(400);
		assertThat(owner.put("/api/users/" + driver.getId() + "/role", role("MANAGER", "CAR")).statusCode())
			.isEqualTo(400);
	}

	@Test
	void unknownUserIs404() throws Exception {
		user("owner@example.com", Role.OWNER);
		assertThat(loggedIn("owner@example.com").get("/api/users/" + java.util.UUID.randomUUID()).statusCode())
			.isEqualTo(404);
	}

	private static String role(String role, String fleetType) {
		return "{\"role\":\"" + role + "\"" + ((fleetType != null) ? ",\"fleetType\":\"" + fleetType + "\"" : "") + "}";
	}

}
