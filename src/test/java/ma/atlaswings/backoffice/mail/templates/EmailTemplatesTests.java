package ma.atlaswings.backoffice.mail.templates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ma.atlaswings.backoffice.booking.ReceiptEmail;
import ma.atlaswings.backoffice.mail.AuthMails;
import ma.atlaswings.backoffice.payment.OnlinePaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.HtmlUtils;

/** Batch 22: the defaults are today's emails, the syntax and the cleaner (no database). */
class EmailTemplatesTests {

	private static EmailTemplateCatalog.Definition def(String key) {
		return EmailTemplateCatalog.find(key).orElseThrow();
	}

	private static String html(String key, Map<String, String> values, Map<String, String> blocks) {
		EmailTemplateCatalog.Definition d = def(key);
		return EmailTemplateService.render(d, d.subject(), d.html(), values, blocks).html();
	}

	@Test
	void theReceiptDefaultsAreTodaysEmailByteForByte() {
		for (boolean staff : new boolean[] { false, true }) {
			for (String image : new String[] { null, "https://book.example/api/public/products/x/image?brand=b&v=1" }) {
				ReceiptEmail.Receipt r = ma.atlaswings.backoffice.booking.ReceiptEmailTests.sample(staff, image);
				Map<String, String> values = Map.of("email.heading", r.heading(), "email.intro", r.intro());
				String key = staff ? "booking_new_staff" : "booking_confirmed";
				assertThat(html(key, values, ReceiptEmail.blocks(r))).isEqualTo(ReceiptEmail.html(r));
			}
		}
		// An apostrophe and an accent are escaped the same way as today (the receipt keeps accents).
		ReceiptEmail.Receipt sample = EmailTemplateCatalog.sampleReceipt(false);
		ReceiptEmail.Receipt accents = new ReceiptEmail.Receipt("Réservation d'été", "Merci, Élise & Co.",
				sample.brandName(), sample.brandWebsite(), null, sample.productName(), null, sample.reference(),
				sample.tripDate(), sample.optionName(), sample.timeText(), sample.peopleText(), sample.pickupText(), null,
				null, sample.lines(), sample.total(), null, sample.paid(), sample.left(), null, null);
		assertThat(html("booking_confirmed", Map.of("email.heading", accents.heading(), "email.intro", accents.intro()),
				ReceiptEmail.blocks(accents))).isEqualTo(ReceiptEmail.html(accents));
	}

	@Test
	void theOtherDefaultsAreTodaysEmails() {
		String name = "Élise O'Brien & Co";
		Map<String, String> link = Map.of("customer.name", name, "payment.amount", "41.40", "booking.reference",
				"AW-7KQ2M", "booking.product", "Désert <Agafay>", "payment.url", "https://pay.example/x?a=1&b=2",
				"payment.expiresAt", "2027-01-08T16:00:00Z");
		assertThat(html("payment_link", link, Map.of())).isEqualTo(OnlinePaymentService.paymentLinkHtml(name, "41.40",
				"AW-7KQ2M", "Désert <Agafay>", "https://pay.example/x?a=1&b=2", "2027-01-08T16:00:00Z"));
		assertThat(html("late_payment_customer", Map.of("booking.reference", "AW-7KQ2M"), Map.of()))
			.isEqualTo("<p>" + HtmlUtils.htmlEscape(OnlinePaymentService.lateCustomerText("AW-7KQ2M"))
				.replace("\n\n", "</p><p>") + "</p>");
		for (boolean refunded : new boolean[] { true, false }) {
			assertThat(html("late_payment_staff", Map.of("booking.reference", "AW-7KQ2M", "refund.status",
					refunded ? "refunded" : "to refund", "refund.sentence", OnlinePaymentService.lateRefundSentence(refunded)),
					Map.of()))
				.isEqualTo("<p>" + HtmlUtils.htmlEscape(OnlinePaymentService.lateStaffNote("AW-7KQ2M", refunded)) + "</p>");
		}
		assertThat(html("password_reset", Map.of("link.url", "https://app.example/reset?token=a&b", "link.expiresIn",
				"1 hour"), Map.of())).isEqualTo(AuthMails.resetHtml("https://app.example/reset?token=a&b", "1 hour"));
		assertThat(html("user_invite", Map.of("user.name", name, "inviter.name", "Hicham", "link.url",
				"https://app.example/accept?token=x", "link.expiresIn", "7 days"), Map.of()))
			.isEqualTo(AuthMails.inviteHtml(name, "Hicham", "https://app.example/accept?token=x", "7 days"));
		assertThat(html("login_email_changed", Map.of("user.name", name, "email.old", "a@x.ma", "email.new", "b@x.ma"),
				Map.of())).isEqualTo(AuthMails.emailChangedHtml(name, "a@x.ma", "b@x.ma"));
		// Owner, 2026-12-31: + "Booking request received" (a booking added by hand as New).
		assertThat(EmailTemplateCatalog.ALL).hasSize(9);
	}

	@Test
	void theSyntaxIsSmallAndStrict() {
		Set<String> vars = Set.of("customer.name", "booking.pickup");
		Set<String> blocks = Set.of("block.card");
		assertThat(TemplateSyntax.check("Hi {{customer.name}} {{block.card}} {{#if booking.pickup}}x{{/if}}", "html",
				vars, blocks, true)).isEmpty();
		assertThat(TemplateSyntax.check("{{nope}} {{block.nope}} {{a b}} {{/if}} {{#if customer.name}}", "html", vars,
				blocks, true)).containsExactly("html: unknown variable {{nope}}", "html: unknown block {{block.nope}}",
						"html: bad tag {{a b}}", "html: {{/if}} without {{#if}}", "html: {{#if}} without {{/if}}");
		assertThat(TemplateSyntax.check("{{block.card}} {{#if customer.name}}{{/if}}", "subject", vars, blocks, false))
			.containsExactly("subject: blocks are not allowed here", "subject: {{#if}} is not allowed here");
		Map<String, String> values = new LinkedHashMap<>();
		values.put("customer.name", "Emma <b>");
		values.put("booking.pickup", "");
		assertThat(TemplateSyntax.render("{{customer.name}}|{{block.card}}|{{#if booking.pickup}}P{{/if}}"
				+ "{{#if customer.name}}N{{/if}}", values, Map.of("block.card", "<tr>c</tr>"), HtmlUtils::htmlEscape))
			.isEqualTo("Emma &lt;b&gt;|<tr>c</tr>|N");
		assertThatThrownBy(() -> TemplateSyntax.render("{{nope}}", values, Map.of(), (s) -> s))
			.isInstanceOf(TemplateSyntax.Invalid.class);
	}

	@Test
	void theCleanerRemovesWhatCouldRunAndKeepsTheTemplate() {
		String dirty = """
				<html><head><title>{{email.heading}}</title><style>td{color:red}</style>
				<script>alert(1)</script></head><body onload="x()">
				<table><tr><td onclick="steal()" style="padding:4px">Hi {{customer.name}}</td></tr>
				{{#if booking.pickup}}<tr><td>{{booking.pickup}}</td></tr>{{/if}}</table>
				<a href="javascript:alert(1)">bad</a> <a href="{{payment.url}}" target="_blank">pay</a>
				<img src="https://x.example/a.png" onerror="y()"><iframe src="https://evil.example"></iframe>
				<div style="background:url(javascript:alert(1))">z</div><form><input name="q"></form>
				<!-- a note --></body></html>""";
		String clean = EmailHtmlCleaner.clean(dirty);
		assertThat(clean).doesNotContain("<script", "alert(1)", "onload", "onclick", "onerror", "steal", "<iframe",
				"javascript:", "<form", "<input", "a note");
		assertThat(clean).contains("<title>{{email.heading}}</title>", "<style>td{color:red}</style>",
				"Hi {{customer.name}}", "{{#if booking.pickup}}<tr><td>{{booking.pickup}}</td></tr>{{/if}}",
				"href=\"{{payment.url}}\"", "style=\"padding:4px\"", "<img src=\"https://x.example/a.png\">", ">bad</a>");
		// The cleaned template still checks.
		assertThat(TemplateSyntax.check(clean, "html", Set.of("email.heading", "customer.name", "booking.pickup",
				"payment.url"), Set.of(), true)).isEmpty();
	}

	@Test
	void thePlainTextComesFromTheHtml() {
		assertThat(EmailTemplateService.text("<html><head><title>T</title></head><body>"
				+ "<div style=\"display:none\">preview</div><p>Hello Emma,</p><p>Pay <a href=\"https://p.example\">here</a>"
				+ "</p><table><tr><td>Total</td><td>€138</td></tr></table></body></html>"))
			.isEqualTo("Hello Emma,\n\nPay here (https://p.example)\n\nTotal €138\n");
		assertThat(List.of(EmailTemplateCatalog.ALL.stream().map(EmailTemplateCatalog.Definition::audience).distinct()
			.toArray())).containsExactlyInAnyOrder("customer", "staff", "user");
	}

}
