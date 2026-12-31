package ma.atlaswings.backoffice.transfer;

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

/** The transfer form's hold and in-page payment (design/transfer-hold-pay/contract.md). */
class TransferHoldPayIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testhold1";

	private static final String AIRPORT = "5d000000-0000-4000-8000-0000000000a1";

	@Autowired
	private TransferPublicController form;

	@Autowired
	private TransferRouter router;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingEmails emails;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingService bookingService;

	@Autowired
	private ma.atlaswings.backoffice.FakeRouteClient roads;

	private String sedan;

	private String original;

	private String formSettings;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		this.original = this.jdbc.queryForObject("SELECT settings::text FROM transfer_settings WHERE id = 1",
				String.class);
		matchTransferSwitch();
		this.formSettings = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1",
				String.class);
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Hold Transfers', 'https://hold.test', true, now(), now())""", UUID.randomUUID(), BRAND);
		this.sedan = UUID.randomUUID().toString();
		this.jdbc.update("""
				INSERT INTO vehicle_classes (id, name, display_order, active, capacity, max_bags, created_at, updated_at)
				VALUES (?::uuid, 'Test H sedan', 50, true, 3, 3, now(), now())""", this.sedan);
		user("owner@example.com", Role.OWNER);
		settings(5);
		// Online payment on, 50 % deposit by default.
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings || '{"version": 3}', '{payment}', '{"onlineEnabled": true,
				  "defaultRule": {"depositType": "percent", "depositValue": 50, "allowFullPayment": true},
				  "timeToPayMinutes": 30, "holdMinutes": 15}') WHERE id = 1""");
		// The transfer form's own switch and rule (owner, 2026-12-31): on, 50 %. A settings save that leaves them out
		// keeps them.
		this.jdbc.update("""
				UPDATE transfer_settings SET settings = jsonb_set(settings, '{rules}', settings -> 'rules' || '{"onlineEnabled": true,
				  "payment": {"depositType": "percent", "depositValue": 50, "allowFullPayment": true}}') WHERE id = 1""");
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM transfer_holds");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM promo_codes");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test H %'");
		if (this.original != null) {
			this.jdbc.update("UPDATE transfer_settings SET settings = ?::jsonb WHERE id = 1", this.original);
			matchTransferSwitch();
		}
		if (this.formSettings != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.formSettings);
		}
	}

	/** Transfer settings on, the sedan priced (baseFare 5 + 1/km, minimum 25 + extra). */
	private void settings(int baseFare) throws Exception {
		JsonNode saved = JSON.readTree(loggedIn("owner@example.com").put("/api/config/transfer-settings", """
				{"version":1,
				 "general":{"active":true,"offMessage":"Paused","types":{"airport":true,"cityToCity":true,"inCity":true,
				   "golf":true},"roundTrip":true,"roundTripDiscountPercent":0,"roundingStep":1},
				 "window":{"minNoticeHours":6,"maxMonthsAhead":12,"serviceHours":{"from":"00:00","to":"23:59"}},
				 "places":{"airports":[{"id":"%s","code":"TST","name":"Test airport","lat":31.6,"lng":-8.0,"fee":0}],
				   "golfCourses":[],"serviceArea":[{"name":"Marrakech","lat":31.65,"lng":-8.0,"radiusKm":40}],"inCityMaxKm":10},
				 "prices":[{"vehicleClassId":"%s","baseFare":%d,"perKm":1,"minimumFare":%d,"active":true}],
				 "night":{"enabled":false,"from":"22:00","to":"06:00","type":"percent","value":20},
				 "extras":[],
				 "rules":{"flightRequiredForAirportPickup":true,"freeCancellationHours":24},
				 "texts":{"trustLine":"","intro":"","infoBox":"","thankYou":"Thanks","termsLegalPageId":null}}"""
			.formatted(AIRPORT, this.sedan, baseFare, 20 + baseFare)).body());
		assertThat(saved.get("general").get("active").asBoolean()).as(saved.toString()).isTrue();
	}

	private String trip(String tripType, int adults, String more) {
		return """
				{"type":"airport","tripType":"%s","from":{"kind":"airport","airportId":"%s"},
				 "to":{"kind":"address","label":"Riad Yasmine, Medina","lat":31.7,"lng":-8.0},
				 "pickup":{"date":"%s","time":"10:00"},%s"adults":%d,"children":0,"vehicleClassId":"%s"%s}"""
			.formatted(tripType, AIRPORT, this.day,
					"roundTrip".equals(tripType) ? "\"return\":{\"date\":\"" + this.day + "\",\"time\":\"18:00\"}," : "",
					adults, this.sedan, more);
	}

	private String request(String trip, String more) {
		// Owner, 2026-12-31: an airport pickup always needs its flight number (the hold ignores it).
		if (!more.contains("\"flight\"")) {
			more = "\"flight\":\"AT 800\"," + more;
		}
		return trip.substring(0, trip.lastIndexOf('}')) + """
				,%s"fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}""".formatted(more, Instant.now().minusSeconds(60));
	}

	private static String holds() {
		return "/api/public/transfer/holds?brand=" + BRAND;
	}

	private static String requests() {
		return "/api/public/transfer/requests?brand=" + BRAND;
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	@Test
	void aPaidRoundTripSendsOneEmailWithBothLegsAndTheWholeTrip() throws Exception {
		// Owner, 2026-12-30: ONE client email with both legs, the money of the whole trip (the promo once).
		this.jdbc.update("""
				INSERT INTO promo_codes (id, code, type, value, applies_to, transfers, active, created_at, updated_at)
				VALUES (gen_random_uuid(), 'TRIP10', 'percent', 10, 'none', true, true, now(), now())""");
		Client visitor = client().header("X-Forwarded-For", "10.0.8.1");
		String trip = trip("roundTrip", 2, "");
		JsonNode hold = created(visitor.post(holds(), trip));
		JsonNode sent = created(visitor.post(requests(), request(trip, "\"holdToken\":\"" + hold.get("token").asString()
				+ "\",\"payment\":\"deposit\",\"promoCode\":\"TRIP10\",\"flight\":\"at 805\",\"returnFlight\":\"zz 9\",")));
		java.math.BigDecimal deposit = sent.get("payment").get("amount").decimalValue();
		String outbound = sent.get("reference").asString();
		String back = sent.get("returnReference").asString();
		java.math.BigDecimal total = this.jdbc.queryForObject("SELECT sum(total) FROM bookings", java.math.BigDecimal.class);
		assertThat(webhook(this.paymentGateway.intents.get(0).id(), deposit.movePointRight(2).longValueExact())
			.statusCode()).isEqualTo(200);
		assertThat(this.emails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		var toClient = this.mails.to("emma@example.com");
		assertThat(toClient).hasSize(1);
		String text = toClient.get(0).text();
		String html = toClient.get(0).html();
		assertThat(text).contains("Your booking is confirmed", "Flight: AT 805", "Return\n", "Return flight: ZZ 9",
				"Reference " + back, outbound, "Confirmed", "Outbound · ", "Return · ");
		assertThat(html).contains("Return flight: ZZ 9", "Reference " + back);
		// The whole trip once: the total, what was paid now, the rest; the promo is ONE line.
		assertThat(text).contains("Total: " + money(total), money(deposit), money(total.subtract(deposit)));
		assertThat(text.split("TRIP10", -1).length - 1).isEqualTo(1);
		// The staff email shows the return too.
		assertThat(this.mails.to("owner@example.com").get(0).text()).contains("Return flight: ZZ 9", back);

		// A leg still waiting: never "confirmed" for it, nor in the heading.
		String outId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, outbound);
		this.jdbc.update("UPDATE bookings SET status = 'NEW' WHERE reference = ?", back);
		String waiting = ma.atlaswings.backoffice.booking.ReceiptEmail.text(this.emails
			.receipt(this.bookingService.forEmail(UUID.fromString(outId)), false));
		assertThat(waiting).startsWith("Your booking\n").contains("Waiting for confirmation");
		// The state icons: a clock while it waits, ✓ confirmed, ✕ cancelled.
		String waitingHtml = ma.atlaswings.backoffice.booking.ReceiptEmail.html(this.emails
			.receipt(this.bookingService.forEmail(UUID.fromString(outId)), false));
		assertThat(waitingHtml).contains("&#9719;</span>&nbsp;&nbsp;Waiting for confirmation",
				"&#10003;</span>&nbsp;&nbsp;Confirmed");
		// A cancelled leg: shown as cancelled, its money out of the total and of what is left.
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE reference = ?", back);
		java.math.BigDecimal outTotal = this.jdbc.queryForObject("SELECT total FROM bookings WHERE reference = ?",
				java.math.BigDecimal.class, outbound);
		String cancelled = ma.atlaswings.backoffice.booking.ReceiptEmail.text(this.emails
			.receipt(this.bookingService.forEmail(UUID.fromString(outId)), false));
		assertThat(cancelled).contains("Cancelled", "Total: " + money(outTotal)).doesNotContain("Return · ");
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.html(this.emails
			.receipt(this.bookingService.forEmail(UUID.fromString(outId)), false)))
			.contains("&#10005;</span>&nbsp;&nbsp;Cancelled").doesNotContain("&#10003;</span>&nbsp;&nbsp;Cancelled");
		// Total = paid + left: only the legs still on.
		java.math.BigDecimal outPaid = this.jdbc.queryForObject("SELECT amount_paid FROM bookings WHERE reference = ?",
				java.math.BigDecimal.class, outbound);
		assertThat(cancelled).contains("Paid online: " + money(outPaid),
				"(to your driver or guide): " + money(outTotal.subtract(outPaid)));
		// The same email from the return leg: the outbound first.
		String backId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, back);
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.text(this.emails
			.receipt(this.bookingService.forEmail(UUID.fromString(backId)), false))).contains("Reference " + back);
		// A one-way trip: no return block.
		JsonNode one = created(client().header("X-Forwarded-For", "10.0.8.2").post(requests(),
				request(trip("oneWay", 2, ""), "").replace("emma@example.com", "paul@example.com")));
		String oneId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class,
				one.get("reference").asString());
		assertThat(ma.atlaswings.backoffice.booking.ReceiptEmail.text(this.emails
			.receipt(this.bookingService.forEmail(UUID.fromString(oneId)), false))).doesNotContain("Return", "Outbound");
	}

	/** €90 / €90.50, as the emails write it. */
	private static String money(java.math.BigDecimal value) {
		java.math.BigDecimal v = value.setScale(2, java.math.RoundingMode.HALF_UP);
		return "€" + ((v.stripTrailingZeros().scale() <= 0) ? v.setScale(0).toPlainString() : v.toPlainString());
	}

	@Test
	void theRequestKeepsTheHoldsDistanceWhenTheRouteChanges() throws Exception {
		// Owner, 2026-12-30: Google first, OpenStreetMap as the fallback. The route source can change between the
		// hold and the request (Google back after a pause, a cache ending): the hold's km, minutes and price stay.
		this.router.forget();
		this.roads.reset();
		try {
			String trip = trip("oneWay", 2, "");
			Client visitor = client().header("X-Forwarded-For", "10.0.7.9");
			JsonNode quote = ok(visitor.post("/api/public/transfer/quote?brand=" + BRAND, trip));
			JsonNode seen = quote.get("route").get("outbound");
			assertThat(seen.get("source").asString()).isEqualTo("osrm");
			JsonNode held = created(visitor.post(holds(), trip));
			java.math.BigDecimal price = held.get("price").get("total").decimalValue();
			// The road is now longer (another source): a new quote costs more.
			this.router.forget();
			this.roads.factor = 2.0;
			JsonNode later = ok(visitor.post("/api/public/transfer/quote?brand=" + BRAND, trip));
			assertThat(later.get("route").get("outbound").get("km").asDouble()).isGreaterThan(seen.get("km").asDouble());
			assertThat(later.get("vehicles").get(0).get("price").get("total").decimalValue()).isGreaterThan(price);
			// The request with the hold: the held price, and the km and minutes the client saw.
			JsonNode sent = created(visitor.post(requests(), request(trip,
					"\"holdToken\":\"" + held.get("token").asString() + "\",\"payment\":\"full\",")));
			assertThat(total(sent)).isEqualByComparingTo(price);
			java.util.Map<String, Object> stored = this.jdbc.queryForMap("""
					SELECT (transfer ->> 'km')::numeric AS km, (transfer ->> 'minutes')::int AS minutes,
					       transfer ->> 'routeSource' AS source
					  FROM bookings WHERE reference = ?""", sent.get("reference").asString());
			assertThat(((java.math.BigDecimal) stored.get("km")).doubleValue()).isEqualTo(seen.get("km").asDouble());
			assertThat(stored.get("minutes")).isEqualTo(seen.get("minutes").asInt());
			assertThat(stored.get("source")).isEqualTo("osrm");
		}
		finally {
			this.roads.reset();
			this.router.forget();
		}
	}

	@Test
	void aPromoCodeIsCheckedAtTheRequestNotHeldWithTheTrip() throws Exception {
		this.jdbc.update("""
				INSERT INTO promo_codes (id, code, type, value, applies_to, transfers, active, created_at, updated_at)
				VALUES (gen_random_uuid(), 'AIRPORT10', 'percent', 10, 'none', true, true, now(), now()),
				       (gen_random_uuid(), 'OTHER5', 'fixed', 5, 'none', true, true, now(), now()),
				       (gen_random_uuid(), 'TOURS10', 'percent', 10, 'all', false, true, now(), now())""");
		String trip = trip("oneWay", 2, "");
		// 1) Held without a code, a valid code at the request: created with the discount on the held price.
		Client one = client().header("X-Forwarded-For", "10.0.7.1");
		JsonNode held = created(one.post(holds(), trip));
		java.math.BigDecimal price = held.get("price").get("total").decimalValue();
		JsonNode sent = created(one.post(requests(), request(trip,
				"\"holdToken\":\"" + held.get("token").asString() + "\",\"promoCode\":\"airport10\",\"payment\":\"full\",")));
		assertThat(total(sent)).isEqualByComparingTo(price.multiply(new java.math.BigDecimal("0.9")));
		// 2) Held with a code, the request without it, or with another: created, priced by the request's code.
		Client two = client().header("X-Forwarded-For", "10.0.7.2");
		String withCode = trip.substring(0, trip.lastIndexOf('}')) + ",\"promoCode\":\"AIRPORT10\"}";
		String t2 = created(two.post(holds(), withCode)).get("token").asString();
		assertThat(total(created(two.post(requests(), request(trip,
				"\"holdToken\":\"" + t2 + "\",\"payment\":\"full\","))))).isEqualByComparingTo(price);
		String t3 = created(two.post(holds(), withCode)).get("token").asString();
		assertThat(total(created(two.post(requests(), request(trip,
				"\"holdToken\":\"" + t3 + "\",\"promoCode\":\"OTHER5\",\"payment\":\"full\","))))).isEqualByComparingTo(
						price.subtract(java.math.BigDecimal.valueOf(5)));
		// 3) An invalid code at the request: 409 promo_invalid, and the hold is not used up.
		Client three = client().header("X-Forwarded-For", "10.0.7.3");
		String t4 = created(three.post(holds(), trip)).get("token").asString();
		HttpResponse<String> bad = three.post(requests(), request(trip,
				"\"holdToken\":\"" + t4 + "\",\"promoCode\":\"TOURS10\",\"payment\":\"full\","));
		assertThat(bad.statusCode()).as(bad.body()).isEqualTo(409);
		assertThat(bad.body()).contains("promo_invalid");
		assertThat(JSON.readTree(three.get("/api/public/transfer/holds/" + t4).body()).get("status").asString())
			.isEqualTo("ACTIVE");
		// 4) The form turned off, an active hold and a code applied: created.
		String t5 = created(three.post(holds(), trip)).get("token").asString();
		this.jdbc.update("UPDATE booking_forms SET active = false WHERE key = 'transfer'");
		assertThat(total(created(three.post(requests(), request(trip,
				"\"holdToken\":\"" + t5 + "\",\"promoCode\":\"AIRPORT10\",\"payment\":\"full\",")))))
			.isEqualByComparingTo(price.multiply(new java.math.BigDecimal("0.9")));
		this.jdbc.update("UPDATE booking_forms SET active = true WHERE key = 'transfer'");
		// 5) A changed trip or car: still hold_mismatch.
		HttpResponse<String> changed = three.post(requests(), request(trip("oneWay", 3, ""),
				"\"holdToken\":\"" + t4 + "\",\"payment\":\"full\","));
		assertThat(changed.statusCode()).isEqualTo(409);
		assertThat(changed.body()).contains("hold_mismatch");
		// A hold stored before this change (its key still has promoCode) matches a request without the code.
		this.jdbc.update("""
				UPDATE transfer_holds SET trip_key = trip_key || '{"promoCode": "AIRPORT10"}'::jsonb WHERE token = ?""", t4);
		created(three.post(requests(), request(trip, "\"holdToken\":\"" + t4 + "\",\"payment\":\"full\",")));
	}

	private java.math.BigDecimal total(JsonNode created) {
		return this.jdbc.queryForObject("SELECT total FROM bookings WHERE reference = ?", java.math.BigDecimal.class,
				created.get("reference").asString());
	}

	@Test
	void theTransferFormHasOneSwitchAndAStartedHoldFinishes() throws Exception {
		Client owner = loggedIn("owner@example.com");
		Client visitor = client();
		String trip = trip("oneWay", 2, "");
		String token = created(visitor.post(holds(), trip)).get("token").asString();
		// Off from the Forms table (design/form-off): the Transfer tab shows the same value.
		JsonNode table = JSON.readTree(owner.patch("/api/config/booking-forms/transfer/active", "{\"active\":false}")
			.body());
		assertThat(table.get("active").asBoolean()).isFalse();
		assertThat(JSON.readTree(owner.get("/api/config/transfer-settings").body()).get("general").get("active")
			.asBoolean()).isFalse();
		// Every new-request call: 410 transfer_form_off (the live form's code) with what the off page needs.
		Client other = client().header("X-Forwarded-For", "10.0.8.2");
		for (HttpResponse<String> refused : java.util.List.of(
				other.get("/api/public/transfer/settings?brand=" + BRAND),
				other.post("/api/public/transfer/quote?brand=" + BRAND, trip),
				other.post(holds(), trip),
				other.get("/api/public/transfer/products/any-product"),
				other.post("/api/public/transfer/products/any-product/zone", "{\"lat\":31.7,\"lng\":-8.0}"),
				other.post("/api/public/promo/check?brand=" + BRAND, "{\"code\":\"NOPE\",\"kind\":\"transfer\",\"total\":30}"),
				other.post(requests(), request(trip, "")))) {
			assertThat(refused.statusCode()).as(refused.body()).isEqualTo(410);
			assertThat(refused.body()).contains("\"error\":\"transfer_form_off\"", "\"offMessage\"",
					"\"appearance\"", "\"languages\"", "\"helpWhatsapp\"").doesNotContain("\"vehicles\"");
		}
		assertThat(other.get("/api/public/transfer/settings?brand=" + BRAND).body()).contains("\"brand\"",
				"\"logoUrl\"");
		// The stored copy saying "on" does not matter: the table wins.
		this.jdbc.update("UPDATE transfer_settings SET settings = jsonb_set(settings, '{general,active}', 'true') WHERE id = 1");
		assertThat(other.post("/api/public/transfer/quote?brand=" + BRAND, trip).statusCode()).isEqualTo(410);
		// The hold made before still finishes, with its payment.
		JsonNode sent = created(visitor.post(requests(), request(trip,
				"\"holdToken\":\"" + token + "\",\"payment\":\"full\",")));
		assertThat(sent.get("payment").get("clientSecret").asString()).isNotBlank();
		// On from the Transfer tab: the table follows, and the form is back at once.
		settings(5);
		assertThat(this.jdbc.queryForObject("SELECT active FROM booking_forms WHERE key = 'transfer'", Boolean.class))
			.isTrue();
		assertThat(other.post("/api/public/transfer/quote?brand=" + BRAND, trip).statusCode()).isEqualTo(200);
		// Off and on from the table: on passes the tab's checks (here it can), off is never blocked.
		owner.patch("/api/config/booking-forms/transfer/active", "{\"active\":false}");
		assertThat(JSON.readTree(owner.patch("/api/config/booking-forms/transfer/active", "{\"active\":true}").body())
			.get("active").asBoolean()).isTrue();
		assertThat(other.get("/api/public/transfer/settings?brand=" + BRAND).statusCode()).isEqualTo(200);
	}

	@Test
	void aHoldKeepsThePriceAndTheFormPaysOnItsOwnPage() throws Exception {
		Client visitor = client();
		// The settings give the in-page payment's key and the hold time.
		JsonNode pay = JSON.readTree(visitor.get("/api/public/transfer/settings?brand=" + BRAND).body()).get("payment");
		assertThat(pay.get("available").asBoolean()).isTrue();
		assertThat(pay.get("publishableKey").asString()).isNotBlank();
		assertThat(pay.get("holdMinutes").asInt()).isEqualTo(15);

		// Hold a round trip.
		String trip = trip("roundTrip", 2, "");
		JsonNode hold = created(visitor.post(holds(), trip));
		String token = hold.get("token").asString();
		assertThat(hold.get("holdMinutes").asInt()).isEqualTo(15);
		java.math.BigDecimal held = hold.get("price").get("total").decimalValue();
		assertThat(held.signum()).isPositive();
		assertThat(JSON.readTree(visitor.get("/api/public/transfer/holds/" + token).body()).get("status").asString())
			.isEqualTo("ACTIVE");
		// Day-trip seats never see it.
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM booking_holds", Integer.class)).isZero();

		// The price goes up meanwhile: the held price is used.
		settings(50);
		java.math.BigDecimal now = JSON.readTree(visitor.post("/api/public/transfer/quote?brand=" + BRAND, trip).body())
			.get("vehicles").get(0).get("price").get("total").decimalValue();
		assertThat(now).isGreaterThan(held);

		// Changed choices or an old hold: the booking form's codes.
		HttpResponse<String> mismatch = visitor.post(requests(), request(trip("roundTrip", 3, ""),
				"\"holdToken\":\"" + token + "\","));
		assertThat(mismatch.statusCode()).isEqualTo(409);
		assertThat(mismatch.body()).contains("hold_mismatch");
		assertThat(visitor.post(requests(), request(trip, "\"holdToken\":\"nope\",")).body()).contains("hold_expired");

		// The request with the hold and a payment: ONE PaymentIntent for both legs, no Checkout.
		JsonNode sent = created(visitor.post(requests(), request(trip,
				"\"holdToken\":\"" + token + "\",\"payment\":\"full\",")));
		JsonNode payment = sent.get("payment");
		assertThat(payment.has("checkoutUrl")).isFalse();
		assertThat(payment.get("clientSecret").asString()).isNotBlank();
		assertThat(payment.get("amount").decimalValue()).isEqualByComparingTo(held);
		assertThat(this.paymentGateway.intents).hasSize(1);
		assertThat(this.paymentGateway.created).isEmpty();
		assertThat(this.jdbc.queryForObject("SELECT sum(total) FROM bookings", java.math.BigDecimal.class))
			.isEqualByComparingTo(held);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE status = 'AWAITING_PAYMENT'",
				Integer.class)).isEqualTo(2);
		assertThat(JSON.readTree(visitor.get("/api/public/transfer/holds/" + token).body()).get("status").asString())
			.isEqualTo("CONVERTED");

		// Stripe says paid: both legs confirmed.
		String intent = this.paymentGateway.intents.get(0).id();
		assertThat(webhook(intent, held.movePointRight(2).longValueExact()).statusCode()).isEqualTo(200);
		assertThat(this.jdbc.queryForList("SELECT status || ' ' || payment_status FROM bookings ORDER BY start_time",
				String.class)).containsExactly("CONFIRMED FULLY_PAID", "CONFIRMED FULLY_PAID");
	}

	@Test
	void holdsFollowTheBookingFormsRules() throws Exception {
		Client visitor = client();
		String trip = trip("oneWay", 2, "");
		JsonNode first = created(visitor.post(holds(), trip));
		created(visitor.post(holds(), trip));
		// At most 2 ACTIVE holds per visitor; replacing one is fine.
		HttpResponse<String> third = visitor.post(holds(), trip);
		assertThat(third.statusCode()).isEqualTo(429);
		assertThat(third.body()).contains("too_many_holds");
		JsonNode replaced = created(visitor.post(holds(), trip.substring(0, trip.lastIndexOf('}'))
				+ ",\"replaceToken\":\"" + first.get("token").asString() + "\"}"));
		assertThat(JSON.readTree(visitor.get("/api/public/transfer/holds/" + first.get("token").asString()).body())
			.get("status").asString()).isEqualTo("RELEASED");
		// Release, and an expired hold.
		assertThat(visitor.post("/api/public/transfer/holds/" + replaced.get("token").asString() + "/release", "")
			.statusCode()).isEqualTo(204);
		assertThat(visitor.post("/api/public/transfer/holds/unknown/release", "").statusCode()).isEqualTo(204);
		JsonNode late = created(visitor.post(holds(), trip));
		this.jdbc.update("UPDATE transfer_holds SET expires_at = now() - interval '1 minute' WHERE token = ?",
				late.get("token").asString());
		assertThat(JSON.readTree(visitor.get("/api/public/transfer/holds/" + late.get("token").asString()).body())
			.get("status").asString()).isEqualTo("EXPIRED");
		HttpResponse<String> expired = visitor.post(requests(), request(trip,
				"\"holdToken\":\"" + late.get("token").asString() + "\","));
		assertThat(expired.statusCode()).isEqualTo(409);
		assertThat(expired.body()).contains("hold_expired");
		assertThat(visitor.get("/api/public/transfer/holds/nope").statusCode()).isEqualTo(404);
		// The hold checks what the request checks: a car too small, no car.
		assertThat(visitor.post(holds(), trip("oneWay", 5, "")).body()).contains("\"vehicle\":\"too_small\"");
		// Without a hold the request stays as before: Stripe Checkout.
		JsonNode old = created(visitor.post(requests(), request(trip, "\"payment\":\"deposit\",")));
		assertThat(old.get("payment").get("checkoutUrl").asString()).isNotBlank();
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
