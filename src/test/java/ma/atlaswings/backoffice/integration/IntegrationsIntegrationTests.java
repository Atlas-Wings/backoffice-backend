package ma.atlaswings.backoffice.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Settings › Integrations v2 (design/batch-24/integrations-v2-contract.md): one card per service, a Test and a Live
 * slot and a Test | Live switch (Google Maps keeps its list), the owner's password for changes, the services using the
 * active slot (env only when that slot is empty), the startup import of the env keys and the batch-15 migration. All
 * values here are made up (never real keys).
 */
class IntegrationsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String SK_TEST = "sk_test_madeUpForTestsAAAA1111";

	private static final String SK_LIVE = "sk_live_madeUpForTestsBBBB2222";

	private static final String PK_TEST = "pk_test_madeUpForTestsCCCC3333";

	private static final String PK_LIVE = "pk_live_madeUpForTestsDDDD4444";

	@Autowired
	private TransactionTemplate tx;

	@Autowired
	private AuditLog auditLog;

	@Autowired
	private ResendUsage resendUsage;

	@BeforeEach
	void owner() {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		this.jdbc.update("""
				UPDATE resend_usage SET daily_limit = 100, monthly_limit = 3000, daily_used = NULL, monthly_used = NULL,
				       used_at = NULL, quota_reached = NULL, quota_at = NULL WHERE id = 1""");
	}

	@Test
	void resendShowsTheEmailsLeftFromTheLastCountsAndTheOwnersLimits() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Before any send: only the limits (free plan defaults).
		JsonNode usage = ok(owner.get("/api/integrations/resend")).get("usage");
		assertThat(usage.get("dailyLimit").asInt()).isEqualTo(100);
		assertThat(usage.get("monthlyLimit").asInt()).isEqualTo(3000);
		assertThat(usage.has("monthlyLeft")).isFalse();
		assertThat(usage.has("asOf")).isFalse();
		assertThat(ok(owner.get("/api/integrations/stripe")).has("usage")).isFalse();

		// After a send: Resend's used counts → left today and this month, as of the send.
		this.resendUsage.used(12, 340);
		usage = ok(owner.get("/api/integrations/resend")).get("usage");
		assertThat(usage.get("dailyUsed").asInt()).isEqualTo(12);
		assertThat(usage.get("dailyLeft").asInt()).isEqualTo(88);
		assertThat(usage.get("monthlyUsed").asInt()).isEqualTo(340);
		assertThat(usage.get("monthlyLeft").asInt()).isEqualTo(2660);
		assertThat(usage.get("asOf").asString()).isNotBlank();
		assertThat(usage.has("quotaReached")).isFalse();

		// A new UTC day starts from 0 today (the month keeps its count while it lasts).
		java.time.YearMonth month = java.time.YearMonth.now(java.time.ZoneOffset.UTC);
		this.clock.advance(java.time.Duration.ofDays(1));
		owner = loggedIn("owner@example.com"); // a session lasts 12 hours at most
		usage = ok(owner.get("/api/integrations/resend")).get("usage");
		assertThat(usage.get("dailyLeft").asInt()).isEqualTo(100);
		boolean sameMonth = java.time.YearMonth.from(this.clock.instant().atZone(java.time.ZoneOffset.UTC)).equals(month);
		assertThat(usage.get("monthlyLeft").asInt()).isEqualTo(sameMonth ? 2660 : 3000);
		// A new month starts from 0.
		this.clock.advance(java.time.Duration.ofDays(40));
		owner = loggedIn("owner@example.com");
		assertThat(ok(owner.get("/api/integrations/resend")).get("usage").get("monthlyLeft").asInt()).isEqualTo(3000);

		// Quota reached: shown until the month ends; the next counted send clears it.
		this.resendUsage.quotaReached("monthly");
		assertThat(ok(owner.get("/api/integrations/resend")).get("usage").get("quotaReached").asString())
			.isEqualTo("monthly");
		this.resendUsage.used(null, 2999);
		usage = ok(owner.get("/api/integrations/resend")).get("usage");
		assertThat(usage.has("quotaReached")).isFalse();
		assertThat(usage.get("monthlyLeft").asInt()).isEqualTo(1);
		assertThat(usage.has("dailyLeft")).isFalse(); // no daily count (paid plan)
		this.resendUsage.quotaReached("daily");
		this.clock.advance(java.time.Duration.ofDays(1));
		owner = loggedIn("owner@example.com");
		assertThat(ok(owner.get("/api/integrations/resend")).get("usage").has("quotaReached")).isFalse();

		// Limits: the owner's (no password), audited; no daily limit = nothing for today.
		long before = lastAuditId();
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.put("/api/integrations/resend/limits", "{\"dailyLimit\":null,\"monthlyLimit\":50000}")
			.statusCode()).isEqualTo(403);
		HttpResponse<String> bad = owner.put("/api/integrations/resend/limits", "{\"dailyLimit\":0,\"monthlyLimit\":null}");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_limits", "dailyLimit: empty, or 1 to", "monthlyLimit: 1 to");
		this.resendUsage.used(5, 700);
		usage = ok(owner.put("/api/integrations/resend/limits", "{\"dailyLimit\":null,\"monthlyLimit\":50000}"))
			.get("usage");
		assertThat(usage.has("dailyLimit")).isFalse();
		assertThat(usage.has("dailyLeft")).isFalse();
		assertThat(usage.get("monthlyLeft").asInt()).isEqualTo(49300);
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'INTEGRATION_LIMITS_CHANGED' AND id > ?
				  AND new_value ->> 'monthlyLimit' = '50000'""", Integer.class, before)).isEqualTo(1);
	}

	@Test
	void eachUserKeepsTheirOwnOrderOfTheCards() throws Exception {
		long before = lastAuditId();
		user("second@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		JsonNode saved = ok(owner.put("/api/integrations/order", "{\"services\":[\"maps\",\"whatsapp\",\"stripe\"]}"));
		assertThat(saved.get("services").toString())
			.isEqualTo("[\"maps\",\"whatsapp\",\"stripe\",\"resend\",\"turnstile\"]");
		List<String> order = new java.util.ArrayList<>();
		ok(owner.get("/api/integrations")).forEach((c) -> order.add(c.get("service").asString()));
		assertThat(order).containsExactly("maps", "whatsapp", "stripe", "resend", "turnstile");
		// Another user still sees the default order.
		List<String> other = new java.util.ArrayList<>();
		ok(loggedIn("second@example.com").get("/api/integrations")).forEach((c) -> other.add(c.get("service").asString()));
		assertThat(other).containsExactly("stripe", "resend", "turnstile", "maps", "whatsapp");
		// A code that no longer exists is skipped.
		this.jdbc.update("UPDATE user_table_prefs SET column_order = '[\"paypal\",\"resend\"]'::jsonb WHERE table_id = 'integrations'");
		List<String> after = new java.util.ArrayList<>();
		ok(owner.get("/api/integrations")).forEach((c) -> after.add(c.get("service").asString()));
		assertThat(after).containsExactly("resend", "stripe", "turnstile", "maps", "whatsapp");
		// Checked: known codes, no repeats, a list.
		HttpResponse<String> bad = owner.put("/api/integrations/order", "{\"services\":[\"stripe\",\"paypal\",\"stripe\"]}");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("invalid_order", "services: unknown service paypal", "services: stripe is there twice");
		assertThat(owner.put("/api/integrations/order", "{}").body()).contains("services: a list of service codes");
		assertThat(loggedIn("manager@example.com").put("/api/integrations/order", "{\"services\":[]}").statusCode())
			.isEqualTo(403);
		// Not audited (audit_log is append-only: other test classes leave *_REORDERED rows, so count only new rows).
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action LIKE '%ORDER%' AND id > ?",
				Integer.class, before)).isZero();
	}

	@Test
	void onlyTheOwnerSeesOneCardPerService() throws Exception {
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/integrations").statusCode()).isEqualTo(403);
		assertThat(manager.get("/api/integrations/stripe").statusCode()).isEqualTo(403);
		assertThat(manager.put("/api/integrations/stripe/slots/test/secret_key", value(SK_TEST, PASSWORD)).statusCode())
			.isEqualTo(403);
		assertThat(manager.post("/api/integrations/stripe/mode", mode("live", PASSWORD)).statusCode()).isEqualTo(403);
		assertThat(client().get("/api/integrations").statusCode()).isEqualTo(401);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM integration_keys", Integer.class)).isZero();

		Client owner = loggedIn("owner@example.com");
		JsonNode cards = ok(owner.get("/api/integrations"));
		List<String> order = new java.util.ArrayList<>();
		cards.forEach((c) -> order.add(c.get("service").asString()));
		assertThat(order).containsExactly("stripe", "resend", "turnstile", "maps", "whatsapp");
		JsonNode stripe = cards.get(0);
		assertThat(stripe.get("slotted").asBoolean()).isTrue();
		assertThat(stripe.get("activeSlot").asString()).isEqualTo("test");
		assertThat(stripe.get("logoUrl").asString()).startsWith("/api/integrations/services/stripe/logo?v=");
		assertThat(stripe.get("kinds")).hasSize(3);
		assertThat(stripe.get("kinds").get(0).get("required").asBoolean()).isTrue(); // secret
		assertThat(stripe.get("kinds").get(1).get("required").asBoolean()).isFalse(); // webhook
		JsonNode test = stripe.get("slots").get("test");
		assertThat(test.get("active").asBoolean()).isTrue();
		assertThat(test.get("complete").asBoolean()).isFalse();
		assertThat(test.get("missing").toString()).isEqualTo("[\"secret_key\",\"publishable_key\"]");
		assertThat(test.get("values")).hasSize(3);
		assertThat(test.get("values").get(0).get("set").asBoolean()).isFalse();
		assertThat(test.get("values").get(0).has("last4")).isFalse();
		assertThat(stripe.get("slots").get("live").get("active").asBoolean()).isFalse();
		assertThat(stripe.has("keys")).isFalse();
		// Resend, Turnstile and WhatsApp start on Live; Google Maps has its list, no slots.
		assertThat(cards.get(1).get("activeSlot").asString()).isEqualTo("live");
		JsonNode maps = cards.get(3);
		assertThat(maps.get("slotted").asBoolean()).isFalse();
		assertThat(maps.has("slots")).isFalse();
		assertThat(maps.has("activeSlot")).isFalse();
		assertThat(maps.get("keys")).isEmpty();
		assertThat(ok(owner.get("/api/integrations/whatsapp")).get("kinds")).hasSize(4);
	}

	@Test
	void stripeSlotsAreEncryptedNeverShownAndTheSwitchNeedsACompleteSlot() throws Exception {
		long before = lastAuditId();
		Client owner = loggedIn("owner@example.com");
		// Wrong password: nothing saved, the try counts.
		HttpResponse<String> wrong = owner.put("/api/integrations/stripe/slots/test/secret_key",
				value(SK_TEST, "wrong-password"));
		assertThat(wrong.statusCode()).isEqualTo(403);
		assertThat(wrong.body()).contains("invalid_password", "\"attemptsLeft\":4");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM integration_keys", Integer.class)).isZero();

		// Saved, tested right away, only the last 4 characters come back.
		HttpResponse<String> saved = owner.put("/api/integrations/stripe/slots/test/secret_key", value(SK_TEST, PASSWORD));
		JsonNode card = ok(saved);
		assertThat(saved.body()).doesNotContain("madeUp");
		JsonNode secret = card.get("slots").get("test").get("values").get(0);
		assertThat(secret.get("set").asBoolean()).isTrue();
		assertThat(secret.get("last4").asString()).isEqualTo("1111");
		assertThat(secret.get("mode").asString()).isEqualTo("test");
		assertThat(secret.get("lastTest").get("ok").asBoolean()).isTrue();
		assertThat(secret.get("updatedBy").get("id").asString()).isNotBlank();
		assertThat(secret.has("value")).isFalse();
		assertThat(this.keyChecker.checked).containsExactly("stripe.secret_key=" + SK_TEST);
		assertThat(this.jdbc.queryForObject("SELECT value_enc FROM integration_keys", String.class))
			.doesNotContain("madeUp").doesNotContain("sk_test");
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action LIKE 'INTEGRATION_%' AND new_value::text LIKE '%madeUp%'",
				Integer.class)).isZero();
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'INTEGRATION_KEY_ADDED' AND new_value ->> 'slot' = 'test'
				  AND new_value ->> 'last4' = '1111' AND id > ?""", Integer.class, before)).isEqualTo(1);

		// The mode must match the slot.
		HttpResponse<String> live = owner.put("/api/integrations/stripe/slots/test/secret_key", value(SK_LIVE, PASSWORD));
		assertThat(live.statusCode()).isEqualTo(400);
		assertThat(live.body()).contains("value: the Test slot needs a test key (sk_test_ or rk_test_)");
		assertThat(owner.put("/api/integrations/stripe/slots/live/publishable_key", value(PK_TEST, PASSWORD)).body())
			.contains("value: the Live slot needs a live key (pk_live_)");

		// Live is not complete yet: no switch.
		ok(owner.put("/api/integrations/stripe/slots/live/secret_key", value(SK_LIVE, PASSWORD)));
		HttpResponse<String> incomplete = owner.post("/api/integrations/stripe/mode", mode("live", PASSWORD));
		assertThat(incomplete.statusCode()).isEqualTo(409);
		assertThat(incomplete.body()).contains("slot_incomplete", "publishable_key: missing");
		ok(owner.put("/api/integrations/stripe/slots/live/publishable_key", value(PK_LIVE, PASSWORD)));
		ok(owner.put("/api/integrations/stripe/slots/test/publishable_key", value(PK_TEST, PASSWORD)));
		ok(owner.put("/api/integrations/stripe/slots/live/webhook_secret", value("whsec_madeUpForTests5555", PASSWORD)));

		// Switch (password): instant, audited.
		assertThat(owner.post("/api/integrations/stripe/mode", mode("live", "nope")).statusCode()).isEqualTo(403);
		JsonNode switched = ok(owner.post("/api/integrations/stripe/mode", mode("live", PASSWORD)));
		assertThat(switched.get("activeSlot").asString()).isEqualTo("live");
		assertThat(switched.get("slots").get("live").get("active").asBoolean()).isTrue();
		assertThat(this.integrationKeys.active("stripe", "secret_key")).isEqualTo(SK_LIVE);
		assertThat(this.integrationKeys.active("stripe", "webhook_secret")).isEqualTo("whsec_madeUpForTests5555");
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'INTEGRATION_MODE_SWITCHED'
				  AND old_value ->> 'slot' = 'test' AND new_value ->> 'slot' = 'live' AND id > ?""", Integer.class,
				before)).isEqualTo(1);

		// The active slot's values can be replaced (used right away), not removed.
		ok(owner.put("/api/integrations/stripe/slots/live/secret_key",
				value("rk_live_madeUpForTestsEEEE6666", PASSWORD)));
		assertThat(this.integrationKeys.active("stripe", "secret_key")).isEqualTo("rk_live_madeUpForTestsEEEE6666");
		HttpResponse<String> inUse = owner.post("/api/integrations/stripe/slots/live/secret_key/remove",
				password(PASSWORD));
		assertThat(inUse.statusCode()).isEqualTo(409);
		assertThat(inUse.body()).contains("slot_active");
		// The other slot's can; then it can't be switched to.
		assertThat(owner.post("/api/integrations/stripe/slots/test/publishable_key/remove", password("nope"))
			.statusCode()).isEqualTo(403);
		JsonNode removed = ok(owner.post("/api/integrations/stripe/slots/test/publishable_key/remove",
				password(PASSWORD)));
		assertThat(removed.get("slots").get("test").get("missing").toString()).isEqualTo("[\"publishable_key\"]");
		assertThat(owner.post("/api/integrations/stripe/slots/test/publishable_key/remove", password(PASSWORD))
			.statusCode()).isEqualTo(404);
		assertThat(owner.post("/api/integrations/stripe/mode", mode("test", PASSWORD)).statusCode()).isEqualTo(409);
		assertThat(this.jdbc.queryForList("SELECT action FROM audit_log WHERE action LIKE 'INTEGRATION_%' AND id > ?",
				String.class, before)).contains("INTEGRATION_KEY_ADDED", "INTEGRATION_KEY_REPLACED", "INTEGRATION_KEY_REMOVED",
						"INTEGRATION_KEY_TESTED", "INTEGRATION_MODE_SWITCHED");
	}

	@Test
	void resendIsReplacedAndTestedOnClickAndHasNoListAnymore() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode bad = ok(owner.put("/api/integrations/resend/slots/live/api_key",
				value("re_madeUpForTests_bad_5555", PASSWORD)));
		JsonNode key = bad.get("slots").get("live").get("values").get(0);
		assertThat(key.get("lastTest").get("ok").asBoolean()).isFalse();
		assertThat(key.get("lastTest").get("message").asString()).contains("refused");
		assertThat(key.has("mode")).isFalse();
		assertThat(owner.put("/api/integrations/resend/slots/live/api_key", value("sk_test_notResend123", PASSWORD))
			.body()).contains("value: a Resend API key starts with re_");
		JsonNode good = ok(owner.put("/api/integrations/resend/slots/live/api_key",
				value("re_madeUpForTests_good_6666", PASSWORD)));
		assertThat(good.get("slots").get("live").get("values").get(0).get("last4").asString()).isEqualTo("6666");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM integration_keys WHERE service = 'resend'",
				Integer.class)).isEqualTo(1);
		this.keyChecker.reset();
		JsonNode tested = ok(owner.post("/api/integrations/resend/slots/live/api_key/test", ""));
		assertThat(tested.get("slots").get("live").get("values").get(0).get("lastTest").get("ok").asBoolean()).isTrue();
		assertThat(this.keyChecker.checked).containsExactly("resend.api_key=re_madeUpForTests_good_6666");
		assertThat(owner.post("/api/integrations/resend/slots/test/api_key/test", "").statusCode()).isEqualTo(404);
		// The batch-15 list is for Google Maps only now.
		assertThat(owner.get("/api/integrations/keys?service=resend").statusCode()).isEqualTo(400);
		assertThat(owner.post("/api/integrations/keys", add("resend", "api_key", "X", "re_madeUpForTests_7777", PASSWORD))
			.statusCode()).isEqualTo(400);
		String id = this.jdbc.queryForObject("SELECT id::text FROM integration_keys WHERE service = 'resend'",
				String.class);
		assertThat(owner.post("/api/integrations/keys/" + id + "/test", "").statusCode()).isEqualTo(404);
	}

	@Test
	void badInputGivesReasonsAndMapsKeepsItsList() throws Exception {
		Client owner = loggedIn("owner@example.com");
		assertThat(owner.get("/api/integrations/paypal").body())
			.contains("service: one of stripe, resend, turnstile, maps, whatsapp");
		assertThat(owner.put("/api/integrations/maps/slots/live/browser_key", value("AIzaMadeUp12345", PASSWORD)).body())
			.contains("service: Google Maps has no slots");
		HttpResponse<String> bad = owner.put("/api/integrations/stripe/slots/prod/api_key", value("x", PASSWORD));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("slot: test or live",
				"kind: one of secret_key, webhook_secret, publishable_key");
		assertThat(owner.put("/api/integrations/turnstile/slots/live/site_key", value("short", PASSWORD)).body())
			.contains("value: 8 to 500 characters, no spaces");
		assertThat(owner.post("/api/integrations/stripe/mode", mode("both", PASSWORD)).body())
			.contains("slot: test or live");

		// Google Maps: its list of named keys, one on per kind (batch 15).
		JsonNode web = created(owner.post("/api/integrations/keys",
				add("maps", "browser_key", "Web", "AIzaMadeUpForTests8888", PASSWORD)));
		assertThat(web.get("active").asBoolean()).isTrue();
		created(owner.post("/api/integrations/keys", add("maps", "browser_key", "Spare", "AIzaMadeUpForTests7777",
				PASSWORD)));
		assertThat(owner.post("/api/integrations/keys", add("maps", "browser_key", "WEB", "AIzaMadeUpForTests9999",
				PASSWORD)).body()).contains("name: already used for this kind");
		assertThat(owner.post("/api/integrations/keys", add("maps", "api_key", "X", "AIzaMadeUp1", PASSWORD)).body())
			.contains("kind: one of browser_key, server_key");
		assertThat(ok(owner.get("/api/integrations/keys?service=maps"))).hasSize(2);
		assertThat(ok(owner.get("/api/integrations/maps")).get("keys")).hasSize(2);
		assertThat(owner.get("/api/integrations/keys?service=nope").body()).contains("service: one of maps");
	}

	@Test
	void servicesUseTheActiveSlotAndTheEnvOnlyWhenItIsEmpty() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Nothing stored: the env secret (Cloudflare's always-pass test secret) checks logins.
		assertThat(client().login("manager@example.com", PASSWORD).statusCode()).isEqualTo(200);
		JsonNode none = ok(client().get("/api/public/keys"));
		assertThat(none.get("turnstileSiteKey").isNull()).isTrue();
		assertThat(none.get("mapsBrowserKey").isNull()).isTrue();

		// Live (active): the always-fail test secret → logins fail.
		ok(owner.put("/api/integrations/turnstile/slots/live/site_key", value("0x4AAAAMadeUpLiveSite", PASSWORD)));
		ok(owner.put("/api/integrations/turnstile/slots/live/secret_key",
				value("2x0000000000000000000000000000000AA", PASSWORD)));
		created(owner.post("/api/integrations/keys", add("maps", "browser_key", "Forms", "AIzaMadeUpBrowserKey1",
				PASSWORD)));
		JsonNode keys = ok(client().get("/api/public/keys"));
		assertThat(keys.get("turnstileSiteKey").asString()).isEqualTo("0x4AAAAMadeUpLiveSite");
		assertThat(keys.get("mapsBrowserKey").asString()).isEqualTo("AIzaMadeUpBrowserKey1");
		assertThat(client().login("manager@example.com", PASSWORD).body()).contains("captcha_failed");

		// Test is empty: no switch. Filled with the always-pass keys → switch → logins work, its site key is public.
		assertThat(owner.post("/api/integrations/turnstile/mode", mode("test", PASSWORD)).body())
			.contains("site_key: missing", "secret_key: missing");
		ok(owner.put("/api/integrations/turnstile/slots/test/site_key", value("1x00000000000000000000AA", PASSWORD)));
		ok(owner.put("/api/integrations/turnstile/slots/test/secret_key",
				value("1x0000000000000000000000000000000AA", PASSWORD)));
		ok(owner.post("/api/integrations/turnstile/mode", mode("test", PASSWORD)));
		assertThat(client().login("manager@example.com", PASSWORD).statusCode()).isEqualTo(200);
		assertThat(ok(client().get("/api/public/keys")).get("turnstileSiteKey").asString())
			.isEqualTo("1x00000000000000000000AA");

		// A slot with some values: no env value for the missing kind; an empty active slot: the env value.
		this.jdbc.update("DELETE FROM integration_keys WHERE service = 'stripe'");
		this.jdbc.update("INSERT INTO integration_keys (id, service, kind, name, value_enc, last4, mode, active, slot,"
				+ " created_at, updated_at) VALUES (?, 'stripe', 'publishable_key', 'Test', ?, '3333', 'test', false,"
				+ " 'test', now(), now())", UUID.randomUUID(), this.integrationKeys.encrypt(PK_TEST));
		this.integrationKeys.changed();
		assertThat(this.integrationKeys.activeOr("stripe", "secret_key", "sk_test_envMadeUp1")).isNull();
		assertThat(this.integrationKeys.activeOr("stripe", "publishable_key", "pk_test_envMadeUp1")).isEqualTo(PK_TEST);
		this.jdbc.update("DELETE FROM integration_keys WHERE service = 'stripe'");
		this.integrationKeys.changed();
		assertThat(this.integrationKeys.activeOr("stripe", "secret_key", "sk_test_envMadeUp1"))
			.isEqualTo("sk_test_envMadeUp1");
	}

	@Test
	void whatsappIdsAreShownInFullAndTheTokenIsTestedWithThePhoneNumberOfItsSlot() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode card = ok(owner.put("/api/integrations/whatsapp/slots/live/access_token",
				value("EAAMadeUpForTestsToken1234", PASSWORD)));
		assertThat(card.toString()).doesNotContain("MadeUp");
		assertThat(card.get("slots").get("live").get("values").get(0).get("lastTest").get("ok").asBoolean()).isFalse();
		// A phone number ID in the other slot doesn't count.
		ok(owner.put("/api/integrations/whatsapp/slots/test/phone_number_id", value("106540352242999", PASSWORD)));
		card = ok(owner.put("/api/integrations/whatsapp/slots/live/phone_number_id", value("106540352242922", PASSWORD)));
		JsonNode phone = card.get("slots").get("live").get("values").get(2);
		assertThat(phone.get("value").asString()).isEqualTo("106540352242922");
		assertThat(phone.get("lastTest").get("message").asString()).contains("+212 600 000 000");
		card = ok(owner.post("/api/integrations/whatsapp/slots/live/access_token/test", ""));
		assertThat(card.get("slots").get("live").get("values").get(0).get("lastTest").get("ok").asBoolean()).isTrue();
		card = ok(owner.put("/api/integrations/whatsapp/slots/live/app_secret",
				value("0123456789abcdef0123456789abcdef", PASSWORD)));
		JsonNode secret = card.get("slots").get("live").get("values").get(1);
		assertThat(secret.has("value")).isFalse();
		assertThat(secret.get("last4").asString()).isEqualTo("cdef");
		assertThat(card.get("slots").get("live").get("missing").toString()).isEqualTo("[\"business_account_id\"]");
		assertThat(owner.put("/api/integrations/whatsapp/slots/live/phone_number_id", value("+212600000000", PASSWORD))
			.body()).contains("value: a phone number ID is digits only");
		assertThat(owner.put("/api/integrations/whatsapp/slots/live/access_token", value("XYZ1234567890", PASSWORD))
			.body()).contains("value: a WhatsApp access token starts with EAA");
	}

	@Test
	void theEnvKeysAreImportedOnceIntoEmptySlots() throws Exception {
		this.jdbc.update("DELETE FROM integration_env_imports");
		long before = lastAuditId();
		Client owner = loggedIn("owner@example.com");
		// Resend's Live slot already holds a key: the env one does not replace it.
		ok(owner.put("/api/integrations/resend/slots/live/api_key", value("re_madeUpForTests_kept_7777", PASSWORD)));
		EnvKeyImport importer = new EnvKeyImport(this.jdbc, this.tx, this.integrationKeys, this.auditLog, this.clock,
				"re_madeUpForTests_env_8888", SK_LIVE, "whsec_madeUpForTests9999", PK_LIVE,
				"1x0000000000000000000000000000000AA", "not valid");
		importer.run(null);

		assertThat(this.jdbc.queryForList("SELECT kind || '.' || slot FROM integration_keys WHERE service = 'stripe'"
				+ " ORDER BY kind", String.class))
			.containsExactly("publishable_key.live", "secret_key.live", "webhook_secret.live");
		assertThat(this.integrationKeys.activeSlot("stripe")).isEqualTo("live");
		assertThat(this.integrationKeys.active("stripe", "secret_key")).isEqualTo(SK_LIVE);
		assertThat(this.integrationKeys.active("resend", "api_key")).isEqualTo("re_madeUpForTests_kept_7777");
		// Cloudflare's test secret goes to Test (the switch follows it); the invalid site key is skipped.
		assertThat(this.jdbc.queryForList("SELECT kind || '.' || slot FROM integration_keys WHERE service = 'turnstile'",
				String.class)).containsExactly("secret_key.test");
		assertThat(this.integrationKeys.activeSlot("turnstile")).isEqualTo("test");
		assertThat(this.jdbc.queryForList("SELECT value_enc FROM integration_keys", String.class))
			.allSatisfy((v) -> assertThat(v).doesNotContain("madeUp").doesNotContain("1x000"));
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'INTEGRATION_KEY_ADDED' AND actor_type = 'SYSTEM'
				  AND new_value ->> 'source' = 'env' AND id > ?""", Integer.class, before)).isEqualTo(4);
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE new_value::text LIKE '%madeUp%' OR new_value::text LIKE '%1x000%'",
				Integer.class)).isZero();

		// Once: removing a value and starting again does not bring it back.
		this.jdbc.update("DELETE FROM integration_keys WHERE service = 'stripe' AND kind = 'webhook_secret'");
		importer.run(null);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM integration_keys WHERE service = 'stripe'",
				Integer.class)).isEqualTo(2);
		this.jdbc.update("DELETE FROM integration_env_imports");
	}

	@Test
	void theBatch15KeysMoveToTheSlotOfTheirMode() throws Exception {
		Instant t = Instant.parse("2026-12-20T10:00:00Z");
		row("stripe", "secret_key", "Test main", SK_TEST, "test", true, t);
		row("stripe", "secret_key", "Old live", "sk_live_madeUpForTestsOLD00001", "live", false, t);
		row("stripe", "secret_key", "New live", "sk_live_madeUpForTestsNEW00002", "live", false, t.plusSeconds(60));
		row("stripe", "publishable_key", "Live pk", PK_LIVE, "live", true, t);
		row("stripe", "webhook_secret", "Hook", "whsec_madeUpForTestsHOOK", null, true, t);
		row("resend", "api_key", "Main", "re_madeUpForTests_main", null, true, t);
		row("resend", "api_key", "Spare", "re_madeUpForTests_spare", null, false, t);
		row("whatsapp", "access_token", "Off", "EAAMadeUpForTestsOff", null, false, t);
		row("maps", "browser_key", "Web", "AIzaMadeUpForTestsWeb1", null, true, t);
		row("maps", "browser_key", "Spare", "AIzaMadeUpForTestsWeb2", null, false, t);
		String sql = Files.readString(Path.of("src/main/resources/db/migration/V75__integration_slots.sql"),
				StandardCharsets.UTF_8);
		this.jdbc.execute(sql.substring(sql.indexOf("-- 1. A key that is on"),
				sql.indexOf("CREATE UNIQUE INDEX integration_keys_slot_ux")));
		this.integrationKeys.changed();

		List<String> rows = this.jdbc.queryForList("""
				SELECT service || '.' || kind || '.' || coalesce(slot, '-') || '.' || name || '.' || active
				FROM integration_keys ORDER BY 1""", String.class);
		assertThat(rows).containsExactlyInAnyOrder("maps.browser_key.-.Spare.false", "maps.browser_key.-.Web.true",
				"resend.api_key.live.Live.false", "stripe.publishable_key.live.Live.false",
				"stripe.secret_key.live.Live.false", "stripe.secret_key.test.Test.false",
				"stripe.webhook_secret.test.Test.false");
		// The newest live secret key that was off took the free Live slot; the older one and the extras are gone.
		assertThat(this.integrationKeys.decrypt(this.jdbc.queryForObject(
				"SELECT value_enc FROM integration_keys WHERE service = 'stripe' AND kind = 'secret_key' AND slot = 'live'",
				String.class))).isEqualTo("sk_live_madeUpForTestsNEW00002");
		assertThat(this.integrationKeys.activeSlot("stripe")).isEqualTo("test");
		assertThat(this.integrationKeys.activeSlot("resend")).isEqualTo("live");
		assertThat(this.integrationKeys.active("stripe", "secret_key")).isEqualTo(SK_TEST);
		assertThat(this.integrationKeys.active("maps", "browser_key")).isEqualTo("AIzaMadeUpForTestsWeb1");
	}

	// ---------------------------------------------------------------- helpers

	private long lastAuditId() {
		Long id = this.jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM audit_log", Long.class);
		return (id != null) ? id : 0;
	}

	private void row(String service, String kind, String name, String value, String mode, boolean active, Instant at) {
		this.jdbc.update("""
				INSERT INTO integration_keys (id, service, kind, name, value_enc, last4, mode, active, created_at,
				                              updated_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", UUID.randomUUID(), service, kind, name,
				this.integrationKeys.encrypt(value), value.substring(value.length() - 4), mode, active,
				Timestamp.from(at), Timestamp.from(at));
	}

	private static String value(String value, String password) {
		return "{\"value\":\"" + value + "\",\"password\":\"" + password + "\"}";
	}

	private static String mode(String slot, String password) {
		return "{\"slot\":\"" + slot + "\",\"password\":\"" + password + "\"}";
	}

	private static String add(String service, String kind, String name, String value, String password) {
		return "{\"service\":\"" + service + "\",\"kind\":\"" + kind + "\",\"name\":\"" + name + "\",\"value\":\""
				+ value + "\",\"password\":\"" + password + "\"}";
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
