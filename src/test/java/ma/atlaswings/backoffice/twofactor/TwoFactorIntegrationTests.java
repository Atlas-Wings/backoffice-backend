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
	void userTurnsOn2faAndThenNeedsACodeToLogIn() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("manager@example.com");

		HttpResponse<String> setup = client.post("/api/auth/2fa/setup", null);
		assertThat(setup.statusCode()).isEqualTo(200);
		assertThat(setup.body()).contains("otpauth://totp/Atlas%20Wings:manager%40example.com?secret=")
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
		HttpResponse<String> login = phone.login("manager@example.com", PASSWORD);
		assertThat(login.statusCode()).isEqualTo(200);
		assertThat(login.body()).isEqualTo("{\"status\":\"2fa_required\"}");

		// Half-done login: only the 2FA endpoints.
		HttpResponse<String> me = phone.get("/api/auth/me");
		assertThat(me.statusCode()).isEqualTo(403);
		assertThat(me.body()).contains("two_factor_pending");
		assertThat(phone.get("/api/users").statusCode()).isEqualTo(403);
		assertThat(phone.post("/api/auth/logout-all", null).statusCode()).isEqualTo(403);

		assertThat(phone.post("/api/auth/2fa/verify", json("code", "000000")).statusCode()).isEqualTo(401);
		this.clock.advance(Duration.ofSeconds(30));
		HttpResponse<String> verified = phone.post("/api/auth/2fa/verify", code(secret));
		assertThat(verified.statusCode()).isEqualTo(200);
		assertThat(verified.body()).contains("\"email\":\"manager@example.com\"");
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
		assertThat(client.get("/api/auth/me").statusCode()).isEqualTo(403);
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
			assertThat(client.post("/api/auth/2fa/verify", json("code", "000000")).statusCode()).isEqualTo(401);
		}
		HttpResponse<String> fifth = client.post("/api/auth/2fa/verify", json("code", "000000"));
		assertThat(fifth.statusCode()).isEqualTo(423);
		assertThat(fifth.body()).contains("\"error\":\"locked\"");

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
	void regeneratingBackupCodesNeedsACodeAndKillsTheOldOnes() throws Exception {
		user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		Client client = enrolled.client();

		assertThat(client.post("/api/auth/2fa/backup-codes", json("code", "000000")).statusCode()).isEqualTo(401);
		this.clock.advance(Duration.ofSeconds(30));
		HttpResponse<String> fresh = client.post("/api/auth/2fa/backup-codes", code(enrolled.secret()));
		assertThat(fresh.statusCode()).isEqualTo(200);
		List<String> newCodes = backupCodes(fresh);
		assertThat(newCodes).hasSize(10).doesNotContainAnyElementsOf(enrolled.backupCodes());

		Client other = client();
		other.login("manager@example.com", PASSWORD);
		assertThat(other.post("/api/auth/2fa/verify", json("backupCode", enrolled.backupCodes().get(0))).statusCode())
			.isEqualTo(401);
		assertThat(other.post("/api/auth/2fa/verify", json("backupCode", newCodes.get(0))).statusCode())
			.isEqualTo(200);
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
	void userTurnsOwn2faOffOnlyWhenNotRequired() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Enrolled enrolled = enroll("manager@example.com");
		this.clock.advance(Duration.ofSeconds(30));

		loggedIn("owner@example.com").put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":true}");
		HttpResponse<String> refused = enrolled.client().post("/api/auth/2fa/disable", code(enrolled.secret()));
		assertThat(refused.statusCode()).isEqualTo(409);
		assertThat(refused.body()).contains("two_factor_required");

		loggedIn("owner@example.com").put("/api/users/" + manager.getId() + "/two-factor", "{\"required\":false}");
		this.clock.advance(Duration.ofSeconds(30));
		assertThat(enrolled.client().post("/api/auth/2fa/disable", code(enrolled.secret())).statusCode())
			.isEqualTo(204);
		assertThat(client().login("manager@example.com", PASSWORD).body()).contains("\"email\":\"manager@example.com\"");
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

	private Enrolled enroll(String email) throws Exception {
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
