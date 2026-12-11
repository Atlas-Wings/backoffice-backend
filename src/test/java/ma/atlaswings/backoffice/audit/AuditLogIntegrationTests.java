package ma.atlaswings.backoffice.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.auth.OwnerBootstrap;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

/** ACC-17..22: one append-only action log, recorded by every action, read with filters. */
class AuditLogIntegrationTests extends IntegrationTestBase {

	@Autowired
	private OwnerBootstrap bootstrap;

	@Test
	void theLogCannotBeChangedOrDeletedEvenInTheDatabase() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		loggedIn("owner@example.com");
		Long id = this.jdbc.queryForObject("SELECT max(id) FROM audit_log WHERE actor_id = ?", Long.class,
				owner.getId());

		assertThatThrownBy(() -> this.jdbc.update("UPDATE audit_log SET action = 'X' WHERE id = ?", id))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("append-only");
		assertThatThrownBy(() -> this.jdbc.update("DELETE FROM audit_log WHERE id = ?", id))
			.isInstanceOf(DataAccessException.class)
			.hasMessageContaining("append-only");
		assertThatThrownBy(() -> this.jdbc.execute("TRUNCATE audit_log")).isInstanceOf(DataAccessException.class)
			.hasMessageContaining("append-only");
		assertThat(this.jdbc.queryForObject("SELECT action FROM audit_log WHERE id = ?", String.class, id))
			.isEqualTo("LOGIN_SUCCESS");

		// No API to change it either.
		Client client = loggedIn("owner@example.com");
		assertThat(client.delete("/api/audit").statusCode()).isNotIn(200, 204);
		assertThat(client.put("/api/audit", "{}").statusCode()).isNotIn(200, 204);
		assertThat(client.post("/api/audit", "{}").statusCode()).isNotIn(200, 201, 204);
	}

	@Test
	void userActionsAreRecordedWithOldAndNewValues() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client ownerClient = loggedIn("owner@example.com");
		ownerClient.post("/api/users/invitations",
				"{\"email\":\"karim@example.com\",\"displayName\":\"Karim\",\"role\":\"MANAGER\"}");
		User karim = this.users.findByEmail("karim@example.com").orElseThrow();
		ownerClient.post("/api/users/" + karim.getId() + "/invitation/resend", null);
		client().post("/api/auth/accept-invite",
				json("token", inviteTokenFromLastMailTo("karim@example.com"), "password", "sahara-dunes-at-night"));
		ownerClient.put("/api/users/" + karim.getId() + "/role", "{\"role\":\"FLEET\",\"fleetType\":\"CAR\"}");
		ownerClient.post("/api/users/" + karim.getId() + "/disable", null);
		ownerClient.post("/api/users/" + karim.getId() + "/enable", null);
		ownerClient.put("/api/users/" + karim.getId() + "/two-factor", "{\"required\":true}");

		// A manager invite also writes the permission keys it gives (PERMISSIONS_CHANGED).
		assertThat(events(karim)).containsExactly("USER_INVITED", "PERMISSIONS_CHANGED", "INVITE_RESENT", "USER_ACTIVATED", "LOGIN_SUCCESS", "ROLE_CHANGED",
				"USER_DISABLED", "USER_ENABLED", "TWO_FACTOR_REQUIRED_CHANGED");

		Map<String, Object> roleChange = this.jdbc.queryForMap("SELECT actor_type, actor_id, actor_email, category, "
				+ "target_type, target_id, old_value::text AS old_v, new_value::text AS new_v FROM audit_log "
				+ "WHERE action = 'ROLE_CHANGED' AND target_id = ?", karim.getId().toString());
		assertThat(roleChange).containsEntry("actor_type", "USER")
			.containsEntry("actor_id", owner.getId())
			.containsEntry("actor_email", "owner@example.com")
			.containsEntry("category", "USERS")
			.containsEntry("target_type", "USER");
		assertThat((String) roleChange.get("old_v")).contains("\"role\": \"MANAGER\"").contains("\"fleetType\": null");
		assertThat((String) roleChange.get("new_v")).contains("\"role\": \"FLEET\"").contains("\"fleetType\": \"CAR\"");

		// Cancelled invite: still in the log after the pending user row is removed.
		ownerClient.post("/api/users/invitations",
				"{\"email\":\"temp@example.com\",\"displayName\":\"Temp\",\"role\":\"MANAGER\"}");
		User temp = this.users.findByEmail("temp@example.com").orElseThrow();
		assertThat(ownerClient.delete("/api/users/" + temp.getId() + "/invitation").statusCode()).isEqualTo(204);
		assertThat(events(temp)).containsExactly("USER_INVITED", "PERMISSIONS_CHANGED", "INVITE_CANCELLED");
	}

	@Test
	void accessEventsAreRecorded() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		client().login("manager@example.com", "wrong-password-123");
		Client client = loggedIn("manager@example.com");
		client.post("/api/auth/logout", null);
		loggedIn("manager@example.com").post("/api/auth/logout-all", null);
		client().post("/api/auth/forgot-password", json("email", "manager@example.com"));
		client().post("/api/auth/reset-password",
				json("token", tokenFromLastMailTo("manager@example.com"), "newPassword", "brand-new-secret-42"));

		assertThat(events(manager)).containsExactly("LOGIN_FAILED", "LOGIN_SUCCESS", "LOGOUT", "LOGIN_SUCCESS",
				"LOGOUT_ALL", "PASSWORD_RESET_REQUESTED", "PASSWORD_RESET");
		assertThat(this.jdbc.queryForObject("SELECT new_value->>'reason' FROM audit_log "
				+ "WHERE action = 'LOGIN_FAILED' AND actor_id = ?", String.class, manager.getId()))
			.isEqualTo("wrong_password");
		assertThat(this.jdbc.queryForList("SELECT DISTINCT category FROM audit_log WHERE actor_id = ?", String.class,
				manager.getId())).containsExactly("ACCESS");
	}

	@Test
	void bootstrapIsRecordedAsSystem() {
		this.bootstrap.bootstrap();

		User owner = this.users.findByEmail("admin@atlaswings.ma").orElseThrow();
		Map<String, Object> row = this.jdbc.queryForMap(
				"SELECT actor_type, actor_id, action, new_value::text AS new_v FROM audit_log WHERE target_id = ?",
				owner.getId().toString());
		assertThat(row).containsEntry("actor_type", "SYSTEM").containsEntry("action", "OWNER_CREATED");
		assertThat(row.get("actor_id")).isNull();
		assertThat((String) row.get("new_v")).doesNotContain("password");
	}

	@Test
	void realClientIpIsTheFirstForwardedAddressAndThePeerIsKept() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = client().header("X-Forwarded-For", "203.0.113.7, 76.76.21.21");

		client.login("manager@example.com", PASSWORD);

		assertThat(this.jdbc.queryForMap("SELECT client_ip, peer_ip FROM audit_log WHERE actor_id = ?",
				manager.getId()))
			.containsEntry("client_ip", "203.0.113.7")
			.containsEntry("peer_ip", "127.0.0.1");
	}

	@Test
	void ownerSearchesWithFiltersNewestFirst() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Instant start = this.clock.instant();
		client().login("manager@example.com", "wrong-password-123");
		this.clock.advance(Duration.ofMinutes(5));
		loggedIn("manager@example.com");
		Client ownerClient = loggedIn("owner@example.com");
		ownerClient.post("/api/users/" + manager.getId() + "/disable", null);
		String base = "/api/audit?userId=" + manager.getId();

		HttpResponse<String> all = ownerClient.get(base);
		assertThat(all.statusCode()).isEqualTo(200);
		assertThat(all.body()).contains("\"totalItems\":3");
		// Newest first.
		assertThat(all.body().indexOf("USER_DISABLED")).isLessThan(all.body().indexOf("LOGIN_SUCCESS"));
		assertThat(all.body().indexOf("LOGIN_SUCCESS")).isLessThan(all.body().indexOf("LOGIN_FAILED"));
		assertThat(all.body()).contains("\"actor\":{\"type\":\"USER\",\"id\":\"" + owner.getId()
				+ "\",\"email\":\"owner@example.com\",\"displayName\":\"owner\"}")
			.contains("\"newValue\":{\"enabled\":false}")
			.contains("\"newValue\":{\"reason\":\"wrong_password\"}");

		assertThat(ownerClient.get(base + "&action=LOGIN_FAILED").body()).contains("\"totalItems\":1");
		assertThat(ownerClient.get(base + "&category=USERS").body()).contains("\"totalItems\":1")
			.contains("USER_DISABLED");
		assertThat(ownerClient.get(base + "&targetType=USER&targetId=" + manager.getId()).body())
			.contains("\"totalItems\":3");
		assertThat(ownerClient.get(base + "&from=" + start.plus(Duration.ofMinutes(1))).body())
			.contains("\"totalItems\":2");
		assertThat(ownerClient.get(base + "&to=" + start.plus(Duration.ofMinutes(1))).body())
			.contains("\"totalItems\":1");
		HttpResponse<String> page = ownerClient.get(base + "&size=2&page=1");
		assertThat(page.body()).contains("\"page\":1").contains("\"totalPages\":2").contains("LOGIN_FAILED")
			.doesNotContain("USER_DISABLED");
		assertThat(ownerClient.get("/api/audit?category=NOPE").statusCode()).isEqualTo(400);
	}

	@Test
	void onlyTheOwnerReadsTheActionLog() throws Exception {
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client manager = loggedIn("manager@example.com");

		// A manager needs the action-log.view key (not in the day-one set).
		HttpResponse<String> mine = manager.get("/api/audit");
		assertThat(mine.statusCode()).isEqualTo(403);
		assertThat(mine.body()).contains("\"error\":\"missing_permission\"");
		assertThat(manager.get("/api/audit?category=OPERATIONS").statusCode()).isEqualTo(403);

		assertThat(loggedIn("driver@example.com").get("/api/audit").statusCode()).isEqualTo(403);
		assertThat(client().get("/api/audit").statusCode()).isEqualTo(401);
	}

}
