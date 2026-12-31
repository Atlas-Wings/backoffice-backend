package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batch 16 (design/batch-16/spot-hold-contract.md): the booking form holds the spots for holdMinutes; holds take
 * seats (not for their own customer), at most 2 per visitor, replaced on a change, converted by the booking.
 */
class SpotHoldIntegrationTests extends IntegrationTestBase {

	private static final String CORNERS = ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings.Appearance.DEFAULT_CORNERS;



	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testhold1";

	@Autowired
	private PublicFormController form;

	@Autowired
	private SpotHolds holds;

	private String original;

	private String productId;

	private String optionId;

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
				VALUES (?, 'Test hold', 95, true, NULL, 'booking', now(), now())""", category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Hold Tours', 'https://hold-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		HttpResponse<String> product = loggedIn("owner@example.com").post("/api/products", """
				{"name":"Small group tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":4}}],"faqs":[]}""".formatted(category));
		assertThat(product.statusCode()).as(product.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(product.body());
		this.productId = p.get("id").asString();
		this.optionId = p.get("options").get(0).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("UPDATE booking_forms SET active = TRUE WHERE key = 'booking'");
		this.jdbc.update("DELETE FROM booking_holds");
		this.jdbc.update("DELETE FROM booking_leads");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM payment_checkouts");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test hold'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		if (this.original != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.original);
		}
	}

	@Test
	void holdsTakeSeatsExceptForTheirOwnCustomer() throws Exception {
		Client alice = visitor("10.0.0.1");
		Client bob = visitor("10.0.0.2");
		JsonNode a = created(alice.post("/api/public/holds?brand=" + BRAND, hold(3, null)));
		String token = a.get("token").asString();
		assertThat(token).hasSizeGreaterThan(30);
		assertThat(a.get("holdMinutes").asInt()).isEqualTo(15);
		assertThat(a.get("seatsLeft").asInt()).isEqualTo(1);
		assertThat(Instant.parse(a.get("expiresAt").asString()))
			.isEqualTo(Instant.parse(a.get("serverNow").asString()).plusSeconds(15 * 60)
				.truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
		// Others see 1 seat left; Alice sees her own 3 as free.
		assertThat(seatsLeft(bob, null)).isEqualTo(1);
		assertThat(seatsLeft(alice, token)).isEqualTo(4);
		// Bob: 2 is too many, 1 fits, then the time is full.
		HttpResponse<String> notEnough = bob.post("/api/public/holds?brand=" + BRAND, hold(2, null));
		assertThat(notEnough.statusCode()).isEqualTo(409);
		assertThat(JSON.readTree(notEnough.body()).get("error").asString()).isEqualTo("not_enough");
		assertThat(JSON.readTree(notEnough.body()).get("seatsLeft").asInt()).isEqualTo(1);
		created(bob.post("/api/public/holds?brand=" + BRAND, hold(1, null)));
		HttpResponse<String> full = visitor("10.0.0.3").post("/api/public/holds?brand=" + BRAND, hold(1, null));
		assertThat(full.statusCode()).isEqualTo(409);
		assertThat(JSON.readTree(full.body()).get("error").asString()).isEqualTo("full");
		// A request without a hold can't take Alice's seats either.
		HttpResponse<String> plain = visitor("10.0.0.4").post("/api/public/requests", request(1, null));
		assertThat(plain.statusCode()).isEqualTo(400);
		assertThat(plain.body()).contains("\"date\":\"full\"");
		// The back office sees the held seats as taken too.
		JsonNode quote = JSON.readTree(loggedIn("owner@example.com").post("/api/bookings/quote", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":1},
				 "customer":{"fullName":"Phone client","phone":"+33 6 12 34 56 78"}}"""
			.formatted(this.productId, this.optionId, this.day)).body());
		assertThat(quote.toString()).contains("0 seats left");

		// Released (page leave): the seats are free at once; GET says RELEASED.
		assertThat(alice.post("/api/public/holds/" + token + "/release", "").statusCode()).isEqualTo(204);
		assertThat(alice.post("/api/public/holds/unknown-token/release", "").statusCode()).isEqualTo(204);
		assertThat(ok(alice.get("/api/public/holds/" + token)).get("status").asString()).isEqualTo("RELEASED");
		assertThat(seatsLeft(bob, null)).isEqualTo(3);
		assertThat(alice.get("/api/public/holds/nope").statusCode()).isEqualTo(404);
	}

	@Test
	void aNewHoldReplacesTheOldOneAndAVisitorHoldsTwoAtMost() throws Exception {
		Client alice = visitor("10.0.1.1");
		String first = created(alice.post("/api/public/holds?brand=" + BRAND, hold(3, null))).get("token").asString();
		// 4 tickets: only fits because the old hold (3) is released in the same step.
		JsonNode second = created(alice.post("/api/public/holds?brand=" + BRAND, hold(4, first)));
		assertThat(second.get("seatsLeft").asInt()).isZero();
		assertThat(ok(alice.get("/api/public/holds/" + first)).get("status").asString()).isEqualTo("RELEASED");
		// Two ACTIVE holds at most: with one more (1 seat each after a release), a third is refused.
		assertThat(alice.post("/api/public/holds/" + second.get("token").asString() + "/release", "").statusCode())
			.isEqualTo(204);
		created(alice.post("/api/public/holds?brand=" + BRAND, hold(1, null)));
		created(alice.post("/api/public/holds?brand=" + BRAND, hold(1, null)));
		HttpResponse<String> third = alice.post("/api/public/holds?brand=" + BRAND, hold(1, null));
		assertThat(third.statusCode()).isEqualTo(429);
		assertThat(JSON.readTree(third.body()).get("error").asString()).isEqualTo("too_many_holds");
		// Another visitor is not counted with Alice.
		created(visitor("10.0.1.2").post("/api/public/holds?brand=" + BRAND, hold(1, null)));
	}

	@Test
	void theBookingConvertsTheHold() throws Exception {
		Client alice = visitor("10.0.2.1");
		JsonNode held = created(alice.post("/api/public/holds?brand=" + BRAND, hold(4, null)));
		String token = held.get("token").asString();
		// The day is full for everybody else, but Alice books her 4 held seats.
		HttpResponse<String> sent = alice.post("/api/public/requests", request(4, token));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		assertThat(ok(alice.get("/api/public/holds/" + token)).get("status").asString()).isEqualTo("CONVERTED");
		assertThat(this.jdbc.queryForObject("""
				SELECT b.reference FROM booking_holds h JOIN bookings b ON b.id = h.booking_id WHERE h.token = ?""",
				String.class, token)).isEqualTo(reference);
		// The converted hold no longer counts: the booking's 4 seats do (still 0 left, not -4).
		assertThat(seatsLeft(visitor("10.0.2.9"), null)).isZero();
		// A used hold can't book again.
		HttpResponse<String> again = visitor("10.0.2.2").post("/api/public/requests",
				request(4, token).replace("emma@example.com", "paul@example.com"));
		assertThat(again.statusCode()).isEqualTo(409);
		assertThat(again.body()).contains("hold_expired");
	}

	@Test
	void aFormTurnedOffRefusesNewRequestsButAStartedHoldFinishes() throws Exception {
		Client owner = loggedIn("owner@example.com");
		Client alice = visitor("10.0.9.1");
		// Alice holds while the form is on; then the owner turns the form off (design/form-off).
		String token = created(alice.post("/api/public/holds?brand=" + BRAND, hold(2, null))).get("token").asString();
		ok(owner.patch("/api/config/booking-forms/booking/active", "{\"active\":false}"));
		Client bob = visitor("10.0.9.2");
		String month = java.time.YearMonth.from(this.day).toString();
		String promo = "{\"code\":\"NOPE\",\"kind\":\"booking\",\"productId\":\"" + this.productId + "\",\"total\":40";
		// Every call that starts something new: 410 form_off with what the off page needs (no product data).
		for (HttpResponse<String> refused : List.of(
				bob.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId),
				bob.get("/api/public/availability?brand=" + BRAND + "&product=" + this.productId + "&month=" + month),
				bob.post("/api/public/holds?brand=" + BRAND, hold(1, null)),
				bob.post("/api/public/leads?brand=" + BRAND, hold(1, null)),
				bob.post("/api/public/promo/check?brand=" + BRAND, promo + "}"),
				bob.post("/api/public/requests", request(1, null)))) {
			assertThat(refused.statusCode()).as(refused.body()).isEqualTo(410);
			assertThat(refused.body()).contains("\"error\":\"form_off\"", "\"brand\"", "\"logoUrl\"",
					"\"appearance\"", "\"languages\"", "\"helpWhatsapp\"").doesNotContain("\"options\"");
		}
		// Alice's hold, made before, still finishes: her promo check and her request go through.
		assertThat(alice.post("/api/public/promo/check?brand=" + BRAND, promo + ",\"holdToken\":\"" + token + "\"}")
			.body()).contains("promo_invalid").doesNotContain("form_off");
		assertThat(ok(alice.get("/api/public/holds/" + token)).get("status").asString()).isEqualTo("ACTIVE");
		HttpResponse<String> sent = alice.post("/api/public/requests", request(2, token));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		// A hold that has ended counts as new: refused.
		this.jdbc.update("UPDATE booking_forms SET active = TRUE WHERE key = 'booking'");
		String late = created(visitor("10.0.9.3").post("/api/public/holds?brand=" + BRAND, hold(1, null))).get("token")
			.asString();
		ok(owner.patch("/api/config/booking-forms/booking/active", "{\"active\":false}"));
		this.jdbc.update("UPDATE booking_holds SET expires_at = now() - interval '1 second' WHERE token = ?", late);
		assertThat(visitor("10.0.9.3").post("/api/public/requests", request(1, late).replace("emma@", "ines@")).body())
			.contains("form_off");
		// The product, its category and the website catalog are not touched.
		assertThat(this.jdbc.queryForObject("SELECT active FROM products WHERE id = ?::uuid", Boolean.class,
				this.productId)).isTrue();
		assertThat(client().get("/api/public/catalog?brand=" + BRAND).body()).contains("Small group tour");
		// On again: back to normal at once.
		ok(owner.patch("/api/config/booking-forms/booking/active", "{\"active\":true}"));
		assertThat(bob.get("/api/public/form?brand=" + BRAND + "&product=" + this.productId).statusCode())
			.isEqualTo(200);
		assertThat(this.jdbc.queryForList("""
				SELECT action FROM audit_log WHERE target_type = 'BOOKING_FORM' AND target_id = 'booking'
				ORDER BY id""", String.class)).containsSubsequence("BOOKING_FORM_DEACTIVATED", "BOOKING_FORM_ACTIVATED");
	}

	@Test
	void anExpiredOrChangedHoldCantBook() throws Exception {
		Client alice = visitor("10.0.3.1");
		String token = created(alice.post("/api/public/holds?brand=" + BRAND, hold(2, null))).get("token").asString();
		// Other tickets than held.
		HttpResponse<String> changed = alice.post("/api/public/requests", request(3, token));
		assertThat(changed.statusCode()).isEqualTo(409);
		assertThat(changed.body()).contains("hold_mismatch");
		// Past its time: EXPIRED (GET at once, the job writes it), and refused.
		this.jdbc.update("UPDATE booking_holds SET expires_at = now() - interval '1 second' WHERE token = ?", token);
		assertThat(ok(alice.get("/api/public/holds/" + token)).get("status").asString()).isEqualTo("EXPIRED");
		HttpResponse<String> late = alice.post("/api/public/requests", request(2, token));
		assertThat(late.statusCode()).isEqualTo(409);
		assertThat(late.body()).contains("hold_expired");
		this.holds.expire();
		assertThat(this.jdbc.queryForObject("SELECT status FROM booking_holds WHERE token = ?", String.class, token))
			.isEqualTo("EXPIRED");
		// An expired hold takes no seats.
		assertThat(seatsLeft(visitor("10.0.3.9"), null)).isEqualTo(4);
	}

	@Test
	void twoVisitorsRaceForTheLastSeats() throws Exception {
		created(visitor("10.0.4.1").post("/api/public/holds?brand=" + BRAND, hold(3, null)));
		int n = 4;
		CountDownLatch go = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(n);
		List<Integer> codes = new ArrayList<>();
		try {
			List<Future<HttpResponse<String>>> sent = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				Client v = visitor("10.0.4." + (10 + i));
				sent.add(pool.submit(() -> {
					go.await();
					return v.post("/api/public/holds?brand=" + BRAND, hold(1, null));
				}));
			}
			go.countDown();
			for (Future<HttpResponse<String>> f : sent) {
				codes.add(f.get(60, TimeUnit.SECONDS).statusCode());
			}
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(codes.stream().filter((c) -> c == 201).count()).isEqualTo(1);
		assertThat(codes.stream().filter((c) -> c == 409).count()).isEqualTo(n - 1);
		assertThat(this.jdbc.queryForObject("SELECT sum(seats) FROM booking_holds WHERE status = 'ACTIVE'", Integer.class))
			.isEqualTo(4);
	}

	@Test
	void theHoldTimeIsASetting() throws Exception {
		Client owner = loggedIn("owner@example.com");
		assertThat(ok(owner.get("/api/config/form-settings")).get("payment").get("holdMinutes").asInt()).isEqualTo(15);
		HttpResponse<String> bad = owner.put("/api/config/form-settings", settings(4));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("payment.holdMinutes");
		ok(owner.put("/api/config/form-settings", settings(20)));
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId)).get("formSettings")
			.get("payment").get("holdMinutes").asInt()).isEqualTo(20);
		JsonNode held = created(visitor("10.0.5.1").post("/api/public/holds?brand=" + BRAND, hold(1, null)));
		assertThat(held.get("holdMinutes").asInt()).isEqualTo(20);
		// Left out on a save: kept.
		ok(owner.put("/api/config/form-settings", settings(20).replace(",\"holdMinutes\":20", "")));
		assertThat(ok(owner.get("/api/config/form-settings")).get("payment").get("holdMinutes").asInt()).isEqualTo(20);
	}

	@Test
	void thePayDeadlineIsTheHoldsEndWithAGraceForAPaymentInProgress() throws Exception {
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/form-settings", settings(15).replace("\"onlineEnabled\":false", "\"onlineEnabled\":true")));
		Client alice = visitor("10.0.6.1");
		JsonNode held = created(alice.post("/api/public/holds?brand=" + BRAND, hold(4, null)));
		JsonNode sent = created(alice.post("/api/public/requests", request(4, held.get("token").asString())
			.replace("\"website\"", "\"payment\":\"deposit\",\"website\"")));
		// The time to pay is the hold's end (no new clock).
		assertThat(sent.get("payment").get("expiresAt").asString()).isEqualTo(held.get("expiresAt").asString());
		String reference = sent.get("reference").asString();
		String intent = this.paymentGateway.intents.get(0).id();

		// Past the deadline with 3-D Secure still open: it waits (grace, 5 min).
		this.jdbc.update("UPDATE payment_checkouts SET expires_at = now() - interval '1 minute'");
		this.paymentGateway.intentStatuses.put(intent, "requires_action");
		this.payments.expireOverdue();
		assertThat(status(reference)).isEqualTo("AWAITING_PAYMENT");
		assertThat(this.paymentGateway.cancelledIntents).isEmpty();
		// After the grace: cancelled, and the PaymentIntent cancelled at Stripe.
		this.jdbc.update("UPDATE payment_checkouts SET expires_at = now() - interval '6 minutes'");
		this.payments.expireOverdue();
		assertThat(status(reference)).isEqualTo("CANCELLED");
		assertThat(this.paymentGateway.cancelledIntents).containsExactly(intent);

		// Paid anyway (the cancel came too late), the seats still free: confirmed again, the normal emails.
		assertThat(webhook(intent, 2400).statusCode()).isEqualTo(200);
		assertThat(status(reference)).isEqualTo("CONFIRMED");
		assertThat(this.mails.awaitTo("emma@example.com", 1).get(0).subject()).contains(reference, "confirmed");
		assertThat(this.paymentGateway.refunds).isEmpty();
	}

	@Test
	void anUnpaidCancelledBookingOpensItsLeadAgainAPaidOneKeepsItConverted() throws Exception {
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/form-settings", settings(15).replace("\"onlineEnabled\":false", "\"onlineEnabled\":true")));
		Client alice = visitor("10.0.8.1");
		String lead = JSON.readTree(alice.post("/api/public/leads?brand=" + BRAND, hold(2, null)).body()).get("token")
			.asString();
		ok204(alice.put("/api/public/leads/" + lead, "{\"fullName\":\"Emma Laurent\",\"step\":3}"));
		JsonNode held = created(alice.post("/api/public/holds?brand=" + BRAND, hold(2, null)));
		JsonNode sent = created(alice.post("/api/public/requests", request(2, held.get("token").asString())
			.replace("\"website\"", "\"payment\":\"full\",\"leadToken\":\"" + lead + "\",\"website\"")));
		String reference = sent.get("reference").asString();
		assertThat(leadStatus(lead)).isEqualTo("CONVERTED");
		// The client never pays: the booking is cancelled, the lead is open again (its booking kept as history).
		this.jdbc.update("UPDATE payment_checkouts SET expires_at = now() - interval '1 minute'");
		this.payments.expireOverdue();
		assertThat(status(reference)).isEqualTo("CANCELLED");
		assertThat(leadStatus(lead)).isEqualTo("NEW");
		assertThat(this.jdbc.queryForObject("SELECT booking_id IS NOT NULL FROM booking_leads WHERE token = ?",
				Boolean.class, lead)).isTrue();

		// Sent again and paid this time: converted for good.
		JsonNode held2 = created(alice.post("/api/public/holds?brand=" + BRAND, hold(2, null)));
		JsonNode sent2 = created(alice.post("/api/public/requests", request(2, held2.get("token").asString())
			.replace("\"website\"", "\"payment\":\"full\",\"leadToken\":\"" + lead + "\",\"website\"")
			.replace("emma@example.com", "emma2@example.com")));
		String intent = this.paymentGateway.intents.get(this.paymentGateway.intents.size() - 1).id();
		assertThat(webhook(intent, 4000).statusCode()).isEqualTo(200);
		assertThat(status(sent2.get("reference").asString())).isEqualTo("CONFIRMED");
		assertThat(leadStatus(lead)).isEqualTo("CONVERTED");
		this.payments.expireOverdue();
		assertThat(leadStatus(lead)).isEqualTo("CONVERTED");
	}

	private String leadStatus(String token) {
		return this.jdbc.queryForObject("SELECT status FROM booking_leads WHERE token = ?", String.class, token);
	}

	private static void ok204(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
	}

	@Test
	void aLatePaymentWhoseSeatsWereTakenIsRefunded() throws Exception {
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/config/form-settings", settings(15).replace("\"onlineEnabled\":false", "\"onlineEnabled\":true")));
		Client alice = visitor("10.0.7.1");
		JsonNode held = created(alice.post("/api/public/holds?brand=" + BRAND, hold(4, null)));
		JsonNode sent = created(alice.post("/api/public/requests", request(4, held.get("token").asString())
			.replace("\"website\"", "\"payment\":\"full\",\"website\"")));
		String reference = sent.get("reference").asString();
		String intent = this.paymentGateway.intents.get(0).id();
		this.jdbc.update("UPDATE payment_checkouts SET expires_at = now() - interval '1 minute'");
		this.payments.expireOverdue();
		assertThat(status(reference)).isEqualTo("CANCELLED");
		// Bob takes the 4 seats meanwhile.
		Client bob = visitor("10.0.7.2");
		JsonNode bobHold = created(bob.post("/api/public/holds?brand=" + BRAND, hold(4, null)));
		created(bob.post("/api/public/requests", request(4, bobHold.get("token").asString())
			.replace("emma@example.com", "paul@example.com")));

		// Alice's payment arrives: no seats → full refund, the customer told, the staff told.
		assertThat(webhook(intent, 8000).statusCode()).isEqualTo(200);
		assertThat(status(reference)).isEqualTo("CANCELLED");
		assertThat(this.paymentGateway.refunds).containsExactly(intent);
		assertThat(this.mails.awaitTo("emma@example.com", 1).get(0).subject())
			.isEqualTo("We could not keep your booking " + reference);
		assertThat(this.mails.awaitTo("owner@example.com", 1).stream().map((m) -> m.subject()).toList())
			.contains("Late payment refunded: " + reference);
	}

	@Test
	void theCustomerCanLeaveANote() throws Exception {
		Client alice = visitor("10.0.8.1");
		HttpResponse<String> sent = alice.post("/api/public/requests", request(1, null)
			.replace("\"website\"", "\"note\":\"   We arrive with a baby stroller.  \",\"website\""));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String id = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				JSON.readTree(sent.body()).get("reference").asString());
		JsonNode booking = ok(loggedIn("owner@example.com").get("/api/bookings/" + id));
		assertThat(booking.get("formDetails").get("note").asString()).isEqualTo("We arrive with a baby stroller.");
		assertThat(booking.get("cardText").asString()).contains("Customer note: We arrive with a baby stroller.");
		// Blank = no note.
		HttpResponse<String> blank = visitor("10.0.8.2").post("/api/public/requests", request(1, null)
			.replace("emma@example.com", "paul@example.com").replace("\"website\"", "\"note\":\"   \",\"website\""));
		assertThat(blank.statusCode()).as(blank.body()).isEqualTo(201);
		assertThat(this.jdbc.queryForObject("SELECT form_details ->> 'note' FROM bookings WHERE reference = ?",
				String.class, JSON.readTree(blank.body()).get("reference").asString())).isNull();
		// Over 500 characters.
		HttpResponse<String> tooLong = visitor("10.0.8.3").post("/api/public/requests", request(1, null)
			.replace("\"website\"", "\"note\":\"" + "x".repeat(501) + "\",\"website\""));
		assertThat(tooLong.statusCode()).isEqualTo(400);
		assertThat(JSON.readTree(tooLong.body()).get("reasons").get("note").asString()).isEqualTo("too_long");
	}

	@Test
	void anyAccentColourSaves() throws Exception {
		// Owner, 2026-12-30: "let the user choose whatever color he wants" (no contrast rule).
		Client owner = loggedIn("owner@example.com");
		String base = settings(15);
		java.util.function.Function<String, String> with = (accent) -> base.substring(0, base.length() - 1)
				+ ",\"appearance\":{\"accent\":\"" + accent + "\"}}";
		for (String accent : new String[] { "#FE9125", "#ffffff", "#000000" }) {
			String saved = accent.toLowerCase(java.util.Locale.ROOT);
			assertThat(ok(owner.put("/api/config/form-settings", with.apply(accent))).get("appearance").get("accent")
				.asString()).as(accent).isEqualTo(saved);
			assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("accent").asString())
				.as(accent).isEqualTo(saved);
			assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
				.get("formSettings").get("appearance").get("accent").asString()).as(accent).isEqualTo(saved);
			// The transfer form gets it too (on: 200, off: 410 with the look).
			assertThat(JSON.readTree(client().get("/api/public/transfer/settings?brand=" + BRAND).body())
				.get("appearance").get("accent").asString()).as(accent).isEqualTo(saved);
		}
		// Not a colour: still refused, the accent kept.
		HttpResponse<String> orange = owner.put("/api/config/form-settings", with.apply("orange"));
		assertThat(orange.statusCode()).isEqualTo(400);
		assertThat(orange.body()).contains("appearance.accent: a colour like #008768");
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("accent").asString())
			.isEqualTo("#000000");
	}

	@Test
	void theGuideFlagOnTheReceiptIsASwitch() throws Exception {
		// Owner, 2026-12-31: guideFlagOnReceipt, top level; default true (also for stored settings without it).
		Client owner = loggedIn("owner@example.com");
		assertThat(ok(owner.get("/api/config/form-settings")).get("guideFlagOnReceipt").asBoolean()).isTrue();
		this.jdbc.update("UPDATE form_settings SET settings = settings - 'guideFlagOnReceipt' WHERE id = 1");
		assertThat(ok(owner.get("/api/config/form-settings")).get("guideFlagOnReceipt").asBoolean()).isTrue();
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId)).get("formSettings")
			.get("guideFlagOnReceipt").asBoolean()).isTrue();
		// Off: saved, logged like its neighbours, and the form gets it.
		String base = settings(15);
		JsonNode off = ok(owner.put("/api/config/form-settings",
				base.substring(0, base.length() - 1) + ",\"guideFlagOnReceipt\":false}"));
		assertThat(off.get("guideFlagOnReceipt").asBoolean()).isFalse();
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId)).get("formSettings")
			.get("guideFlagOnReceipt").asBoolean()).isFalse();
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'FORM_SETTINGS_CHANGED'
				  AND new_value ->> 'guideFlagOnReceipt' = 'false'""", Integer.class)).isEqualTo(1);
		// An old hub tab leaves it out: kept; the look saved alone keeps it too.
		assertThat(ok(owner.put("/api/config/form-settings", base)).get("guideFlagOnReceipt").asBoolean()).isFalse();
		assertThat(ok(owner.put("/api/config/form-settings", "{\"appearance\":{\"accentText\":\"dark\"}}"))
			.get("guideFlagOnReceipt").asBoolean()).isFalse();
		// Not a boolean: refused.
		HttpResponse<String> bad = owner.put("/api/config/form-settings",
				base.substring(0, base.length() - 1) + ",\"guideFlagOnReceipt\":\"yes\"}");
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("guideFlagOnReceipt: true or false");
		assertThat(ok(owner.put("/api/config/form-settings",
				base.substring(0, base.length() - 1) + ",\"guideFlagOnReceipt\":true}")).get("guideFlagOnReceipt")
			.asBoolean()).isTrue();
	}

	@Test
	void theTextOnTheAccentIsTheOwnersChoice() throws Exception {
		// Owner, 2026-12-30: appearance.accentText white (default, today) or dark; no automatic rule.
		Client owner = loggedIn("owner@example.com");
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("accentText").asString())
			.isEqualTo("white");
		// An old saved row without it: white.
		this.jdbc.update("UPDATE form_settings SET settings = settings #- '{appearance,accentText}' WHERE id = 1");
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("accentText").asString())
			.isEqualTo("white");
		// Any other value: 400 with a reason, nothing saved.
		for (String bad : new String[] { "\"black\"", "\"#1d1d1f\"", "null", "1" }) {
			HttpResponse<String> refused = owner.put("/api/config/form-settings",
					"{\"appearance\":{\"accentText\":" + bad + "}}");
			assertThat(refused.statusCode()).as(bad).isEqualTo(400);
			assertThat(refused.body()).as(bad).contains("appearance.accentText: white or dark");
		}
		// Dark: saved alone, nothing else changes.
		JsonNode before = ok(owner.get("/api/config/form-settings"));
		JsonNode dark = ok(owner.put("/api/config/form-settings", "{\"appearance\":{\"accentText\":\"dark\"}}"));
		assertThat(dark.get("appearance").get("accentText").asString()).isEqualTo("dark");
		JsonNode after = ok(owner.get("/api/config/form-settings"));
		assertThat(((tools.jackson.databind.node.ObjectNode) after.get("appearance").deepCopy()).put("accentText", "white"))
			.isEqualTo(before.get("appearance"));
		// Everywhere the look goes: the booking form, the transfer form, the workspace.
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("formSettings").get("appearance").get("accentText").asString()).isEqualTo("dark");
		assertThat(JSON.readTree(client().get("/api/public/transfer/settings?brand=" + BRAND).body())
			.get("appearance").get("accentText").asString()).isEqualTo("dark");
		assertThat(ok(client().get("/api/public/workspace")).get("formAppearance").get("accentText").asString())
			.isEqualTo("dark");
		// The form-off answers (410) too.
		ok(owner.patch("/api/config/booking-forms/booking/active", "{\"active\":false}"));
		HttpResponse<String> off = client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId);
		assertThat(off.statusCode()).isEqualTo(410);
		assertThat(JSON.readTree(off.body()).get("appearance").get("accentText").asString()).isEqualTo("dark");
		String transfer = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
		try {
			this.jdbc.update("UPDATE transfer_settings SET settings = jsonb_set(settings, '{general,active}', 'false') "
					+ "WHERE id = 1");
			matchTransferSwitch();
			HttpResponse<String> transferOff = client().get("/api/public/transfer/settings?brand=" + BRAND);
			assertThat(transferOff.statusCode()).isEqualTo(410);
			assertThat(JSON.readTree(transferOff.body()).get("appearance").get("accentText").asString())
				.isEqualTo("dark");
		}
		finally {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", transfer);
			matchTransferSwitch();
		}
		// A full save without it keeps it; white goes back.
		ok(owner.put("/api/config/form-settings", settings(15)));
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("accentText").asString())
			.isEqualTo("dark");
		assertThat(ok(owner.put("/api/config/form-settings", "{\"appearance\":{\"accentText\":\"white\"}}"))
			.get("appearance").get("accentText").asString()).isEqualTo("white");
	}

	@Test
	void theFormsLookIsASetting() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Defaults: what the forms use today.
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").toString())
			.isEqualTo("{\"accent\":\"#008768\",\"size\":90,\"font\":\"jakarta\",\"header\":\"logo_name\",\"corners\":\"" + CORNERS + "\",\"background\":null,\"carPanel\":null,\"accentText\":\"white\"}");
		String base = settings(15);
		java.util.function.Function<String, String> with = (look) -> base.substring(0, base.length() - 1)
				+ ",\"appearance\":" + look + "}";
		HttpResponse<String> bad = owner.put("/api/config/form-settings",
				with.apply("{\"accent\":\"#00a37b\",\"size\":92,\"font\":\"comic-sans\"}"));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).doesNotContain("appearance.accent").contains("appearance.size: 50 to 150, in steps of 5",
				"appearance.font: one of jakarta, inter, dm-sans, manrope, poppins, outfit, figtree, montserrat, "
						+ "work-sans, source-sans-3, lexend, nunito, quicksand, rubik, lora, playfair");
		assertThat(owner.put("/api/config/form-settings", with.apply("{\"accent\":\"teal\"}")).body())
			.contains("appearance.accent: a colour like #008768");
		// Today's teal saves.
		assertThat(ok(owner.put("/api/config/form-settings", with.apply("{\"accent\":\"#008768\"}"))).get("appearance")
			.get("accent").asString()).isEqualTo("#008768");
		// A good look: saved, and both forms get it.
		JsonNode saved = ok(owner.put("/api/config/form-settings",
				with.apply("{\"accent\":\"#1D4ED8\",\"size\":110,\"font\":\"inter\"}")));
		// Owner, 2026-12-26: the new fonts are accepted.
		for (String font : new String[] { "figtree", "source-sans-3", "playfair" }) {
			assertThat(owner.put("/api/config/form-settings", with.apply("{\"font\":\"" + font + "\"}")).statusCode())
				.as(font).isEqualTo(200);
		}
		ok(owner.put("/api/config/form-settings", with.apply("{\"accent\":\"#1D4ED8\",\"size\":110,\"font\":\"inter\"}")));
		assertThat(saved.get("appearance").toString())
			.isEqualTo("{\"accent\":\"#1d4ed8\",\"size\":110,\"font\":\"inter\",\"header\":\"logo_name\",\"corners\":\"" + CORNERS + "\",\"background\":null,\"carPanel\":null,\"accentText\":\"white\"}");
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId)).get("formSettings")
			.get("appearance").get("accent").asString()).isEqualTo("#1d4ed8");
		// Size: 50 to 150 in steps of 5; the transfer form reads the same settings.
		for (int size : new int[] { 45, 155, 92 }) {
			assertThat(owner.put("/api/config/form-settings", with.apply("{\"size\":" + size + "}")).body())
				.contains("appearance.size: 50 to 150, in steps of 5");
		}
		for (int size : new int[] { 50, 150, 95 }) {
			assertThat(ok(owner.put("/api/config/form-settings", with.apply("{\"size\":" + size + "}")))
				.get("appearance").get("size").asInt()).isEqualTo(size);
			assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
				.get("formSettings").get("appearance").get("size").asInt()).isEqualTo(size);
		}
		// Header: logo_name (default) or logo_only, on the public form too.
		assertThat(owner.put("/api/config/form-settings", with.apply("{\"header\":\"banner\"}")).body())
			.contains("appearance.header: logo_name or logo_only");
		assertThat(ok(owner.put("/api/config/form-settings", with.apply("{\"header\":\"logo_only\"}")))
			.get("appearance").get("header").asString()).isEqualTo("logo_only");
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("formSettings").get("appearance").get("header").asString()).isEqualTo("logo_only");
		// Corners and background: a fixed list each, on the public form too.
		assertThat(owner.put("/api/config/form-settings", with.apply("{\"corners\":\"pill\",\"background\":\"black\"}"))
			.body()).contains("appearance.corners: sharp, soft or round", "appearance.background: white, warm or grey");
		JsonNode look = ok(owner.put("/api/config/form-settings", with.apply("{\"corners\":\"round\",\"background\":\"warm\"}")))
			.get("appearance");
		assertThat(look.get("corners").asString() + look.get("background").asString()).isEqualTo("roundwarm");
		JsonNode publicLook = ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("formSettings").get("appearance");
		assertThat(publicLook.get("corners").asString() + publicLook.get("background").asString()).isEqualTo("roundwarm");
		// A size change keeps it; {"background": null} goes back to each form's own look.
		assertThat(ok(owner.put("/api/config/form-settings", with.apply("{\"size\":95}"))).get("appearance")
			.get("background").asString()).isEqualTo("warm");
		JsonNode reset = ok(owner.put("/api/config/form-settings", with.apply("{\"corners\":\"" + CORNERS
				+ "\",\"background\":null,\"carPanel\":null}"))).get("appearance");
		assertThat(reset.get("background").isNull()).isTrue();
		// Left out on a save (or one field of it): kept.
		ok(owner.put("/api/config/form-settings", base));
		ok(owner.put("/api/config/form-settings", with.apply("{\"size\":100}")));
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").toString())
			.isEqualTo("{\"accent\":\"#1d4ed8\",\"size\":100,\"font\":\"inter\",\"header\":\"logo_only\",\"corners\":\"" + CORNERS + "\",\"background\":null,\"carPanel\":null,\"accentText\":\"white\"}");

		// The car panel colour (owner, 2026-12-30, car-panel-colour/contract.md): null = the accent; any #rrggbb, no
		// contrast rule; saved alone from the Vehicle classes page, nothing else changes.
		JsonNode before = ok(owner.get("/api/config/form-settings"));
		assertThat(owner.put("/api/config/form-settings", "{\"appearance\":{\"carPanel\":\"grey\"}}").body())
			.contains("appearance.carPanel: a colour like #008768");
		JsonNode light = ok(owner.put("/api/config/form-settings", "{\"appearance\":{\"carPanel\":\"#F4F1EA\"}}"));
		assertThat(light.get("appearance").get("carPanel").asString()).isEqualTo("#f4f1ea");
		JsonNode after = ok(owner.get("/api/config/form-settings"));
		for (String section : new String[] { "dates", "tickets", "contact", "help", "payment" }) {
			assertThat(after.get(section)).as(section).isEqualTo(before.get(section));
		}
		assertThat(((tools.jackson.databind.node.ObjectNode) after.get("appearance").deepCopy()).put("carPanel", (String) null))
			.isEqualTo(before.get("appearance"));
		// Everywhere the look goes: the public form and the workspace's formAppearance.
		assertThat(ok(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId))
			.get("formSettings").get("appearance").get("carPanel").asString()).isEqualTo("#f4f1ea");
		assertThat(ok(client().get("/api/public/workspace")).get("formAppearance").get("carPanel").asString())
			.isEqualTo("#f4f1ea");
		// A full save without it keeps it; null goes back to the accent.
		ok(owner.put("/api/config/form-settings", with.apply("{\"size\":105}")));
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("carPanel").asString())
			.isEqualTo("#f4f1ea");
		ok(owner.put("/api/config/form-settings", base));
		assertThat(ok(owner.get("/api/config/form-settings")).get("appearance").get("carPanel").asString())
			.isEqualTo("#f4f1ea");
		assertThat(ok(owner.put("/api/config/form-settings", "{\"appearance\":{\"carPanel\":null}}"))
			.get("appearance").get("carPanel").isNull()).isTrue();
	}

	// ---------------------------------------------------------------- helpers

	@Autowired
	private ma.atlaswings.backoffice.payment.OnlinePaymentService payments;

	private String status(String reference) {
		return this.jdbc.queryForObject("SELECT status FROM bookings WHERE reference = ?", String.class, reference);
	}

	private HttpResponse<String> webhook(String intent, long cents) throws Exception {
		String payload = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\",\"type\":\"payment_intent.succeeded\","
				+ "\"data\":{\"object\":{\"id\":\"" + intent + "\",\"object\":\"payment_intent\",\"status\":\"succeeded\","
				+ "\"amount_received\":" + cents + "}}}";
		long t = Instant.now().getEpochSecond();
		javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
		mac.init(new javax.crypto.spec.SecretKeySpec(ma.atlaswings.backoffice.FakePaymentGateway.WEBHOOK_SECRET
			.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
		String signature = java.util.HexFormat.of()
			.formatHex(mac.doFinal((t + "." + payload).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		return client().header("Stripe-Signature", "t=" + t + ",v1=" + signature)
			.post("/api/public/payments/stripe/webhook", payload);
	}

	/** A visitor: their own IP (X-Forwarded-For), so holds are counted per visitor. */
	private Client visitor(String ip) {
		return client().header("X-Forwarded-For", ip);
	}

	private String hold(int travelers, String replace) {
		return """
				{"productId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":%d}%s}"""
			.formatted(this.productId, this.optionId, this.day, travelers,
					(replace != null) ? ",\"replaceToken\":\"" + replace + "\"" : "");
	}

	private String request(int travelers, String holdToken) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, travelers,
					(holdToken != null) ? "\"holdToken\":\"" + holdToken + "\"," : "", Instant.now().minusSeconds(60));
	}

	/** The day's seats left for the option, as this visitor sees it. */
	private int seatsLeft(Client visitor, String holdToken) throws Exception {
		JsonNode availability = ok(visitor.get("/api/public/availability?brand=" + BRAND + "&product=" + this.productId
				+ "&month=" + java.time.YearMonth.from(this.day) + ((holdToken != null) ? "&holdToken=" + holdToken : "")));
		for (JsonNode d : availability.get("days")) {
			if (d.get("date").asString().equals(this.day.toString())) {
				JsonNode option = d.get("options").get(this.optionId);
				return (option != null && option.has("seatsLeft")) ? option.get("seatsLeft").asInt() : 0;
			}
		}
		throw new AssertionError("no day");
	}

	private static String settings(int holdMinutes) {
		return """
				{"version":3,"dates":{"minNoticeHours":24,"maxMonthsAhead":6,"firstSlot":"08:00","lastSlot":"20:00",
				 "slotStepMinutes":15},"tickets":{"maxPerBooking":15,"infantsCountTowardMax":true},
				 "contact":{"languages":["en","fr"],"allowPasteConfirmEmail":true},"help":{"whatsappNumber":null},
				 "payment":{"onlineEnabled":false,"defaultRule":{"depositType":"percent","depositValue":30,
				   "allowFullPayment":true},"timeToPayMinutes":30,"holdMinutes":%d}}"""
			.formatted(holdMinutes).replace("\n", "");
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
