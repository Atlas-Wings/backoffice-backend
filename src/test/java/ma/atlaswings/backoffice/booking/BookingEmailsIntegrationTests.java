package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import ma.atlaswings.backoffice.FakePaymentGateway;
import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The receipt emails (design/batch-15/receipt-emails-contract.md): "New booking" to the owner and managers,
 * "Booking confirmed" to the customer, when a form booking is sent, paid, or confirmed by staff.
 */
class BookingEmailsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testmail1";

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController form;

	@Autowired
	private BookingEmails bookingEmails;

	private String original;

	private String productId;

	private String optionId;

	private String quadId;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1", String.class);
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test mail', 95, true, NULL, 'booking', now(), now())""", category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Mail Tours', 'https://mail-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> product = owner.post("/api/products", """
				{"name":"Agafay sunset","categoryId":"%s","freeCancellationHours":24,
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "extras":[{"type":"experience","item":"quad","name":"Quad bike","pricing":"perGroup","price":40}],
				 "options":[{"name":"Sunset with dinner","tier":"CLASSIC","privacy":"shared","startTimes":["16:00"],
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":45}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}""".formatted(category));
		assertThat(product.statusCode()).as(product.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(product.body());
		this.productId = p.get("id").asString();
		this.optionId = p.get("options").get(0).get("id").asString();
		this.quadId = p.get("extras").get(0).get("id").asString();
		settings(owner, false);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM payment_checkouts");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test mail'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		if (this.original != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.original);
		}
	}

	@Test
	void sendRequestTellsTheStaffAndConfirmingTellsTheCustomer() throws Exception {
		HttpResponse<String> sent = client().post("/api/public/requests", request(null));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();

		// Staff: owner and manager (not the driver); nothing to the customer yet.
		assertThat(this.mails.to("emma@example.com")).isEmpty();
		assertThat(this.mails.to("driver@example.com")).isEmpty();
		assertThat(this.mails.to("manager@example.com")).hasSize(1);
		MailMessage staff = this.mails.to("owner@example.com").get(0);
		assertThat(staff.subject()).startsWith("New booking " + reference + ": Agafay sunset, ");
		assertThat(staff.html()).contains("Agafay sunset", "Sunset with dinner", "16:00", "2 travelers",
				"Travelers × 2", "€45 each", "€90", "Quad", "€40", "Total", "€130", "Pay on the day",
				"Free cancellation", reference, "https://wa.me/212650123456", "Emma Laurent", "+33612345678",
				"Open in the back office", "/bookings?booking=", "Mail Tours");
		// Absolute image URLs; no personal data in any link.
		assertThat(staff.html()).doesNotContain("src=\"/api");
		assertThat(staff.html()).doesNotContainPattern("href=\"[^\"]*(emma|Laurent|33612345678)");
		assertThat(staff.text()).contains("Booking reference: " + reference, "Travelers × 2 (€45 each): €90",
				"Customer: Emma Laurent");

		// Staff confirm it: the receipt to the customer.
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, reference);
		HttpResponse<String> confirmed = loggedIn("owner@example.com").post("/api/bookings/" + id + "/confirm", "");
		assertThat(confirmed.statusCode()).as(confirmed.body()).isEqualTo(200);
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		MailMessage customer = this.mails.to("emma@example.com").get(0);
		assertThat(customer.subject()).isEqualTo("Your booking " + reference + " is confirmed");
		assertThat(customer.html()).contains("Your booking is confirmed", "Thank you, Emma", reference, "€130",
				"Pay on the day", "Help on WhatsApp").doesNotContain("Open in the back office");
		assertThat(this.mails.to("owner@example.com")).hasSize(1); // no second staff email
	}

	@Test
	void aPaidBookingTellsBothOnlyWhenPaid() throws Exception {
		settings(loggedIn("owner@example.com"), true);
		HttpResponse<String> sent = client().post("/api/public/requests", request("deposit"));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		// Not paid yet: nothing.
		assertThat(this.mails.count()).isZero();

		String intent = this.paymentGateway.intents.get(0).id();
		assertThat(webhook(intent, 3900).statusCode()).isEqualTo(200); // 30 % of 130
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		MailMessage customer = this.mails.to("emma@example.com").get(0);
		assertThat(customer.subject()).isEqualTo("Your booking " + reference + " is confirmed");
		assertThat(customer.html()).contains("Paid online", "€39", "Left to pay on the day", "€91");
		assertThat(this.mails.to("emma@example.com")).hasSize(1);
		assertThat(this.mails.to("owner@example.com").get(0).html()).contains("Paid online on the booking form",
				"Paid online");
		assertThat(this.mails.to("manager@example.com")).hasSize(1);
	}

	@Test
	void sendRequestDoesNotWaitForTheMailService() throws Exception {
		// A mail service that takes 3 s per email: the request answers at once, the emails still go out.
		this.mails.delayMillis = 3000;
		long start = System.nanoTime();
		HttpResponse<String> sent = client().post("/api/public/requests", request(null));
		long ms = (System.nanoTime() - start) / 1_000_000;
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(ms).as("the request took %d ms", ms).isLessThan(2500);
		assertThat(this.mails.count()).isZero();
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		assertThat(this.mails.awaitTo("owner@example.com", 1).get(0).subject()).startsWith("New booking " + reference);
		assertThat(this.mails.awaitTo("manager@example.com", 1)).hasSize(1);
	}

	// ---------------------------------------------------------------- helpers

	private void settings(Client owner, boolean online) throws Exception {
		HttpResponse<String> saved = owner.put("/api/config/form-settings", """
				{"version":3,"dates":{"minNoticeHours":24,"maxMonthsAhead":6,"firstSlot":"08:00","lastSlot":"20:00",
				 "slotStepMinutes":15},"tickets":{"maxPerBooking":15,"infantsCountTowardMax":true},
				 "contact":{"languages":["en","fr"],"allowPasteConfirmEmail":true},"help":{"whatsappNumber":"+212 650 123456"},
				 "payment":{"onlineEnabled":%s,"defaultRule":{"depositType":"percent","depositValue":30,
				   "allowFullPayment":true},"timeToPayMinutes":30}}""".formatted(online).replace("\n", ""));
		assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
	}

	private String request(String payment) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"16:00","tickets":{"traveler":2},
				 "extras":[{"id":"%s","quantity":1}],
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, this.quadId,
					(payment != null) ? "\"payment\":\"" + payment + "\"," : "", Instant.now().minusSeconds(60));
	}

	private HttpResponse<String> webhook(String intent, long cents) throws Exception {
		String payload = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\",\"type\":\"payment_intent.succeeded\","
				+ "\"data\":{\"object\":{\"id\":\"" + intent + "\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
				+ "\"amount_received\":" + cents + "}}}";
		long t = Instant.now().getEpochSecond();
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(FakePaymentGateway.WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		String signature = HexFormat.of().formatHex(mac.doFinal((t + "." + payload).getBytes(StandardCharsets.UTF_8)));
		return client().header("Stripe-Signature", "t=" + t + ",v1=" + signature)
			.post("/api/public/payments/stripe/webhook", payload);
	}

}
