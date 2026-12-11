package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.List;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/**
 * The sidebar's Workspace (Users, Action log): OWNER, and MANAGERs with the keys (permissions
 * module). A manager with the day-one keys and a FLEET user get 403 on every endpoint behind it;
 * their own endpoints keep working.
 */
class WorkspaceAccessIntegrationTests extends IntegrationTestBase {

	@Test
	void everyWorkspaceEndpointIsOwnerOnly() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		user("manager@example.com", Role.MANAGER);
		String id = driver.getId().toString();
		List<String[]> calls = List.of(new String[] { "GET", "/api/users" }, new String[] { "GET", "/api/users/" + id },
				new String[] { "GET", "/api/users/" + id + "/details" },
				new String[] { "GET", "/api/users/" + id + "/sign-ins?from=2026-01-01&to=2026-12-31" },
				new String[] { "POST", "/api/users/invitations" },
				new String[] { "POST", "/api/users/" + id + "/invitation/resend" },
				new String[] { "DELETE", "/api/users/" + id + "/invitation" },
				new String[] { "POST", "/api/users/" + id + "/disable" },
				new String[] { "POST", "/api/users/" + id + "/enable" },
				new String[] { "PUT", "/api/users/" + id + "/role" },
				new String[] { "PUT", "/api/users/" + id + "/two-factor" },
				new String[] { "POST", "/api/users/" + id + "/two-factor/reset" },
				new String[] { "PUT", "/api/users/" + id + "/password-reset" }, new String[] { "GET", "/api/audit" },
				new String[] { "GET", "/api/audit?category=OPERATIONS" });

		for (String email : List.of("manager@example.com", "driver@example.com")) {
			Client client = loggedIn(email);
			for (String[] call : calls) {
				HttpResponse<String> response = switch (call[0]) {
					case "GET" -> client.get(call[1]);
					case "POST" -> client.post(call[1], "{}");
					case "PUT" -> client.put(call[1], "{}");
					default -> client.delete(call[1]);
				};
				assertThat(response.statusCode()).as(email + " " + call[0] + " " + call[1]).isEqualTo(403);
				// FLEET: the role filter. A manager without the keys: missing_permission, or owner_only.
				assertThat(response.body()).as(call[1])
					.containsAnyOf(email.startsWith("driver") ? new String[] { "\"error\":\"forbidden\"" }
							: new String[] { "\"error\":\"missing_permission\"", "\"error\":\"owner_only\"" });
			}
		}
		// Nothing happened to the driver.
		assertThat(this.users.findById(driver.getId()).orElseThrow().isEnabled()).isTrue();

		// The owner still has all of it.
		Client owner = loggedIn("owner@example.com");
		assertThat(owner.get("/api/users").statusCode()).isEqualTo(200);
		assertThat(owner.get("/api/users/" + id + "/details").statusCode()).isEqualTo(200);
		assertThat(owner.get("/api/audit").statusCode()).isEqualTo(200);
	}

	@Test
	void everyoneKeepsTheirOwnEndpoints() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Client manager = loggedIn("manager@example.com");

		for (String path : List.of("/api/me", "/api/auth/me", "/api/me/preferences", "/api/me/sessions",
				"/api/me/table-prefs/users", "/api/me/sign-ins?from=2026-01-01&to=2026-12-31")) {
			assertThat(manager.get(path).statusCode()).as(path).isEqualTo(200);
		}
		assertThat(manager.post("/api/me/sessions/sign-out-others", null).statusCode()).isEqualTo(200);
		assertThat(manager.post("/api/auth/logout", null).statusCode()).isEqualTo(204);
	}

}
