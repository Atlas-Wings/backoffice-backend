package ma.atlaswings.backoffice.twofactor;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

/** ACC-11..14: authenticator app, required per user, backup codes, reset by the OWNER. */
class TwoFactorIntegrationTests extends IntegrationTestBase {

	private static final Pattern SECRET = Pattern.compile("\"secret\":\"([A-Z2-7]+)\"");

	private static final Pattern CODES = Pattern.compile("\"backupCodes\":\\[([^\\]]*)\\]");

	@Autowired
	private SecretCipher cipher;

	@Test
	void ownerTurnsOn2faAndThenNeedsACodeToLogIn() throws Exception {
		User manager = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> setup = client.post("/api/auth/2fa/setup", null);
		assertThat(setup.statusCode()).isEqualTo(200);
		assertThat(setup.body()).contains("otpauth://totp/Atlas%20Wings:owner%40example.com?secret=")
			.contains("issuer=Atlas%20Wings")
			.contains("\"qrCode\":\"data:image/svg+xml;base64,");
		String secret = secret(setup);
		// Nothing is on until confirm.
		assertThat(client.get("/api/auth/me").body()).contains("\"twoFactorEnabled\":false");

		HttpResponse<String> confirm = client.post("/api/auth/2fa/confirm", code(secret));
		assertThat(confirm.statusCode()).isEqualTo(200);
		assertThat(backupCodes(confirm)).hasSize(10).allMatch((c) -> c.matches("[a-z2-9]{4}-[a-z2-9]{4}"));
		assertThat(client.get("/api/auth/me").body()).contains("\"twoFactorEnabled\":true");

		// The secret is stored encrypted.
		String stored = this.jdbc.queryForObject("SELECT totp_secret FROM users WHERE id = ?", String.class,
				manager.getId());
		assertThat(stored).doesNotContain(secret);
		assertThat(Totp.base32(this.cipher.decrypt(stored))).isEqualTo(secret);

		Client phone = client();
		HttpResponse<String> login = phone.login("owner@example.com", PASSWORD);
		assertThat(login.statusCode()).isEqualTo(200);
		assertThat(login.body()).isEqualTo("{\"status\":\"2fa_required\"}");

		// Half-done login: only the 2FA endpoints.
		HttpResponse<String> me = phone.get("/api/auth/me");
		assertThat(me.statusCode()).isEqualTo(403);
		assertThat(me.body()).isEqualTo("{\"error\":\"two_factor_pending\",\"message\":\"Finish the two-factor step first\","
				+ "\"status\":\"2fa_required\"}");
		assertThat(phone.get("/api/users").statusCode()).isEqualTo(403);
		assertThat(phone.post("/api/auth/logout-all", null).statusCode()).isEqualTo(403);

		assertThat(phone.post("/api/auth/2fa/verify", json("code", "000000")).statusCode()).isEqualTo(401);
		this.clock.advance(Duration.ofSeconds(30));
		HttpResponse<String> verified = phone.post("/api/auth/2fa/verify", code(secret));
		assertThat(verified.statusCode()).isEqualTo(200);
		assertThat(verified.body()).contains("\"email\":\"owner@example.com\"");
		assertThat(phone.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(phone.get("/api/users").statusCode()).isEqualTo(200);
	}

	@Test
	void requiredButNotSetUpGoesThroughSetupAtLogin() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		HttpResponse<String> required = loggedIn("owner@example.com").put("/api/users/" + manager.getId() + "/two-factor",
				"{\"required\":true}");
		assertThat(required.statusCode()).isEqualTo(200);
		assertThat(required.body()).contains("\"twoFactorRequired\":true").contains("\"twoFactorEnabled\":false");

		Client client = client();
		HttpResponse<String> login = client.login("manager@example.com", PASSWORD);
		assertThat(login.body()).isEqualTo("{\"status\":\"2fa_setup_required\"}");
		HttpResponse<String> me = client.get("/api/auth/me");
		assertThat(me.statusCode()).isEqualTo(403);
		assertThat(me.body()).contains("\"error\":\"two_factor_pending\"").contains("\"status\":\"2fa_setup_required\"");
		assertThat(client.post("/api/auth/2fa/verify", json("code", "123456")).statusCode()).isEqualTo(409);

		String secret = secret(client.post("/api/auth/2fa/setup", null));
		HttpResponse<String> confirm = client.post("/api/auth/2fa/confirm", code(secret));
		assertThat(confirm.statusCode()).isEqualTo(200);
		assertThat(backupCodes(confirm)).hasSize(10);
		assertThat(confirm.body()).contains("\"user\":{").contains("\"twoFactorEnabled\":true");
		// The login is done.
		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(owner.getId()).isNotNull();
	}

	@Test
	void backupCodeWorksOnce() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		String backup = enrolled.backupCodes().get(3);

		Client first = client();
		first.login("manager@example.com", PASSWORD);
		assertThat(first.post("/api/auth/2fa/verify", json("backupCode", backup.toUpperCase())).statusCode())
			.isEqualTo(200);

		Client second = client();
		second.login("manager@example.com", PASSWORD);
		assertThat(second.post("/api/auth/2fa/verify", json("backupCode", backup)).statusCode()).isEqualTo(401);
		assertThat(second.post("/api/auth/2fa/verify", json("backupCode", enrolled.backupCodes().get(4)))
			.statusCode()).isEqualTo(200);
	}

	@Test
	void wrongCodesCountTowardTheLock() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client client = client();
		client.login("manager@example.com", PASSWORD);

		for (int i = 0; i < 4; i++) {
			// A backup code counts too.
			String wrong = (i == 2) ? json("backupCode", "aaaa-bbbb") : json("code", "000000");
			HttpResponse<String> response = client.post("/api/auth/2fa/verify", wrong);
			assertThat(response.statusCode()).isEqualTo(401);
			assertThat(response.body()).contains("\"error\":\"invalid_code\"").contains("\"attemptsLeft\":" + (4 - i));
		}
		HttpResponse<String> fifth = client.post("/api/auth/2fa/verify", json("code", "000000"));
		assertThat(fifth.statusCode()).isEqualTo(423);
		assertThat(fifth.body()).contains("\"error\":\"locked\"").contains("\"retryAfterSeconds\":")
			.doesNotContain("attemptsLeft");

		this.clock.advance(Duration.ofSeconds(30));
		assertThat(client.post("/api/auth/2fa/verify", code(enrolled.secret())).statusCode()).isEqualTo(423);
		assertThat(client().login("manager@example.com", PASSWORD).statusCode()).isEqualTo(423);
	}

	@Test
	void aCodeCannotBeUsedTwiceAndDriftIsOneStep() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		this.clock.advance(Duration.ofSeconds(60));

		String now = code(enrolled.secret());
		Client a = client();
		a.login("manager@example.com", PASSWORD);
		assertThat(a.post("/api/auth/2fa/verify", now).statusCode()).isEqualTo(200);
		Client b = client();
		b.login("manager@example.com", PASSWORD);
		assertThat(b.post("/api/auth/2fa/verify", now).statusCode()).isEqualTo(401);

		// A code from the step before still works (clock drift), two steps before does not.
		this.clock.advance(Duration.ofSeconds(90));
		Client c = client();
		c.login("manager@example.com", PASSWORD);
		assertThat(c.post("/api/auth/2fa/verify", codeAt(enrolled.secret(), -2)).statusCode()).isEqualTo(401);
		assertThat(c.post("/api/auth/2fa/verify", codeAt(enrolled.secret(), -1)).statusCode()).isEqualTo(200);
	}

	@Test
	void regeneratingBackupCodesNeedsThePasswordAndACodeAndKillsTheOldOnes() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client client = enrolled.client();
		String path = "/api/auth/2fa/backup-codes";

		HttpResponse<String> wrongPassword = client.post(path, withPassword(code(enrolled.secret()), "wrong-pass-1"));
		assertThat(wrongPassword.statusCode()).isEqualTo(403);
		assertThat(wrongPassword.body()).contains("\"error\":\"invalid_password\"").contains("\"attemptsLeft\":4");
		assertThat(client.post(path, code(enrolled.secret())).statusCode()).isEqualTo(400);
		HttpResponse<String> wrongCode = client.post(path, withPassword(json("code", "000000"), PASSWORD));
		assertThat(wrongCode.statusCode()).isEqualTo(401);
		assertThat(wrongCode.body()).contains("\"error\":\"invalid_code\"");
		this.clock.advance(Duration.ofSeconds(30));
		HttpResponse<String> fresh = client.post(path, withPassword(code(enrolled.secret()), PASSWORD));
		assertThat(fresh.statusCode()).isEqualTo(200);
		List<String> newCodes = backupCodes(fresh);
		assertThat(newCodes).hasSize(10).doesNotContainAnyElementsOf(enrolled.backupCodes());

		// Logged, never with the password.
		assertThat(events(manager)).contains("BACKUP_CODES_REGENERATED");
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE actor_id = ? AND (coalesce(old_value::text, '') LIKE ? "
						+ "OR coalesce(new_value::text, '') LIKE ?)",
				Integer.class, manager.getId(), "%" + PASSWORD + "%", "%" + PASSWORD + "%"))
			.isZero();

		Client other = client();
		other.login("manager@example.com", PASSWORD);
		assertThat(other.post("/api/auth/2fa/verify", json("backupCode", enrolled.backupCodes().get(0))).statusCode())
			.isEqualTo(401);
		assertThat(other.post("/api/auth/2fa/verify", json("backupCode", newCodes.get(0))).statusCode())
			.isEqualTo(200);
	}

	@Test
	void wrongPasswordsForBackupCodesLockLikeLogin() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client client = enrolled.client();
		String path = "/api/auth/2fa/backup-codes";

		for (int i = 1; i <= 4; i++) {
			assertThat(client.post(path, withPassword(code(enrolled.secret()), "wrong-" + i)).statusCode())
				.isEqualTo(403);
		}
		HttpResponse<String> locked = client.post(path, withPassword(code(enrolled.secret()), "wrong-5"));
		assertThat(locked.statusCode()).isEqualTo(423);
		assertThat(locked.body()).contains("\"error\":\"locked\"");
		// Even the right password waits for the lock to end.
		assertThat(client.post(path, withPassword(code(enrolled.secret()), PASSWORD)).statusCode()).isEqualTo(423);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM backup_codes WHERE used_at IS NULL", Integer.class))
			.isEqualTo(10);
	}

	@Test
	void onlyTheOwnerTurnsRequiredOnAndOff() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		User driver = user("driver@example.com", Role.FLEET);
		Client manager = loggedIn("manager@example.com");

		assertThat(manager.put("/api/users/" + driver.getId() + "/two-factor", "{\"required\":true}").statusCode())
			.isEqualTo(403);
		assertThat(loggedIn("driver@example.com").put("/api/users/" + driver.getId() + "/two-factor",
				"{\"required\":true}").statusCode()).isEqualTo(403);

		Client ownerClient = loggedIn("owner@example.com");
		assertThat(ownerClient.put("/api/users/" + owner.getId() + "/two-factor", "{\"required\":true}").body())
			.contains("\"twoFactorRequired\":true");
		assertThat(ownerClient.put("/api/users/" + driver.getId() + "/two-factor", "{\"required\":true}")
			.statusCode()).isEqualTo(200);
		assertThat(ownerClient.put("/api/users/" + driver.getId() + "/two-factor", "{\"required\":false}").body())
			.contains("\"twoFactorRequired\":false");
	}

	@Test
	void ownerResetsAnotherUsers2fa() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		user("m2@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client ownerClient = loggedIn("owner@example.com");
		ownerClient.put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":true}");

		assertThat(loggedIn("m2@example.com").post("/api/users/" + manager.getId() + "/two-factor/reset", null)
			.statusCode()).isEqualTo(403);
		assertThat(ownerClient.post("/api/users/" + owner.getId() + "/two-factor/reset", null).statusCode())
			.isEqualTo(403);

		HttpResponse<String> reset = ownerClient.post("/api/users/" + manager.getId() + "/two-factor/reset", null);
		assertThat(reset.statusCode()).isEqualTo(200);
		assertThat(reset.body()).contains("\"twoFactorEnabled\":false");
		assertThat(enrolled.client().get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(manager)).isZero();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM backup_codes WHERE user_id = ?", Integer.class,
				manager.getId())).isZero();
		assertThat(client().login("manager@example.com", PASSWORD).body())
			.isEqualTo("{\"status\":\"2fa_setup_required\"}");
	}

	@Test
	void usersCannotTurnTheirOwn2faOnOrOff() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");

		HttpResponse<String> off = enrolled.client().post("/api/auth/2fa/disable",
				withPassword(code(enrolled.secret()), PASSWORD));
		assertThat(off.statusCode()).isEqualTo(403);
		assertThat(off.body()).contains("\"error\":\"two_factor_managed_by_owner\"");
		assertThat(this.jdbc.queryForObject("SELECT two_factor_enabled_at IS NOT NULL FROM users WHERE email = ?",
				Boolean.class, "manager@example.com"))
			.isTrue();

		// Not required by the owner: no setup either.
		user("driver@example.com", Role.FLEET);
		Client driver = loggedIn("driver@example.com");
		HttpResponse<String> setup = driver.post("/api/auth/2fa/setup", null);
		assertThat(setup.statusCode()).isEqualTo(403);
		assertThat(setup.body()).contains("\"error\":\"two_factor_managed_by_owner\"");
		assertThat(driver.post("/api/auth/2fa/confirm", json("code", "123456")).body())
			.contains("\"error\":\"two_factor_managed_by_owner\"");
		// New backup codes still work for an enrolled user (password + code).
		assertThat(enrolled.client()
			.post("/api/auth/2fa/backup-codes", withPassword(code(enrolled.secret()), PASSWORD))
			.statusCode()).isEqualTo(200);
	}

	@Test
	void ownerTurningTwoFactorOnEndsTheUsersSessionsAndForcesSetup() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client managerLaptop = loggedIn("manager@example.com");
		Client managerPhone = loggedIn("manager@example.com");
		Client ownerClient = loggedIn("owner@example.com");

		assertThat(ownerClient.put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":true}").statusCode())
			.isEqualTo(200);

		assertThat(managerLaptop.get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(managerPhone.get("/api/me").statusCode()).isEqualTo(401);
		assertThat(sessionCount(manager)).isZero();

		// The next login: only the forced setup works.
		Client login = client();
		assertThat(login.login("manager@example.com", PASSWORD).body()).isEqualTo("{\"status\":\"2fa_setup_required\"}");
		for (String path : List.of("/api/auth/me", "/api/me", "/api/me/preferences", "/api/me/sessions",
				"/api/me/sign-ins?from=2026-01-01&to=2026-12-31", "/api/users", "/api/audit",
				"/api/fleet/trips", "/api/config/categories")) {
			assertThat(login.get(path).statusCode()).as(path).isEqualTo(403);
		}
		assertThat(login.post("/api/auth/2fa/backup-codes", withPassword(json("code", "123456"), PASSWORD))
			.statusCode()).isEqualTo(403);
		assertThat(login.post("/api/me/sessions/sign-out-others", null).statusCode()).isEqualTo(403);
		String secret = secret(login.post("/api/auth/2fa/setup", null));
		HttpResponse<String> confirm = login.post("/api/auth/2fa/confirm", code(secret));
		assertThat(confirm.statusCode()).isEqualTo(200);
		assertThat(login.get("/api/auth/me").statusCode()).isEqualTo(200);

		// The owner turning it on for themself keeps their own session.
		assertThat(ownerClient.put("/api/users/" + owner.getId() + "/two-factor", "{\"required\":true}").statusCode())
			.isEqualTo(200);
		assertThat(ownerClient.get("/api/auth/me").statusCode()).isEqualTo(200);
	}

	@Test
	void ownerTurnsOwn2faOffWithPasswordAndCode() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Enrolled enrolled = enroll("owner@example.com");
		Client client = enrolled.client();
		String path = "/api/auth/2fa/disable";

		HttpResponse<String> wrongPassword = client.post(path, withPassword(code(enrolled.secret()), "wrong-pass-1"));
		assertThat(wrongPassword.statusCode()).isEqualTo(403);
		assertThat(wrongPassword.body()).contains("\"error\":\"invalid_password\"");
		HttpResponse<String> wrongCode = client.post(path, withPassword(json("code", "000000"), PASSWORD));
		assertThat(wrongCode.statusCode()).isEqualTo(401);
		assertThat(wrongCode.body()).contains("\"error\":\"invalid_code\"");
		assertThat(client.post(path, code(enrolled.secret())).statusCode()).isEqualTo(400);

		this.clock.advance(Duration.ofSeconds(30));
		assertThat(client.post(path, withPassword(code(enrolled.secret()), PASSWORD)).statusCode()).isEqualTo(204);
		assertThat(client().login("owner@example.com", PASSWORD).body()).contains("\"email\":\"owner@example.com\"");
		assertThat(events(owner)).contains("TWO_FACTOR_DISABLED");
	}

	@Test
	void ownerTurningTwoFactorOffRemovesIt() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client ownerClient = loggedIn("owner@example.com");
		ownerClient.put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":true}");
		assertThat(client().login("manager@example.com", PASSWORD).body()).isEqualTo("{\"status\":\"2fa_required\"}");

		HttpResponse<String> off = ownerClient.put("/api/users/" + manager.getId() + "/two-factor",
				"{\"required\":false}");

		assertThat(off.statusCode()).isEqualTo(200);
		// OFF does not end the sessions they already have.
		assertThat(enrolled.client().get("/api/auth/me").statusCode()).isEqualTo(200);
		assertThat(off.body()).contains("\"twoFactorRequired\":false").contains("\"twoFactorEnabled\":false");
		// Password only now: a full login, no code asked.
		HttpResponse<String> login = client().login("manager@example.com", PASSWORD);
		assertThat(login.statusCode()).isEqualTo(200);
		assertThat(login.body()).contains("\"email\":\"manager@example.com\"").doesNotContain("2fa_");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM backup_codes WHERE user_id = ?", Integer.class,
				manager.getId())).isZero();
		assertThat(this.jdbc.queryForObject("SELECT totp_secret IS NULL AND totp_pending_secret IS NULL "
				+ "AND two_factor_enabled_at IS NULL FROM users WHERE id = ?", Boolean.class, manager.getId()))
			.isTrue();
		assertThat(client().post("/api/auth/2fa/verify", json("backupCode", enrolled.backupCodes().get(0))).statusCode())
			.isNotEqualTo(200);
		assertThat(events(manager)).containsSubsequence("TWO_FACTOR_REQUIRED_CHANGED", "TWO_FACTOR_RESET");
		assertThat(this.jdbc.queryForObject("""
				SELECT actor_id::text || ' ' || new_value::text FROM audit_log
				WHERE action = 'TWO_FACTOR_RESET' AND target_id = ?""", String.class, manager.getId().toString()))
			.isEqualTo(owner.getId() + " {\"reason\": \"two_factor_turned_off\"}");

		// Turning it OFF again when nothing is set up changes nothing more.
		ownerClient.put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":false}");
		assertThat(events(manager).stream().filter("TWO_FACTOR_RESET"::equals).count()).isEqualTo(1);
	}

	@Test
	void halfDoneLoginEndsAfter10Minutes() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client client = client();
		client.login("manager@example.com", PASSWORD);

		this.clock.advance(Duration.ofMinutes(10));

		assertThat(client.post("/api/auth/2fa/verify", code(enrolled.secret())).statusCode()).isEqualTo(401);
	}

	@Test
	void setupSecretExpiresAfter10Minutes() throws Exception {
		User manager = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		String oldSecret = secret(client.post("/api/auth/2fa/setup", null));
		this.clock.advance(Duration.ofMinutes(10));
		HttpResponse<String> expired = client.post("/api/auth/2fa/confirm", code(oldSecret));
		assertThat(expired.statusCode()).isEqualTo(409);
		assertThat(expired.body()).contains("\"error\":\"setup_expired\"");
		// The old secret is gone: it cannot be confirmed any more.
		assertThat(client.post("/api/auth/2fa/confirm", code(oldSecret)).body()).contains("\"error\":\"setup_missing\"");
		assertThat(this.jdbc.queryForObject("SELECT totp_pending_secret FROM users WHERE id = ?", String.class,
				manager.getId()))
			.isNull();

		// A new setup gets a fresh 10 minutes.
		String newSecret = secret(client.post("/api/auth/2fa/setup", null));
		this.clock.advance(Duration.ofMinutes(9));
		assertThat(client.post("/api/auth/2fa/confirm", code(newSecret)).statusCode()).isEqualTo(200);
	}

	/**
	 * Sets up 2FA for this user. Option B: a user sets it up only when the owner requires it
	 * (the forced setup at login); the OWNER may always.
	 */
	private Enrolled enroll(String email) throws Exception {
		this.jdbc.update("UPDATE users SET two_factor_required = true WHERE email = ? AND role <> 'OWNER'", email);
		Client client = loggedIn(email);
		String secret = secret(client.post("/api/auth/2fa/setup", null));
		List<String> codes = backupCodes(client.post("/api/auth/2fa/confirm", code(secret)));
		// The next code must come from a later step (a code cannot be used twice).
		this.clock.advance(Duration.ofSeconds(30));
		return new Enrolled(client, secret, codes);
	}

	private String code(String secret) {
		return codeAt(secret, 0);
	}

	/** Adds the password to a {"code":...} body. */
	private static String withPassword(String codeJson, String password) {
		return codeJson.substring(0, codeJson.length() - 1) + ",\"password\":\"" + password + "\"}";
	}

	private String codeAt(String secret, int stepOffset) {
		long step = Math.floorDiv(this.clock.millis() / 1000, Totp.PERIOD_SECONDS) + stepOffset;
		return json("code", Totp.code(Totp.fromBase32(secret), step));
	}

	private static String secret(HttpResponse<String> setup) {
		Matcher matcher = SECRET.matcher(setup.body());
		assertThat(matcher.find()).as(setup.body()).isTrue();
		return matcher.group(1);
	}

	private static List<String> backupCodes(HttpResponse<String> response) {
		Matcher matcher = CODES.matcher(response.body());
		assertThat(matcher.find()).as(response.body()).isTrue();
		List<String> codes = new ArrayList<>();
		for (String part : matcher.group(1).split(",")) {
			codes.add(part.replace("\"", ""));
		}
		return codes;
	}

	private record Enrolled(Client client, String secret, List<String> backupCodes) {
	}

}
