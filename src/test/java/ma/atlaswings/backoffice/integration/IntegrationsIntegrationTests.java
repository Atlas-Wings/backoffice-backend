package ma.atlaswings.backoffice.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Settings › Integrations (design/batch-15/integrations-contract.md): owner only, encrypted keys, one active per
 * kind, the owner's password for changes, the test, and the services using the active key (env fallback). All
 * values here are made up (never real keys).
 */
class IntegrationsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String STRIPE_A = "sk_test_madeUpForTestsAAAA1111";

	private static final String STRIPE_B = "sk_live_madeUpForTestsBBBB2222";

	@BeforeEach
	void owner() {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
	}

	@Test
	void onlyTheOwnerSeesOrChangesKeys() throws Exception {
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/integrations/services").statusCode()).isEqualTo(403);
		assertThat(manager.get("/api/integrations/keys?service=stripe").statusCode()).isEqualTo(403);
		assertThat(manager.post("/api/integrations/keys", add("stripe", "secret_key", "Main", STRIPE_A, null, PASSWORD))
			.statusCode()).isEqualTo(403);
		assertThat(client().get("/api/integrations/keys?service=stripe").statusCode()).isEqualTo(401);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM integration_keys", Integer.class)).isZero();

		assertThat(manager.get("/api/integrations/services/stripe/logo").statusCode()).isEqualTo(403);
		Client owner = loggedIn("owner@example.com");
		JsonNode services = ok(owner.get("/api/integrations/services"));
		assertThat(services.get(0).get("service").asString()).isEqualTo("stripe");
		// Logos: fetched live from the service's website (not called here: no network in tests); unknown = 404.
		assertThat(services.get(0).get("logoUrl").asString()).startsWith("/api/integrations/services/stripe/logo?v=");
		assertThat(services.get(4).get("logoUrl").asString()).startsWith("/api/integrations/services/whatsapp/logo");
		assertThat(owner.get("/api/integrations/services/paypal/logo").statusCode()).isEqualTo(404);
		assertThat(services.get(0).get("kinds")).hasSize(3);
		assertThat(services.get(0).get("kinds").get(2).get("secret").asBoolean()).isFalse(); // publishable
	}

	@Test
	void keysAreEncryptedNeverShownAndOneIsOnPerKind() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Wrong password: nothing saved, the try counts.
		HttpResponse<String> wrong = owner.post("/api/integrations/keys",
				add("stripe", "secret_key", "Test main", STRIPE_A, null, "wrong-password"));
		assertThat(wrong.statusCode()).isEqualTo(403);
		assertThat(wrong.body()).contains("invalid_password", "\"attemptsLeft\":4");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM integration_keys", Integer.class)).isZero();

		// The first key of a kind is on; tested right away; only the last 4 characters come back.
		HttpResponse<String> first = owner.post("/api/integrations/keys",
				add("stripe", "secret_key", "Test main", STRIPE_A, null, PASSWORD));
		assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
		assertThat(first.body()).doesNotContain(STRIPE_A).doesNotContain("madeUp");
		JsonNode a = JSON.readTree(first.body());
		assertThat(a.get("last4").asString()).isEqualTo("1111");
		assertThat(a.get("active").asBoolean()).isTrue();
		assertThat(a.get("mode").asString()).isEqualTo("test");
		assertThat(a.get("kindLabel").asString()).isEqualTo("Secret key");
		assertThat(a.get("lastTest").get("ok").asBoolean()).isTrue();
		assertThat(a.get("updatedBy").get("id").asString()).isNotBlank();
		assertThat(this.keyChecker.checked).containsExactly("stripe.secret_key=" + STRIPE_A);
		// Encrypted at rest; the audit log never holds the value.
		assertThat(this.jdbc.queryForObject("SELECT value_enc FROM integration_keys", String.class))
			.doesNotContain("madeUp").doesNotContain("sk_test");
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action LIKE 'INTEGRATION_KEY_%' AND new_value::text LIKE '%madeUp%'",
				Integer.class)).isZero();
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'INTEGRATION_KEY_ADDED' AND new_value ->> 'last4' = '1111'",
				Integer.class)).isEqualTo(1);

		// A second key is off unless asked; turning it on turns the first off.
		JsonNode b = created(owner.post("/api/integrations/keys",
				add("stripe", "secret_key", "Live main", STRIPE_B, null, PASSWORD)));
		assertThat(b.get("active").asBoolean()).isFalse();
		assertThat(b.get("mode").asString()).isEqualTo("live");
		assertThat(owner.post("/api/integrations/keys/" + b.get("id").asString() + "/activate", password("nope"))
			.statusCode()).isEqualTo(403);
		JsonNode on = ok(owner.post("/api/integrations/keys/" + b.get("id").asString() + "/activate", password(PASSWORD)));
		assertThat(on.get("active").asBoolean()).isTrue();
		JsonNode list = ok(owner.get("/api/integrations/keys?service=stripe"));
		assertThat(list).hasSize(2);
		assertThat(list.get(0).get("name").asString()).isEqualTo("Live main"); // by name
		assertThat(list.get(0).get("active").asBoolean()).isTrue();
		assertThat(list.get(1).get("active").asBoolean()).isFalse();
		assertThat(list.toString()).doesNotContain("madeUp");
		// A new key sent as active takes over too.
		JsonNode c = created(owner.post("/api/integrations/keys",
				add("stripe", "secret_key", "Restricted", "rk_test_madeUpForTestsCCCC3333", true, PASSWORD)));
		assertThat(c.get("active").asBoolean()).isTrue();
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM integration_keys WHERE service = 'stripe' AND kind = 'secret_key' AND active",
				Integer.class)).isEqualTo(1);
		// Other kinds are not touched: the first webhook secret is on as well.
		assertThat(created(owner.post("/api/integrations/keys",
				add("stripe", "webhook_secret", "Webhook", "whsec_madeUpForTests4444", null, PASSWORD))).get("active")
			.asBoolean()).isTrue();

		// Off: no key of the kind on (the env is used).
		JsonNode off = ok(owner.post("/api/integrations/keys/" + c.get("id").asString() + "/deactivate",
				password(PASSWORD)));
		assertThat(off.get("active").asBoolean()).isFalse();
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM integration_keys WHERE service = 'stripe' AND kind = 'secret_key' AND active",
				Integer.class)).isZero();
	}

	@Test
	void replaceRenameTestAndRemove() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode key = created(owner.post("/api/integrations/keys",
				add("resend", "api_key", "December", "re_madeUpForTests_bad_5555", null, PASSWORD)));
		String id = key.get("id").asString();
		assertThat(key.get("lastTest").get("ok").asBoolean()).isFalse();
		assertThat(key.get("lastTest").get("message").asString()).contains("refused");
		assertThat(key.has("mode")).isFalse();

		// Replace: new last 4, tested again.
		HttpResponse<String> bad = owner.put("/api/integrations/keys/" + id + "/value",
				"{\"value\":\"sk_test_notResend123\",\"password\":\"" + PASSWORD + "\"}");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("value: a Resend API key starts with re_");
		JsonNode replaced = ok(owner.put("/api/integrations/keys/" + id + "/value",
				"{\"value\":\"re_madeUpForTests_good_6666\",\"password\":\"" + PASSWORD + "\"}"));
		assertThat(replaced.get("last4").asString()).isEqualTo("6666");
		assertThat(replaced.get("lastTest").get("ok").asBoolean()).isTrue();
		assertThat(replaced.get("active").asBoolean()).isTrue();

		// Rename: no password needed; the name is unique per kind.
		JsonNode renamed = ok(owner.patch("/api/integrations/keys/" + id, "{\"name\":\"  January   key \"}"));
		assertThat(renamed.get("name").asString()).isEqualTo("January key");
		created(owner.post("/api/integrations/keys", add("resend", "api_key", "Spare", "re_madeUpForTests_7777", null,
				PASSWORD)));
		assertThat(owner.patch("/api/integrations/keys/" + id, "{\"name\":\"spare\"}").body())
			.contains("name: already used for this kind");

		// Test on click.
		this.keyChecker.reset();
		JsonNode tested = ok(owner.post("/api/integrations/keys/" + id + "/test", ""));
		assertThat(tested.get("lastTest").get("ok").asBoolean()).isTrue();
		assertThat(this.keyChecker.checked).containsExactly("resend.api_key=re_madeUpForTests_good_6666");

		// Remove (password), then 404.
		assertThat(owner.post("/api/integrations/keys/" + id + "/remove", password("nope")).statusCode()).isEqualTo(403);
		assertThat(owner.post("/api/integrations/keys/" + id + "/remove", password(PASSWORD)).statusCode())
			.isEqualTo(204);
		assertThat(owner.post("/api/integrations/keys/" + id + "/test", "").statusCode()).isEqualTo(404);
		assertThat(ok(owner.get("/api/integrations/keys?service=resend"))).hasSize(1);
		assertThat(this.jdbc.queryForList("SELECT action FROM audit_log WHERE action LIKE 'INTEGRATION_KEY_%'",
				String.class)).contains("INTEGRATION_KEY_ADDED", "INTEGRATION_KEY_REPLACED", "INTEGRATION_KEY_RENAMED",
						"INTEGRATION_KEY_TESTED", "INTEGRATION_KEY_REMOVED");
	}

	@Test
	void badInputGivesReasons() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> bad = owner.post("/api/integrations/keys",
				add("stripe", "secret_key", "", "pk_test_wrongKindOfKey", null, PASSWORD));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_key", "name: 1 to 80 characters",
				"value: a Stripe secret key starts with sk_test_, sk_live_, rk_test_ or rk_live_");
		assertThat(owner.post("/api/integrations/keys", add("paypal", "api_key", "X", "abcdefgh1", null, PASSWORD))
			.body()).contains("service: one of stripe, resend, maps, turnstile, whatsapp");
		assertThat(owner.post("/api/integrations/keys", add("maps", "api_key", "X", "AIzaMadeUp1", null, PASSWORD))
			.body()).contains("kind: one of browser_key, server_key");
		assertThat(owner.post("/api/integrations/keys", add("turnstile", "site_key", "X", "short", null, PASSWORD))
			.body()).contains("value: 8 to 500 characters, no spaces");
		created(owner.post("/api/integrations/keys", add("maps", "browser_key", "Web", "AIzaMadeUpForTests8888", null,
				PASSWORD)));
		assertThat(owner.post("/api/integrations/keys", add("maps", "browser_key", "WEB", "AIzaMadeUpForTests9999", null,
				PASSWORD)).body()).contains("name: already used for this kind");
		assertThat(owner.get("/api/integrations/keys?service=nope").body()).contains("service: one of");
		assertThat(owner.post("/api/integrations/keys/00000000-0000-4000-8000-000000000000/activate", password(PASSWORD))
			.statusCode()).isEqualTo(404);
	}

	@Test
	void servicesUseTheActiveKeyElseTheEnv() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Public keys: none yet.
		JsonNode none = ok(client().get("/api/public/keys"));
		assertThat(none.get("turnstileSiteKey").isNull()).isTrue();
		assertThat(none.get("mapsBrowserKey").isNull()).isTrue();
		created(owner.post("/api/integrations/keys", add("turnstile", "site_key", "Login", "0x4AAAAMadeUpSiteKey", null,
				PASSWORD)));
		created(owner.post("/api/integrations/keys", add("maps", "browser_key", "Forms", "AIzaMadeUpBrowserKey1", null,
				PASSWORD)));
		JsonNode keys = ok(client().get("/api/public/keys"));
		assertThat(keys.get("turnstileSiteKey").asString()).isEqualTo("0x4AAAAMadeUpSiteKey");
		assertThat(keys.get("mapsBrowserKey").asString()).isEqualTo("AIzaMadeUpBrowserKey1");

		// The login bot check: Cloudflare's always-fail test secret on → logins fail; off → the env secret again.
		JsonNode secret = created(owner.post("/api/integrations/keys", add("turnstile", "secret_key", "Always fails",
				"2x0000000000000000000000000000000AA", null, PASSWORD)));
		assertThat(client().login("manager@example.com", PASSWORD).body()).contains("captcha_failed");
		ok(owner.post("/api/integrations/keys/" + secret.get("id").asString() + "/deactivate", password(PASSWORD)));
		assertThat(client().login("manager@example.com", PASSWORD).statusCode()).isEqualTo(200);
	}

	@Test
	void whatsappIdsAreShownInFullAndTheTokenIsTestedWithThePhoneNumber() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// The token alone can't be tested: it needs the phone number ID.
		JsonNode token = created(owner.post("/api/integrations/keys", add("whatsapp", "access_token", "System user",
				"EAAMadeUpForTestsToken1234", null, PASSWORD)));
		assertThat(token.get("lastTest").get("ok").asBoolean()).isFalse();
		assertThat(token.has("value")).isFalse();
		assertThat(token.toString()).doesNotContain("MadeUp");
		JsonNode phone = created(owner.post("/api/integrations/keys", add("whatsapp", "phone_number_id", "Main number",
				"106540352242922", null, PASSWORD)));
		assertThat(phone.get("value").asString()).isEqualTo("106540352242922");
		assertThat(phone.get("lastTest").get("ok").asBoolean()).isTrue();
		assertThat(phone.get("lastTest").get("message").asString()).contains("+212 600 000 000");
		JsonNode again = ok(owner.post("/api/integrations/keys/" + token.get("id").asString() + "/test", ""));
		assertThat(again.get("lastTest").get("ok").asBoolean()).isTrue();
		JsonNode account = created(owner.post("/api/integrations/keys", add("whatsapp", "business_account_id",
				"Business", "102290129340398", null, PASSWORD)));
		assertThat(account.get("value").asString()).isEqualTo("102290129340398");
		JsonNode secret = created(owner.post("/api/integrations/keys", add("whatsapp", "app_secret", "App",
				"0123456789abcdef0123456789abcdef", null, PASSWORD)));
		assertThat(secret.has("value")).isFalse();
		assertThat(secret.get("last4").asString()).isEqualTo("cdef");
		// Formats.
		assertThat(owner.post("/api/integrations/keys", add("whatsapp", "phone_number_id", "Other", "+212600000000",
				null, PASSWORD)).body()).contains("value: a phone number ID is digits only");
		assertThat(owner.post("/api/integrations/keys", add("whatsapp", "app_secret", "Other", "not-hex-at-all-123",
				null, PASSWORD)).body()).contains("value: an app secret is 32 letters a-f and digits");
		assertThat(owner.post("/api/integrations/keys", add("whatsapp", "access_token", "Other", "XYZ1234567890",
				null, PASSWORD)).body()).contains("value: a WhatsApp access token starts with EAA");
	}

	// ---------------------------------------------------------------- helpers

	private static String add(String service, String kind, String name, String value, Boolean active,
			String password) {
		return "{\"service\":\"" + service + "\",\"kind\":\"" + kind + "\",\"name\":\"" + name + "\",\"value\":\""
				+ value + "\"," + ((active != null) ? "\"active\":" + active + "," : "") + "\"password\":\"" + password
				+ "\"}";
	}

	private static String password(String password) {
		return "{\"password\":\"" + password + "\"}";
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

}
