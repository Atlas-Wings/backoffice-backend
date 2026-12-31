package ma.atlaswings.backoffice.payment;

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
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Online payment (design/batch-11-payments/api-contract.md): settings, starting a Stripe Checkout from the booking
 * form, the signed webhook (paid, expired, refunded, once per event), the client's cancel and the expiry job. Stripe
 * itself is faked (FakePaymentGateway); signatures use the real Stripe code with a fake test secret.
 */
class OnlinePaymentIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testpay01";

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController form;

	@Autowired
	private PaymentPublicController paymentController;

	@Autowired
	private OnlinePaymentService payments;

	private String original;

	private String productId;

	private String optionId;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1", String.class);
		clean();
		this.form.clearLimits();
		this.paymentController.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test pay', 95, true, NULL, 'booking', now(), now())""", category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Pay Tours', 'https://pay-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", """
				{"name":"Paid tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "prices":[{"peopleType":"adult","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":4}}],"faqs":[]}""".formatted(category)));
		this.productId = product.get("id").asString();
		this.optionId = product.get("options").get(0).get("id").asString();
		assertThat(product.get("payment").get("depositType").asString()).isEqualTo("default");
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM payment_checkouts");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test pay'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		if (this.original != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.original);
		}
	}

	@Test
	void theOwnerTurnsOnlinePaymentOn() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode before = ok(owner.get("/api/config/form-settings"));
		assertThat(before.get("version").asInt()).isEqualTo(3);
		assertThat(before.get("payment").get("onlineEnabled").asBoolean()).isFalse();
		assertThat(before.get("onlinePaymentAvailable").asBoolean()).isFalse();

		HttpResponse<String> bad = owner.put("/api/config/form-settings", settings(true, "percent", "30", true, 10));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("payment.timeToPayMinutes: 30 to 1440");
		JsonNode on = ok(owner.put("/api/config/form-settings", settings(true, "percent", "30", true, 30)));
		assertThat(on.get("onlinePaymentAvailable").asBoolean()).isTrue();
		assertThat(on.get("payment").get("defaultRule").get("depositValue").decimalValue()).isEqualByComparingTo("30");
		// A version 2 save (no payment section) keeps it.
		JsonNode kept = ok(owner.put("/api/config/form-settings", settings(true, "percent", "30", true, 30)
			.replace("\"version\":3", "\"version\":2").replaceAll(",\"payment\":\\{.*\\}\\}$", "}")));
		assertThat(kept.get("payment").get("onlineEnabled").asBoolean()).isTrue();
		// No Stripe key on the server: not available.
		this.paymentGateway.available = false;
		assertThat(ok(owner.get("/api/config/form-settings")).get("onlinePaymentAvailable").asBoolean()).isFalse();
		JsonNode publicForm = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId));
		assertThat(publicForm.get("formSettings").get("payment").get("available").asBoolean()).isFalse();
		assertThat(publicForm.get("product").get("payment").get("depositType").asString()).isEqualTo("percent");
	}

	@Test
	void aDepositPaidOnTheFormPageConfirmsTheBooking() throws Exception {
		ok(loggedIn("owner@example.com").put("/api/config/form-settings", settings(true, "percent", "30", false, 30)));
		Client visitor = client();
		// The form gets the Stripe.js key and the mode (batch 14).
		JsonNode publicPayment = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("formSettings").get("payment");
		assertThat(publicPayment.get("available").asBoolean()).isTrue();
		assertThat(publicPayment.get("publishableKey").asString()).isEqualTo("pk_test_fake_for_tests_only");
		assertThat(publicPayment.get("mode").asString()).isEqualTo("test");
		// "full" is not allowed by this rule.
		assertThat(visitor.post("/api/public/requests", request(2, "full")).body())
			.contains("\"payment\":\"full_not_allowed\"");

		JsonNode sent = created(visitor.post("/api/public/requests", request(2, "deposit")));
		String reference = sent.get("reference").asString();
		JsonNode payment = sent.get("payment");
		assertThat(payment.get("amount").decimalValue()).isEqualByComparingTo("12"); // 30 % of 40
		assertThat(payment.has("checkoutUrl")).isFalse();
		assertThat(payment.get("choice").asString()).isEqualTo("deposit");
		assertThat(payment.get("currency").asString()).isEqualTo("EUR");
		assertThat(payment.get("mode").asString()).isEqualTo("test");
		assertThat(this.paymentGateway.created).isEmpty(); // no Checkout page
		FakePaymentGateway.CreatedIntent intent = this.paymentGateway.intents.get(0);
		assertThat(payment.get("clientSecret").asString()).isEqualTo(intent.clientSecret());
		assertThat(intent.amount()).isEqualByComparingTo("12");
		assertThat(intent.customerEmail()).isEqualTo("emma@example.com");
		assertThat(intent.metadata()).containsEntry("reference", reference).containsEntry("choice", "deposit")
			.containsKey("bookingIds");
		assertThat(status(reference)).isEqualTo("AWAITING_PAYMENT");
		// Seats are held: 4 a day, 2 taken.
		assertThat(this.jdbc.queryForObject("SELECT sum(seats) FROM bookings WHERE status <> 'CANCELLED'", Integer.class))
			.isEqualTo(2);

		// A card refused: the booking keeps waiting (another card may be tried).
		assertThat(webhook(event("evt_fail_1", "payment_intent.payment_failed", """
				{"id":"%s","object":"payment_intent","status":"requires_payment_method",
				 "last_payment_error":{"code":"card_declined"}}""".formatted(intent.id()))).body()).contains("failed");
		assertThat(status(reference)).isEqualTo("AWAITING_PAYMENT");
		assertThat(ok(client().get("/api/public/payments/status?reference=" + reference)).get("status").asString())
			.isEqualTo("AWAITING_PAYMENT");

		// A wrong signature is refused.
		String paid = succeeded("evt_paid_1", intent.id(), 1200);
		HttpResponse<String> forged = client().header("Stripe-Signature", "t=" + Instant.now().getEpochSecond() + ",v1=00")
			.post("/api/public/payments/stripe/webhook", paid);
		assertThat(forged.statusCode()).isEqualTo(400);
		assertThat(forged.body()).contains("invalid_signature");

		// Paid: confirmed, amount paid, one payment record, the email.
		assertThat(webhook(paid).statusCode()).isEqualTo(200);
		assertThat(status(reference)).isEqualTo("CONFIRMED");
		assertThat(this.jdbc.queryForObject("SELECT payment_status FROM bookings WHERE reference = ?", String.class,
				reference)).isEqualTo("DEPOSIT_PAID");
		assertThat(this.mails.awaitTo("emma@example.com", 1)).hasSize(1); // sent in the background (batch 15)
		assertThat(this.mails.to("emma@example.com").get(0).subject()).contains(reference, "confirmed");
		// The same event again: nothing more.
		assertThat(webhook(paid).body()).contains("already handled");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM booking_payments", Integer.class)).isEqualTo(1);
		JsonNode status = ok(client().get("/api/public/payments/status?reference=" + reference));
		assertThat(status.get("status").asString()).isEqualTo("CONFIRMED");
		assertThat(status.get("paymentStatus").asString()).isEqualTo("DEPOSIT_PAID");
		assertThat(status.size()).isEqualTo(3); // reference, status, paymentStatus: no personal data

		// The back office sees the payment with its Stripe link.
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, reference);
		JsonNode booking = ok(loggedIn("owner@example.com").get("/api/bookings/" + id));
		assertThat(booking.get("payments").get(0).get("amount").decimalValue()).isEqualByComparingTo("12");
		assertThat(booking.get("payments").get(0).get("dashboardUrl").asString())
			.isEqualTo("https://dashboard.stripe.com/test/payments/" + intent.id());
		assertThat(booking.get("cardText").asString()).contains("Paid online: 12.00 EUR");

		// A refund made in Stripe (5 of 12).
		assertThat(webhook(event("evt_refund_1", "charge.refunded", """
				{"id":"ch_test_1","payment_intent":"%s","amount_refunded":500}""".formatted(intent.id()))).statusCode())
			.isEqualTo(200);
		assertThat(this.jdbc.queryForObject("SELECT amount_paid FROM bookings WHERE reference = ?",
				java.math.BigDecimal.class, reference)).isEqualByComparingTo("7");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM booking_payments WHERE kind = 'refund'", Integer.class))
			.isEqualTo(1);
		assertThat(status(reference)).isEqualTo("CONFIRMED");

		// A PaymentIntent made by a Checkout (payment link, transfer form) is not counted twice.
		assertThat(webhook(succeeded("evt_other_pi", "pi_from_a_checkout", 999)).body()).contains("unknown payment intent");
	}

	@Test
	void unpaidBookingsAreCancelledAndTheirSeatsFreed() throws Exception {
		ok(loggedIn("owner@example.com").put("/api/config/form-settings", settings(true, "fixed", "10", true, 30)));
		Client visitor = client();
		// Cancelled at Stripe.
		String first = created(visitor.post("/api/public/requests", request(2, "full"))).get("reference").asString();
		FakePaymentGateway.CreatedIntent intent = this.paymentGateway.intents.get(0);
		assertThat(intent.amount()).isEqualByComparingTo("40");
		assertThat(webhook(event("evt_can_1", "payment_intent.canceled",
				"{\"id\":\"" + intent.id() + "\",\"status\":\"canceled\"}")).statusCode()).isEqualTo(200);
		assertThat(status(first)).isEqualTo("CANCELLED");
		assertThat(this.jdbc.queryForObject("SELECT cancel_reason FROM bookings WHERE reference = ?", String.class, first))
			.isEqualTo("payment_cancelled");

		// Not paid in time (the job): the PaymentIntent is cancelled at Stripe too.
		String second = created(visitor.post("/api/public/requests", request(2, "deposit"))).get("reference").asString();
		String secondIntent = this.paymentGateway.intents.get(1).id();
		this.jdbc.update("UPDATE payment_checkouts SET expires_at = now() - interval '1 minute' WHERE status = 'open'");
		this.payments.expireOverdue();
		assertThat(status(second)).isEqualTo("CANCELLED");
		assertThat(this.jdbc.queryForObject("SELECT cancel_reason FROM bookings WHERE reference = ?", String.class, second))
			.isEqualTo("payment_expired");
		assertThat(this.paymentGateway.cancelledIntents).containsExactly(secondIntent);
		assertThat(this.paymentGateway.expired).isEmpty();
		// All seats are free again.
		assertThat(this.jdbc.queryForObject("SELECT coalesce(sum(seats), 0) FROM bookings WHERE status <> 'CANCELLED'",
				Integer.class)).isZero();
		// Paid anyway just after (the cancel came too late), the seats still free: confirmed again (batch 16).
		assertThat(webhook(succeeded("evt_late", secondIntent, 1000)).statusCode()).isEqualTo(200);
		assertThat(status(second)).isEqualTo("CONFIRMED");
		assertThat(this.jdbc.queryForObject("SELECT cancel_reason FROM bookings WHERE reference = ?", String.class, second))
			.isNull();
		assertThat(this.paymentGateway.refunds).isEmpty();
	}

	@Test
	void noOnlinePaymentWhenOffOrWhenStripeFails() throws Exception {
		Client visitor = client();
		// Off: a payment asked is refused; "Send request" still works as before.
		assertThat(visitor.post("/api/public/requests", request(1, "deposit")).body())
			.contains("\"payment\":\"not_available\"");
		JsonNode plain = created(visitor.post("/api/public/requests", request(1, null)));
		assertThat(plain.get("payment").isNull()).isTrue();
		assertThat(status(plain.get("reference").asString())).isEqualTo("NEW");

		// Stripe failing: 502, the booking cancelled (seats freed).
		ok(loggedIn("owner@example.com").put("/api/config/form-settings", settings(true, "percent", "30", true, 30)));
		this.paymentGateway.fail = true;
		HttpResponse<String> failed = visitor.post("/api/public/requests", request(1, "deposit"));
		assertThat(failed.statusCode()).isEqualTo(502);
		assertThat(failed.body()).contains("payment_unavailable");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE status = 'CANCELLED'", Integer.class))
			.isEqualTo(1);

		// No publishable key on the server: the booking form can't show card fields (payment links still work).
		this.paymentGateway.fail = false;
		this.paymentGateway.publishableKey = null;
		JsonNode publicPayment = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("formSettings").get("payment");
		assertThat(publicPayment.get("available").asBoolean()).isFalse();
		assertThat(publicPayment.has("publishableKey")).isFalse();
		assertThat(visitor.post("/api/public/requests", request(1, "full")).body())
			.contains("\"payment\":\"not_available\"");
		assertThat(ok(loggedIn("owner@example.com").get("/api/config/form-settings")).get("onlinePaymentAvailable")
			.asBoolean()).isTrue();
	}

	@Test
	void staffSendAPaymentLinkForAnExistingBooking() throws Exception {
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/form-settings", settings(true, "percent", "30", true, 30)));
		// A phone booking, NEW: 2 x 20 = 40, deposit 30 % = 12.
		String id = JSON.readTree(owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":2},"status":"NEW",
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78","email":"emma@example.com"}}"""
			.formatted(this.productId, this.optionId, this.day)).body()).get("id").asString();
		String path = "/api/bookings/" + id + "/payment-link";
		assertThat(owner.delete(path).statusCode()).isEqualTo(404);
		HttpResponse<String> tooMuch = owner.post(path, "{\"amount\":50}");
		assertThat(tooMuch.statusCode()).isEqualTo(400);
		assertThat(tooMuch.body()).contains("amount: 0.01 to 40.00 EUR");

		JsonNode deposit = created(owner.post(path, "{\"amount\":\"deposit\"}"));
		assertThat(deposit.get("amount").decimalValue()).isEqualByComparingTo("12");
		assertThat(deposit.get("url").asString()).startsWith("https://checkout.stripe.test/");
		// A new link ends the open one; the booking shows the open link.
		JsonNode balance = created(owner.post(path, "{\"amount\":\"balance\"}"));
		assertThat(balance.get("amount").decimalValue()).isEqualByComparingTo("40");
		assertThat(this.paymentGateway.expired).contains(this.paymentGateway.created.get(0).sessionId());
		assertThat(ok(owner.get("/api/bookings/" + id)).get("paymentLink").get("url").asString())
			.isEqualTo(balance.get("url").asString());
		// Emailed to the client.
		assertThat(ok(owner.post(path + "/send-email", "")).get("sentTo").asString()).isEqualTo("emma@example.com");
		// (The first email is the "request received" of the booking added by hand, owner 2026-12-31.)
		assertThat(this.mails.to("emma@example.com").stream()
			.filter((m) -> m.subject().startsWith("Payment link"))
			.findFirst()
			.orElseThrow()
			.text()).contains(balance.get("url").asString());

		// The old link ran out at Stripe: nothing changes on the booking.
		assertThat(webhook(event("evt_link_exp", "checkout.session.expired",
				"{\"id\":\"" + this.paymentGateway.created.get(0).sessionId() + "\"}")).statusCode()).isEqualTo(200);
		assertThat(this.jdbc.queryForObject("SELECT status FROM bookings WHERE id = ?::uuid", String.class, id))
			.isEqualTo("NEW");
		// Paid: fully paid, NEW -> CONFIRMED (paid at least the deposit).
		assertThat(webhook(completed("evt_link_paid", this.paymentGateway.created.get(1).sessionId(), 4000, "pi_link_1"))
			.statusCode()).isEqualTo(200);
		assertThat(this.jdbc.queryForObject("SELECT status || ' ' || payment_status || ' ' || amount_paid FROM bookings "
				+ "WHERE id = ?::uuid", String.class, id)).isEqualTo("CONFIRMED FULLY_PAID 40.00");
		assertThat(ok(owner.get("/api/bookings/" + id)).get("paymentLink").isNull()).isTrue();
		// Nothing left to pay; a cancelled booking can't get a link; no Stripe key = 503.
		assertThat(owner.post(path, "{\"amount\":\"balance\"}").body()).contains("nothing_to_pay");
		this.paymentGateway.available = false;
		assertThat(owner.post(path, "{\"amount\":\"balance\"}").statusCode()).isEqualTo(503);
	}

	@Test
	void theBackOfficeShowsHowEachPaymentWasMade() throws Exception {
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/form-settings", settings(true, "percent", "30", true, 30)));
		// Three customers pay: a card, Google Pay, Apple Pay (Stripe's charge details, faked).
		String[][] cases = { { "CARD", "visa", "4242" }, { "GOOGLE_PAY", "mastercard", "4444" },
				{ "APPLE_PAY", "amex", "0005" } };
		String[] references = new String[3];
		for (int i = 0; i < 3; i++) {
			references[i] = created(client().post("/api/public/requests",
					request(1, "full").replace("emma@example.com", "client" + i + "@example.com"))).get("reference")
				.asString();
			String intent = this.paymentGateway.intents.get(i).id();
			this.paymentGateway.details.put(intent, new PaymentGateway.PaymentDetails(
					PaymentMethod.valueOf(cases[i][0]), cases[i][1], cases[i][2]));
			assertThat(webhook(succeeded("evt_m" + i, intent, 2000)).statusCode()).isEqualTo(200);
		}
		for (int i = 0; i < 3; i++) {
			String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
					references[i]);
			JsonNode payment = ok(owner.get("/api/bookings/" + id)).get("payments").get(0);
			assertThat(payment.get("method").asString()).isEqualTo(cases[i][0]);
			assertThat(payment.get("cardBrand").asString()).isEqualTo(cases[i][1]);
			assertThat(payment.get("last4").asString()).isEqualTo(cases[i][2]);
			assertThat(payment.get("provider").asString()).isEqualTo("stripe");
			assertThat(payment.get("recordedBy").isNull()).isTrue();
		}
		JsonNode list = ok(owner.get("/api/bookings?size=50"));
		for (int i = 0; i < 3; i++) {
			JsonNode r = row(list, references[i]);
			assertThat(r.get("paymentMethod").asString()).isEqualTo(cases[i][0]);
			assertThat(r.get("paymentCardBrand").asString()).isEqualTo(cases[i][1]);
			assertThat(r.get("paymentLast4").asString()).isEqualTo(cases[i][2]);
			assertThat(r.get("paymentRecordedBy").isNull()).isTrue();
		}
		// Stripe's details map: a wallet pays with a card.
		assertThat(PaymentMethod.fromStripe("card", null)).isEqualTo(PaymentMethod.CARD);
		assertThat(PaymentMethod.fromStripe("card", "google_pay")).isEqualTo(PaymentMethod.GOOGLE_PAY);
		assertThat(PaymentMethod.fromStripe("card", "apple_pay")).isEqualTo(PaymentMethod.APPLE_PAY);
		assertThat(PaymentMethod.fromStripe("link", null)).isEqualTo(PaymentMethod.LINK);
		assertThat(PaymentMethod.fromStripe("paypal", null)).isEqualTo(PaymentMethod.PAYPAL);
		assertThat(PaymentMethod.fromStripe("sepa_debit", null)).isEqualTo(PaymentMethod.OTHER);
	}

	@Test
	void moneyEnteredByHandNeedsAMethod() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = JSON.readTree(owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":2},"status":"NEW",
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78","email":"emma@example.com"}}"""
			.formatted(this.productId, this.optionId, this.day)).body()).get("id").asString();
		String path = "/api/bookings/" + id + "/payment";
		HttpResponse<String> none = owner.put(path, "{\"amountPaid\":12}");
		assertThat(none.statusCode()).isEqualTo(400);
		assertThat(none.body()).contains("method: required (one of CARD, GOOGLE_PAY, APPLE_PAY, PAYPAL, CASH)");
		assertThat(owner.put(path, "{\"amountPaid\":12,\"method\":\"BANK_TRANSFER\"}").body())
			.contains("method: one of CARD, GOOGLE_PAY, APPLE_PAY, PAYPAL, CASH");
		assertThat(owner.put(path, "{\"amountPaid\":12,\"method\":\"LINK\"}").statusCode()).isEqualTo(400);
		// 12 paid by Google Pay on the phone: a manual payment row.
		JsonNode paid = ok(owner.put(path, "{\"amountPaid\":12,\"method\":\"google_pay\"}"));
		JsonNode row = paid.get("payments").get(0);
		assertThat(row.get("provider").asString()).isEqualTo("manual");
		assertThat(row.get("kind").asString()).isEqualTo("payment");
		assertThat(row.get("method").asString()).isEqualTo("GOOGLE_PAY");
		assertThat(row.get("amount").decimalValue()).isEqualByComparingTo("12");
		assertThat(row.get("dashboardUrl").isNull()).isTrue();
		assertThat(row.get("recordedBy").get("name").asString()).isNotBlank();
		assertThat(paid.get("cardText").asString()).doesNotContain("Paid online");
		String reference = paid.get("reference").asString();
		JsonNode listRow = row(ok(owner.get("/api/bookings?size=50")), reference);
		assertThat(listRow.get("paymentMethod").asString()).isEqualTo("GOOGLE_PAY");
		assertThat(listRow.get("paymentRecordedBy").get("name").asString()).isNotBlank();
		assertThat(listRow.get("paymentLast4").isNull()).isTrue();
		// Down to 5 without a method: a refund of 7, the same method.
		JsonNode down = ok(owner.put(path, "{\"amountPaid\":5}"));
		assertThat(down.get("payments").get(0).get("kind").asString()).isEqualTo("refund");
		assertThat(down.get("payments").get(0).get("amount").decimalValue()).isEqualByComparingTo("7");
		assertThat(down.get("payments").get(0).get("method").asString()).isEqualTo("GOOGLE_PAY");
		// An older booking paid by hand (no rows): shown as cash; nothing paid: no method.
		this.jdbc.update("DELETE FROM booking_payments WHERE booking_id = ?::uuid", id);
		assertThat(row(ok(owner.get("/api/bookings?size=50")), reference).get("paymentMethod").asString())
			.isEqualTo("CASH");
		this.jdbc.update("UPDATE bookings SET amount_paid = 0 WHERE id = ?::uuid", id);
		assertThat(row(ok(owner.get("/api/bookings?size=50")), reference).get("paymentMethod").isNull()).isTrue();
	}

	private static JsonNode row(JsonNode page, String reference) {
		for (JsonNode item : page.get("items")) {
			if (item.get("reference").asString().equals(reference)) {
				return item;
			}
		}
		throw new AssertionError("no row " + reference);
	}

	// ---------------------------------------------------------------- helpers

	private String status(String reference) {
		return this.jdbc.queryForObject("SELECT status FROM bookings WHERE reference = ?", String.class, reference);
	}

	private HttpResponse<String> webhook(String payload) throws Exception {
		long t = Instant.now().getEpochSecond();
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(FakePaymentGateway.WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		String signature = HexFormat.of().formatHex(mac.doFinal((t + "." + payload).getBytes(StandardCharsets.UTF_8)));
		return client().header("Stripe-Signature", "t=" + t + ",v1=" + signature)
			.post("/api/public/payments/stripe/webhook", payload);
	}

	private static String completed(String eventId, String sessionId, long cents, String intent) {
		return event(eventId, "checkout.session.completed", """
				{"id":"%s","object":"checkout.session","payment_status":"paid","amount_total":%d,"payment_intent":"%s"}"""
			.formatted(sessionId, cents, intent));
	}

	private static String succeeded(String eventId, String intentId, long cents) {
		return event(eventId, "payment_intent.succeeded", """
				{"id":"%s","object":"payment_intent","status":"succeeded","amount_received":%d}"""
			.formatted(intentId, cents));
	}

	private static String event(String id, String type, String object) {
		return "{\"id\":\"" + id + "\",\"object\":\"event\",\"type\":\"" + type + "\",\"data\":{\"object\":" + object
				+ "}}";
	}

	private static String settings(boolean online, String type, String value, boolean full, int minutes) {
		return """
				{"version":3,"dates":{"minNoticeHours":24,"maxMonthsAhead":6,"firstSlot":"08:00","lastSlot":"20:00",
				 "slotStepMinutes":15},"tickets":{"maxPerBooking":15,"infantsCountTowardMax":true},
				 "contact":{"languages":["en","fr"],"allowPasteConfirmEmail":true},"help":{"whatsappNumber":null},
				 "payment":{"onlineEnabled":%s,"defaultRule":{"depositType":"%s","depositValue":%s,"allowFullPayment":%s},
				   "timeToPayMinutes":%d}}""".formatted(online, type, value, full, minutes).replace("\n", "");
	}

	private String request(int adults, String payment) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, adults,
					(payment != null) ? "\"payment\":\"" + payment + "\"," : "", Instant.now().minusSeconds(60));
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
