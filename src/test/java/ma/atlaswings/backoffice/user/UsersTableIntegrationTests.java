package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Users table: users and invites in one list, filters, sort, counts, row details, invite expiry. */
class UsersTableIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void usersAndInvitesAreOneListWithCountsPerStatus() throws Exception {
		user("owner@example.com", Role.OWNER);
		User disabled = user("dina@example.com", Role.FLEET);
		this.jdbc.update("UPDATE users SET enabled = false WHERE id = ?", disabled.getId());
		Client owner = loggedIn("owner@example.com");
		invite(owner, "old@example.com", "Old Invite", "MANAGER", null);
		this.clock.advance(Duration.ofDays(8));
		// Sessions last at most 12 hours: log in again.
		owner = loggedIn("owner@example.com");
		invite(owner, "new@example.com", "New Invite", "FLEET", "DRIVER");

		JsonNode all = json(owner.get("/api/users"));
		assertThat(all.get("totalItems").asLong()).isEqualTo(4);
		assertThat(all.get("size").asInt()).isEqualTo(20);
		assertThat(statusOf(all, "old@example.com")).isEqualTo("INVITE_EXPIRED");
		assertThat(statusOf(all, "new@example.com")).isEqualTo("INVITED");
		assertThat(statusOf(all, "dina@example.com")).isEqualTo("DISABLED");
		assertThat(statusOf(all, "owner@example.com")).isEqualTo("ACTIVE");
		assertThat(all.get("counts").toString())
			.isEqualTo("{\"INVITED\":1,\"INVITE_EXPIRED\":1,\"ACTIVE\":1,\"DISABLED\":1}");

		// Several statuses, repeated or with commas. Counts ignore the status filter.
		JsonNode invites = json(owner.get("/api/users?status=INVITED&status=INVITE_EXPIRED"));
		assertThat(emails(invites)).containsExactlyInAnyOrder("old@example.com", "new@example.com");
		assertThat(invites.get("counts").get("ACTIVE").asLong()).isEqualTo(1);
		assertThat(emails(json(owner.get("/api/users?status=INVITE_EXPIRED,DISABLED"))))
			.containsExactlyInAnyOrder("old@example.com", "dina@example.com");
		assertThat(emails(json(owner.get("/api/users?status=INVITED")))).containsExactly("new@example.com");

		// Search and role filter also change the counts.
		JsonNode search = json(owner.get("/api/users?q=invite"));
		assertThat(search.get("totalItems").asLong()).isEqualTo(2);
		assertThat(search.get("counts").toString())
			.isEqualTo("{\"INVITED\":1,\"INVITE_EXPIRED\":1,\"ACTIVE\":0,\"DISABLED\":0}");
		assertThat(json(owner.get("/api/users?role=FLEET")).get("counts").get("DISABLED").asLong()).isEqualTo(1);

		assertThat(owner.get("/api/users?status=EXPIRED").statusCode()).isEqualTo(400);
	}

	@Test
	void managerSeesOnlyFleetRowsAndCounts() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		invite(owner, "m2@example.com", "Manager Two", "MANAGER", null);
		Client manager = loggedIn("manager@example.com");
		invite(manager, "car@example.com", "Car One", "FLEET", "CAR");

		JsonNode list = json(manager.get("/api/users"));
		assertThat(emails(list)).containsExactlyInAnyOrder("driver@example.com", "car@example.com");
		assertThat(list.get("counts").toString())
			.isEqualTo("{\"INVITED\":1,\"INVITE_EXPIRED\":0,\"ACTIVE\":1,\"DISABLED\":0}");
		assertThat(loggedIn("driver@example.com").get("/api/users").statusCode()).isEqualTo(403);
	}

	@Test
	void sortsByNameByDefaultAndByEveryColumn() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User zed = user("zed@example.com", Role.MANAGER);
		User amina = user("amina@example.com", Role.FLEET);
		this.jdbc.update("UPDATE users SET display_name = 'Zed' WHERE id = ?", zed.getId());
		this.jdbc.update("UPDATE users SET display_name = 'amina' WHERE id = ?", amina.getId());
		this.jdbc.update("UPDATE users SET display_name = 'Owner' WHERE id = ?", owner.getId());
		this.jdbc.update("UPDATE users SET last_login_at = now() - interval '2 days' WHERE id = ?", zed.getId());
		this.jdbc.update("UPDATE users SET created_at = now() - interval '9 days' WHERE id = ?", amina.getId());
		Client client = loggedIn("owner@example.com");
		this.jdbc.update("UPDATE users SET last_login_at = NULL WHERE id = ?", amina.getId());
		invite(client, "bob@example.com", "Bob", "MANAGER", null);
		this.jdbc.update("UPDATE users SET enabled = false WHERE id = ?", zed.getId());

		assertThat(emails(json(client.get("/api/users"))))
			.containsExactly("amina@example.com", "bob@example.com", "owner@example.com", "zed@example.com");
		assertThat(emails(json(client.get("/api/users?sort=name&dir=desc"))))
			.containsExactly("zed@example.com", "owner@example.com", "bob@example.com", "amina@example.com");
		assertThat(emails(json(client.get("/api/users?sort=role"))))
			.containsExactly("owner@example.com", "bob@example.com", "zed@example.com", "amina@example.com");
		assertThat(emails(json(client.get("/api/users?sort=status"))))
			.containsExactly("amina@example.com", "owner@example.com", "bob@example.com", "zed@example.com");
		// Never logged in (amina, bob) stays at the end both ways.
		assertThat(emails(json(client.get("/api/users?sort=lastLogin&dir=desc"))))
			.containsExactly("owner@example.com", "zed@example.com", "amina@example.com", "bob@example.com");
		assertThat(emails(json(client.get("/api/users?sort=lastLogin"))))
			.containsExactly("zed@example.com", "owner@example.com", "amina@example.com", "bob@example.com");
		assertThat(emails(json(client.get("/api/users?sort=joined")))).first().isEqualTo("amina@example.com");
		assertThat(emails(json(client.get("/api/users?sort=joined&dir=desc")))).first().isEqualTo("bob@example.com");

		assertThat(client.get("/api/users?sort=email").statusCode()).isEqualTo(400);
		assertThat(client.get("/api/users?dir=up").statusCode()).isEqualTo(400);
	}

	@Test
	void resendingAnExpiredInviteKeepsTheSameRowWithANewLinkAndExpiry() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		String id = invite(owner, "karim@example.com", "Karim", "MANAGER", null);
		String firstToken = inviteTokenFromLastMailTo("karim@example.com");
		this.clock.advance(Duration.ofDays(7));
		// Sessions last at most 12 hours: log in again.
		owner = loggedIn("owner@example.com");

		JsonNode expired = json(owner.get("/api/users/" + id));
		assertThat(expired.get("status").asString()).isEqualTo("INVITE_EXPIRED");
		assertThat(client().get("/api/auth/invitation?token=" + firstToken).statusCode()).isEqualTo(400);

		Instant before = this.clock.instant();
		assertThat(owner.post("/api/users/" + id + "/invitation/resend", null).statusCode()).isEqualTo(204);
		Instant after = this.clock.instant();

		JsonNode renewed = json(owner.get("/api/users/" + id));
		assertThat(renewed.get("status").asString()).isEqualTo("INVITED");
		assertThat(renewed.get("inviteSentCount").asInt()).isEqualTo(2);
		assertBetween(renewed.get("inviteExpiresAt"), before.plus(Duration.ofDays(7)), after.plus(Duration.ofDays(7)));
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM users WHERE email = 'karim@example.com'",
				Integer.class)).isOne();
		String newToken = inviteTokenFromLastMailTo("karim@example.com");
		assertThat(newToken).isNotEqualTo(firstToken);
		assertThat(client().get("/api/auth/invitation?token=" + newToken).statusCode()).isEqualTo(200);
	}

	@Test
	void ownerSeesFullRowDetails() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client managerClient = client().header("X-Forwarded-For", "203.0.113.7");
		managerClient.login("manager@example.com", PASSWORD);
		Client client = loggedIn("owner@example.com");
		client.put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":true}");
		client.post("/api/users/" + manager.getId() + "/disable", null);
		client.post("/api/users/" + manager.getId() + "/enable", null);

		JsonNode details = json(client.get("/api/users/" + manager.getId() + "/details"));

		assertThat(details.get("user").get("email").asString()).isEqualTo("manager@example.com");
		assertThat(details.get("twoFactor").toString())
			.isEqualTo("{\"enabled\":false,\"required\":true,\"method\":null,\"enabledAt\":null,\"backupCodesLeft\":null}");
		assertThat(details.get("lastLogin").get("ip").asString()).isEqualTo("203.0.113.7");
		assertThat(details.get("lastLogin").get("userAgent").asString()).isEqualTo("test-browser");
		assertThat(details.get("invite").isNull()).isTrue();
		List<String> actions = new ArrayList<>();
		details.get("recentActions").forEach((entry) -> actions.add(entry.get("action").asString()));
		assertThat(actions).containsExactly("USER_ENABLED", "USER_DISABLED", "TWO_FACTOR_REQUIRED_CHANGED");
		assertThat(details.get("recentActions").get(0).get("actor").get("id").asString())
			.isEqualTo(owner.getId().toString());

		assertThat(client.get("/api/users/" + UUID.randomUUID() + "/details").statusCode()).isEqualTo(404);
	}

	@Test
	void inviteRowDetails() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		Instant beforeFirst = this.clock.instant();
		String id = invite(client, "karim@example.com", "Karim", "MANAGER", null);
		Instant afterFirst = this.clock.instant();
		this.clock.advance(Duration.ofDays(2));
		// Sessions last at most 12 hours: log in again.
		client = loggedIn("owner@example.com");
		Instant before = this.clock.instant();
		client.post("/api/users/" + id + "/invitation/resend", null);
		Instant after = this.clock.instant();

		JsonNode invite = json(client.get("/api/users/" + id + "/details")).get("invite");

		assertBetween(invite.get("firstSentAt"), beforeFirst, afterFirst);
		assertBetween(invite.get("lastSentAt"), before, after);
		assertBetween(invite.get("expiresAt"), before.plus(Duration.ofDays(7)), after.plus(Duration.ofDays(7)));
		assertThat(invite.get("expired").asBoolean()).isFalse();
		assertThat(invite.get("sentBy").get("id").asString()).isEqualTo(owner.getId().toString());
		assertThat(invite.get("timesSent").asInt()).isEqualTo(2);

		this.clock.advance(Duration.ofDays(8));
		// Sessions last at most 12 hours: log in again.
		client = loggedIn("owner@example.com");
		assertThat(json(client.get("/api/users/" + id + "/details")).get("invite").get("expired").asBoolean()).isTrue();
	}

	@Test
	void managersDoNotGetDeviceIpOrBackupCodes() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		client().header("X-Forwarded-For", "203.0.113.9").login("driver@example.com", PASSWORD);
		Client manager = loggedIn("manager@example.com");
		manager.post("/api/users/" + driver.getId() + "/disable", null);

		JsonNode details = json(manager.get("/api/users/" + driver.getId() + "/details"));

		assertThat(details.get("lastLogin").get("at").isNull()).isFalse();
		assertThat(details.get("lastLogin").get("ip").isNull()).isTrue();
		assertThat(details.get("lastLogin").get("userAgent").isNull()).isTrue();
		assertThat(details.get("twoFactor").get("backupCodesLeft").isNull()).isTrue();
		details.get("recentActions").forEach((entry) -> {
			assertThat(entry.get("clientIp").isNull()).isTrue();
			assertThat(entry.get("userAgent").isNull()).isTrue();
		});
		User other = user("other-manager@example.com", Role.MANAGER);
		assertThat(manager.get("/api/users/" + other.getId() + "/details").statusCode()).isEqualTo(404);
	}

	@Test
	void ownerSwitchesTwoFactorRequiredFromTheTable() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		Client client = loggedIn("owner@example.com");
		Client manager = loggedIn("manager@example.com");

		assertThat(manager.put("/api/users/" + driver.getId() + "/two-factor", "{\"required\":true}").statusCode())
			.isEqualTo(403);
		assertThat(client.put("/api/users/" + driver.getId() + "/two-factor", "{\"required\":true}").statusCode())
			.isEqualTo(200);

		JsonNode row = null;
		for (JsonNode item : json(client.get("/api/users")).get("items")) {
			if (item.get("email").asString().equals("driver@example.com")) {
				row = item;
			}
		}
		assertThat(row).isNotNull();
		assertThat(row.get("twoFactorRequired").asBoolean()).isTrue();
		assertThat(row.get("twoFactorEnabled").asBoolean()).isFalse();
		assertThat(this.jdbc.queryForList("""
				SELECT actor_id::text || ' ' || old_value::text || ' ' || new_value::text FROM audit_log
				WHERE action = 'TWO_FACTOR_REQUIRED_CHANGED' AND target_id = ?""", String.class,
				driver.getId().toString()))
			.containsExactly(owner.getId() + " {\"required\": false} {\"required\": true}");
	}

	private String invite(Client client, String email, String name, String role, String fleetType) throws Exception {
		HttpResponse<String> response = client.post("/api/users/invitations",
				InvitationIntegrationTests.invite(email, role, fleetType));
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		String id = JSON.readTree(response.body()).get("id").asString();
		this.jdbc.update("UPDATE users SET display_name = ? WHERE id = ?::uuid", name, id);
		return id;
	}

	/** Stored times are cut to microseconds, so allow 1 ms before. */
	private static void assertBetween(JsonNode value, Instant from, Instant to) {
		Instant at = Instant.parse(value.asString());
		assertThat(at).isAfterOrEqualTo(from.minusMillis(1)).isBeforeOrEqualTo(to);
	}

	private static JsonNode json(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static List<String> emails(JsonNode page) {
		List<String> emails = new ArrayList<>();
		page.get("items").forEach((item) -> emails.add(item.get("email").asString()));
		return emails;
	}

	private static String statusOf(JsonNode page, String email) {
		for (JsonNode item : page.get("items")) {
			if (item.get("email").asString().equals(email)) {
				return item.get("status").asString();
			}
		}
		throw new AssertionError("No row for " + email);
	}

}
