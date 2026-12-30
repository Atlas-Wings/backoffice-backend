package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * "My booking" (owner, 2026-12-30, design/my-booking/API.md): the code + the email open the booking; every miss is the
 * same 404; limits per IP, code and email; a round trip opens both legs; nothing private in the answer.
 */
class MyBookingIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testmybook";

	private static final String OTHER = "brand_testmyothr";

	@Autowired
	private PublicFormController form;

	private String productId;

	private String optionId;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(7);
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'My tours', 1, true, NULL, now(), now())""", category);
		for (String b : new String[] { BRAND, OTHER }) {
			this.jdbc.update("""
					INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
					VALUES (?, ?, ?, ?, true, now(), now())""", UUID.randomUUID(), b, "My Tours " + b, "https://" + b + ".example");
		}
		user("owner@example.com", Role.OWNER);
		JsonNode product = JSON.readTree(loggedIn("owner@example.com").post("/api/products", """
				{"name":"Ourika valley","categoryId":"%s","freeCancellationHours":24,
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Day","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				   "prices":[{"peopleType":"adult","price":20}],"capacity":{"minPeople":1,"maxPeople":6,"seatsPerDay":20}}],
				 "faqs":[]}""".formatted(category)).body());
		this.productId = product.get("id").asString();
		this.optionId = product.get("options").get(0).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories WHERE name = 'My tours'");
		this.jdbc.update("DELETE FROM brands WHERE public_id IN (?, ?)", BRAND, OTHER);
	}

	@Test
	void theCodeAndTheEmailOpenTheBooking() throws Exception {
		String reference = book("emma@example.com");
		this.jdbc.update("UPDATE bookings SET internal_note = 'VIP: secret note' WHERE reference = ?", reference);
		// Any case, spaces, with or without "AW-".
		HttpResponse<String> found = look(reference.substring(3).toLowerCase(), "  Emma@Example.COM ", BRAND, "10.1.0.1");
		assertThat(found.statusCode()).as(found.body()).isEqualTo(200);
		assertThat(found.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
		JsonNode answer = JSON.readTree(found.body());
		JsonNode b = answer.get("bookings").get(0);
		assertThat(answer.get("bookings")).hasSize(1);
		assertThat(b.get("reference").asString()).isEqualTo(reference);
		assertThat(b.get("status").asString()).isEqualTo("waiting");
		assertThat(b.get("kind").asString()).isEqualTo("tour");
		assertThat(b.get("product").asString()).isEqualTo("Ourika valley");
		assertThat(b.get("option").asString()).isEqualTo("Day");
		assertThat(b.get("date").asString()).isEqualTo(this.day.toString());
		assertThat(b.get("time").asString()).isEqualTo("09:00");
		assertThat(b.get("people").get(0).get("count").asInt()).isEqualTo(2);
		assertThat(b.get("freeCancellationUntil").asString()).startsWith(this.day.minusDays(1).toString() + "T09:00");
		assertThat(answer.get("currency").asString()).isEqualTo("EUR");
		assertThat(answer.get("trip").get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(answer.get("trip").get("leftToPay").decimalValue()).isEqualByComparingTo("40");
		// Nothing private: no ids, notes, staff, history, the email or the phone.
		assertThat(found.body()).doesNotContain(this.productId, this.optionId, "VIP", "secret", "emma@", "+336",
				"612345678", "internalNote", "history", "\"id\"", "createdBy", "stripe", "Stripe", "customer");

		// Every miss: the very same 404.
		String miss = null;
		String[][] wrong = { { reference, "paul@example.com", BRAND }, { "AW-22222", "emma@example.com", BRAND },
				{ reference, "emma@example.com", OTHER }, { reference, "emma@example.com", "brand_nope0000" },
				{ "AW-0OIL1", "emma@example.com", BRAND }, { "", "", "" }, { null, null, null } };
		int ip = 10;
		for (String[] w : wrong) {
			HttpResponse<String> r = look(w[0], w[1], w[2], "10.1.0." + (ip++));
			assertThat(r.statusCode()).as(String.join(",", String.valueOf(w[0]), String.valueOf(w[1]))).isEqualTo(404);
			miss = (miss == null) ? r.body() : miss;
			assertThat(r.body()).isEqualTo(miss);
		}
		assertThat(miss).isEqualTo("{\"error\":\"booking_not_found\",\"message\":\"No booking matches this code and email\"}");

		// A booking made by hand (no brand) opens from any brand site.
		this.jdbc.update("UPDATE bookings SET brand_id = NULL WHERE reference = ?", reference);
		assertThat(look(reference, "emma@example.com", OTHER, "10.1.0.30").statusCode()).isEqualTo(200);
	}

	@Test
	void everyStatusReadsForTheClient() throws Exception {
		String reference = book("emma@example.com");
		// ASSIGNED needs a driver on the row: its mapping is checked directly.
		assertThat(MyBookingService.clientStatus("ASSIGNED")).isEqualTo("confirmed");
		String[][] statuses = { { "NEW", "waiting" }, { "AWAITING_PAYMENT", "waiting_payment" },
				{ "CONFIRMED", "confirmed" }, { "DONE", "done" }, { "CANCELLED", "cancelled" } };
		int ip = 1;
		for (String[] s : statuses) {
			this.jdbc.update("UPDATE bookings SET status = ? WHERE reference = ?", s[0], reference);
			HttpResponse<String> r = look(reference, "emma@example.com", BRAND, "10.2.0." + (ip++));
			assertThat(r.statusCode()).as(s[0]).isEqualTo(200);
			assertThat(JSON.readTree(r.body()).get("bookings").get(0).get("status").asString()).as(s[0]).isEqualTo(s[1]);
			this.form.clearLimits();
		}
	}

	@Test
	void eitherCodeOfARoundTripOpensBothLegs() throws Exception {
		String out = book("emma@example.com");
		String back = book("emma@example.com", 3);
		String outId = id(out);
		String backId = id(back);
		// Two linked legs (as the transfer form makes them), with a promo split on both and a deposit paid.
		this.jdbc.update("""
				UPDATE bookings SET transfer = jsonb_build_object('leg', 'outbound', 'linkedBookingId', ?::text,
				  'from', jsonb_build_object('label', 'Marrakech Menara Airport (RAK)'),
				  'to', jsonb_build_object('label', 'Riad Yasmine, Medina')), flight = 'AT 805', amount_paid = 10
				WHERE id = ?::uuid""", backId, outId);
		this.jdbc.update("""
				UPDATE bookings SET transfer = jsonb_build_object('leg', 'return', 'linkedBookingId', ?::text,
				  'from', jsonb_build_object('label', 'Riad Yasmine, Medina'),
				  'to', jsonb_build_object('label', 'Marrakech Menara Airport (RAK)')), amount_paid = 0
				WHERE id = ?::uuid""", outId, backId);
		for (String code : new String[] { out, back }) {
			JsonNode a = JSON.readTree(look(code, "emma@example.com", BRAND, "10.3.0." + code.charAt(4)).body());
			assertThat(a.get("bookings")).hasSize(2);
			assertThat(a.get("bookings").get(0).get("reference").asString()).isEqualTo(out);
			assertThat(a.get("bookings").get(0).get("leg").asString()).isEqualTo("outbound");
			assertThat(a.get("bookings").get(0).get("flight").asString()).isEqualTo("AT 805");
			assertThat(a.get("bookings").get(0).get("route").get("from").asString())
				.isEqualTo("Marrakech Menara Airport (RAK)");
			assertThat(a.get("bookings").get(1).get("reference").asString()).isEqualTo(back);
			// The whole trip's money once (40 + 60).
			assertThat(a.get("trip").get("total").decimalValue()).isEqualByComparingTo("100");
			assertThat(a.get("trip").get("paid").decimalValue()).isEqualByComparingTo("10");
			assertThat(a.get("trip").get("leftToPay").decimalValue()).isEqualByComparingTo("90");
			this.form.clearLimits();
		}
		// One leg cancelled (money paid on it too): its own status, it owes nothing, and paid counts only the legs
		// still on, so total = paid + left.
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED', amount_paid = 15 WHERE id = ?::uuid", backId);
		JsonNode a = JSON.readTree(look(out, "emma@example.com", BRAND, "10.3.1.1").body());
		assertThat(a.get("bookings").get(1).get("status").asString()).isEqualTo("cancelled");
		assertThat(a.get("bookings").get(0).get("status").asString()).isEqualTo("waiting");
		assertThat(a.get("trip").get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(a.get("trip").get("paid").decimalValue()).isEqualByComparingTo("10");
		assertThat(a.get("trip").get("leftToPay").decimalValue()).isEqualByComparingTo("30");
		// Every leg cancelled: what the client paid stays shown.
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE id = ?::uuid", outId);
		this.form.clearLimits();
		JsonNode all = JSON.readTree(look(out, "emma@example.com", BRAND, "10.3.1.2").body());
		assertThat(all.get("trip").get("total").decimalValue()).isEqualByComparingTo("0");
		assertThat(all.get("trip").get("paid").decimalValue()).isEqualByComparingTo("25");
		assertThat(all.get("trip").get("leftToPay").decimalValue()).isEqualByComparingTo("0");
	}

	@Test
	void triesAreLimitedPerIpCodeAndEmail() throws Exception {
		String reference = book("emma@example.com");
		// Per code: 5 an hour (from 5 IPs, so the IP limit is not the one that stops it).
		for (int i = 1; i <= 5; i++) {
			assertThat(look(reference, "x" + i + "@example.com", BRAND, "10.4.0." + i).statusCode()).isEqualTo(404);
		}
		HttpResponse<String> code = look(reference, "emma@example.com", BRAND, "10.4.0.9");
		assertThat(code.statusCode()).isEqualTo(429);
		assertThat(code.body()).contains("\"error\":\"too_many_tries\"", "retryAfterSeconds");
		assertThat(code.headers().firstValue("Retry-After")).isPresent();
		this.form.clearLimits();
		// Per email: 10 an hour, whatever the code.
		for (int i = 1; i <= 10; i++) {
			look("AW-2222" + (char) ('2' + (i % 8)) , "emma@example.com", BRAND, "10.5.0." + i);
		}
		assertThat(look(reference, "emma@example.com", BRAND, "10.5.1.1").statusCode()).isEqualTo(429);
		this.form.clearLimits();
		// Per IP: 10 per 10 minutes.
		for (int i = 1; i <= 10; i++) {
			look("AW-3333" + (char) ('2' + (i % 8)), "p" + i + "@example.com", BRAND, "10.6.0.1");
		}
		assertThat(look(reference, "emma@example.com", BRAND, "10.6.0.1").statusCode()).isEqualTo(429);
		// Another IP still gets in.
		assertThat(look(reference, "emma@example.com", BRAND, "10.6.0.2").statusCode()).isEqualTo(200);
	}

	// ---------------------------------------------------------------- helpers

	private HttpResponse<String> look(String reference, String email, String brand, String ip) throws Exception {
		ObjectNodeBody body = new ObjectNodeBody(reference, email, brand);
		return client().header("X-Forwarded-For", ip).post("/api/public/my-booking", JSON.writeValueAsString(body));
	}

	private record ObjectNodeBody(String reference, String email, String brand) {
	}

	private String book(String email) throws Exception {
		return book(email, 2);
	}

	private String book(String email, int adults) throws Exception {
		this.form.clearLimits();
		HttpResponse<String> sent = client().header("X-Forwarded-For", "10.9." + email.length() + "." + (int) (Math.random() * 200))
			.post("/api/public/requests", """
					{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":%d},
					 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"%s",
					 "language":"en","website":"","startedAt":"%s"}"""
				.formatted(this.productId, BRAND, this.optionId, this.day, adults, email,
						Instant.now().minusSeconds(60)));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		this.form.clearLimits();
		return JSON.readTree(sent.body()).get("reference").asString();
	}

	private String id(String reference) {
		return this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, reference);
	}

}
