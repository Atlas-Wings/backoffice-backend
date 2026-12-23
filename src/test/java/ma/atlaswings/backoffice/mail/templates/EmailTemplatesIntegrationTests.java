package ma.atlaswings.backoffice.mail.templates;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Batch 22: the owner edits the emails; the saved version is sent, a broken one falls back to the default. */
class EmailTemplatesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@BeforeEach
	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM email_templates");
	}

	@Test
	void onlyTheOwnerSeesAndEditsTheEmails() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		JsonNode list = ok(owner.get("/api/email-templates"));
		assertThat(list).hasSize(8);
		assertThat(list.get(0).get("key").asString()).isEqualTo("booking_confirmed");
		assertThat(list.get(0).get("audience").asString()).isEqualTo("customer");
		assertThat(list.get(0).get("customised").asBoolean()).isFalse();
		JsonNode one = ok(owner.get("/api/email-templates/booking_confirmed"));
		assertThat(one.get("defaults").get("html").asString()).contains("{{block.card}}");
		assertThat(one.get("override").isNull()).isTrue();
		assertThat(one.get("variables").toString()).contains("customer.firstName");
		assertThat(one.get("blocks").toString()).contains("block.help");
		assertThat(owner.get("/api/email-templates/nope").statusCode()).isEqualTo(404);

		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/email-templates").statusCode()).isEqualTo(403);
		assertThat(manager.put("/api/email-templates/password_reset", "{\"subject\":\"x\",\"html\":\"<p>x</p>\"}")
			.statusCode()).isEqualTo(403);
		assertThat(manager.post("/api/email-templates/password_reset/preview", "{}").statusCode()).isEqualTo(403);
	}

	@Test
	void aSavedVersionIsCleanedAndSentAndABrokenOneFallsBack() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		// An unknown variable: 400 with what is allowed.
		HttpResponse<String> bad = owner.put("/api/email-templates/password_reset",
				"{\"subject\":\"Reset {{user.nope}}\",\"html\":\"<p>{{link.nope}}</p>\"}");
		assertThat(bad.statusCode()).isEqualTo(400);
		JsonNode error = JSON.readTree(bad.body());
		assertThat(error.get("code").asString()).isEqualTo("invalid_template");
		assertThat(error.get("reasons").toString()).contains("subject: unknown variable {{user.nope}}",
				"html: unknown variable {{link.nope}}");
		assertThat(error.get("allowed").toString()).contains("link.url", "link.expiresIn");

		// Saved: the script and the event attribute are gone.
		JsonNode saved = ok(owner.put("/api/email-templates/password_reset", """
				{"subject":"New password for you","html":"<p onclick=\\"x()\\">Click <a href=\\"{{link.url}}\\">here</a> \
				({{link.expiresIn}})</p><script>alert(1)</script>"}"""));
		String html = saved.get("override").get("html").asString();
		assertThat(html).contains("<a href=\"{{link.url}}\">here</a>").doesNotContain("<script", "onclick");
		assertThat(ok(owner.get("/api/email-templates")).get(5).get("customised").asBoolean()).isTrue();

		// The next reset email is the owner's.
		this.mails.clear();
		client().post("/api/auth/forgot-password", json("email", "manager@example.com"));
		MailMessage mail = this.mails.awaitTo("manager@example.com", 1).get(0);
		assertThat(mail.subject()).isEqualTo("New password for you");
		assertThat(mail.html()).contains("/reset-password?token=").contains("Click <a href=");
		assertThat(mail.text()).contains("Click here (").contains("/reset-password?token=");

		// A broken saved version (here written straight to the database) never stops the email: the default goes.
		this.jdbc.update("UPDATE email_templates SET html = '<p>{{gone}}</p>' WHERE key = 'password_reset'");
		this.mails.clear();
		client().post("/api/auth/forgot-password", json("email", "manager@example.com"));
		MailMessage fallback = this.mails.awaitTo("manager@example.com", 1).get(0);
		assertThat(fallback.subject()).isEqualTo("Reset your Atlas Wings password");
		assertThat(fallback.html()).contains("Choose a new password");

		// Reset: back to the default.
		assertThat(owner.delete("/api/email-templates/password_reset").statusCode()).isEqualTo(204);
		assertThat(ok(owner.get("/api/email-templates/password_reset")).get("override").isNull()).isTrue();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action IN "
				+ "('EMAIL_TEMPLATE_SAVED', 'EMAIL_TEMPLATE_RESET') AND target_id = 'password_reset'", Integer.class))
			.isEqualTo(2);
	}

	@Test
	void previewAndTestEmail() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		// The default with the sample data.
		JsonNode preview = ok(owner.post("/api/email-templates/booking_confirmed/preview", "{}"));
		assertThat(preview.get("subject").asString()).isEqualTo("Your booking AW-7KQ2M is confirmed");
		assertThat(preview.get("html").asString()).contains("Agafay desert sunset", "Booking reference", "AW-7KQ2M");
		// A draft (not saved): the owner's words around a block.
		JsonNode draft = ok(owner.post("/api/email-templates/booking_confirmed/preview", """
				{"subject":"See you soon, {{customer.firstName}}","html":"<html><body><p>Hi {{customer.firstName}}!</p>\
				<table>{{block.card}}</table>{{#if booking.dropoff}}<p>Drop-off</p>{{/if}}</body></html>"}"""));
		assertThat(draft.get("subject").asString()).isEqualTo("See you soon, Emma");
		assertThat(draft.get("html").asString()).contains("Hi Emma!", "Agafay desert sunset").doesNotContain("Drop-off");
		assertThat(draft.get("text").asString()).contains("Hi Emma!");
		assertThat(owner.post("/api/email-templates/booking_confirmed/preview", "{\"html\":\"{{block.nope}}\"}")
			.statusCode()).isEqualTo(400);
		assertThat(ok(owner.get("/api/email-templates/booking_confirmed")).get("override").isNull()).isTrue();

		// Send me a test: to the owner, "[Test] " first.
		this.mails.clear();
		assertThat(owner.post("/api/email-templates/payment_link/test", "{}").statusCode()).isEqualTo(204);
		MailMessage test = this.mails.awaitTo("owner@example.com", 1).get(0);
		assertThat(test.subject()).isEqualTo("[Test] Payment link for your Atlas Wings booking AW-7KQ2M");
		assertThat(test.html()).contains("Pay now");
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

}
