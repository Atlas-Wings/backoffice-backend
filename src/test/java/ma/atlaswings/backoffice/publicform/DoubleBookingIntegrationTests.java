package ma.atlaswings.backoffice.publicform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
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
 * One "Pay" made two bookings 4 s apart (live, 2026-12-22). POST /api/public/requests books once per click: the same
 * Idempotency-Key (or, for old forms, the same request within 60 s) gets the first booking's answer, also when both
 * requests come at the same moment (V59).
 */
class DoubleBookingIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testdup01";

	@Autowired
	private PublicFormController form;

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
				VALUES (?, 'Test dup', 95, true, NULL, 'booking', now(), now())""", category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Dup Tours', 'https://dup-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> product = owner.post("/api/products", """
				{"name":"Paid tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "prices":[{"peopleType":"adult","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":30}}],"faqs":[]}""".formatted(category));
		assertThat(product.statusCode()).as(product.body()).isEqualTo(201);
		JsonNode created = JSON.readTree(product.body());
		this.productId = created.get("id").asString();
		this.optionId = created.get("options").get(0).get("id").asString();
		HttpResponse<String> settings = owner.put("/api/config/form-settings", """
				{"version":3,"dates":{"minNoticeHours":24,"maxMonthsAhead":6,"firstSlot":"08:00","lastSlot":"20:00",
				 "slotStepMinutes":15},"tickets":{"maxPerBooking":15,"infantsCountTowardMax":true},
				 "contact":{"languages":["en","fr"],"allowPasteConfirmEmail":true},"help":{"whatsappNumber":null},
				 "payment":{"onlineEnabled":true,"defaultRule":{"depositType":"percent","depositValue":30,
				   "allowFullPayment":true},"timeToPayMinutes":30}}""".replace("\n", ""));
		assertThat(settings.statusCode()).as(settings.body()).isEqualTo(200);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM public_request_claims");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM payment_checkouts");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test dup'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		if (this.original != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.original);
		}
	}

	@Test
	void theSameKeyTwiceGivesOneBookingAndTheSameCheckout() throws Exception {
		String key = UUID.randomUUID().toString();
		HttpResponse<String> first = client().header("Idempotency-Key", key)
			.post("/api/public/requests", request(2, "full"));
		assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
		HttpResponse<String> again = client().header("Idempotency-Key", key)
			.post("/api/public/requests", request(2, "full"));
		assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
		JsonNode a = JSON.readTree(first.body());
		JsonNode b = JSON.readTree(again.body());
		assertThat(b.get("reference").asString()).isEqualTo(a.get("reference").asString());
		assertThat(b.get("payment").get("clientSecret").asString())
			.isEqualTo(a.get("payment").get("clientSecret").asString())
			.isEqualTo(this.paymentGateway.intents.get(0).clientSecret());
		assertThat(b.get("payment").get("mode").asString()).isEqualTo("test");
		assertThat(b.get("payment").get("amount").decimalValue()).isEqualByComparingTo("40");
		assertThat(b.get("payment").get("choice").asString()).isEqualTo("full");
		assertThat(b.get("payment").get("currency").asString()).isEqualTo("EUR");
		assertThat(b.get("payment").get("expiresAt").asString()).isEqualTo(a.get("payment").get("expiresAt").asString());
		assertThat(bookings()).isEqualTo(1);
		assertThat(this.paymentGateway.intents).hasSize(1);
		// The key is kept with the booking.
		assertThat(this.jdbc.queryForObject("""
				SELECT b.reference FROM public_request_claims c JOIN bookings b ON b.id = c.booking_id
				WHERE c.claim_key = ?""", String.class, "key:" + key)).isEqualTo(a.get("reference").asString());
		// Even with other data the key gives the first booking (one key = one click).
		HttpResponse<String> other = client().header("Idempotency-Key", key)
			.post("/api/public/requests", request(3, "deposit"));
		assertThat(other.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(other.body()).get("reference").asString()).isEqualTo(a.get("reference").asString());
		assertThat(bookings()).isEqualTo(1);
		// After 24 h the key is free.
		this.jdbc.update("UPDATE public_request_claims SET created_at = now() - interval '25 hours'");
		HttpResponse<String> later = client().header("Idempotency-Key", key)
			.post("/api/public/requests", request(2, "full"));
		assertThat(later.statusCode()).as(later.body()).isEqualTo(201);
		assertThat(bookings()).isEqualTo(2);
	}

	@Test
	void withoutAKeyTheSameRequestWithin60SecondsGivesOneBooking() throws Exception {
		HttpResponse<String> first = client().post("/api/public/requests", request(2, null));
		assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
		// Same data (the form opened at another time, the email in other letters): the same request.
		HttpResponse<String> again = client().post("/api/public/requests", request(2, null)
			.replace("\"emma@example.com\"", "\"Emma@Example.com\"")
			.replaceAll("\"startedAt\":\"[^\"]*\"", "\"startedAt\":\"" + Instant.now().minusSeconds(30) + "\""));
		assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
		assertThat(JSON.readTree(again.body()).get("reference").asString())
			.isEqualTo(JSON.readTree(first.body()).get("reference").asString());
		assertThat(bookings()).isEqualTo(1);
		// After 60 s it is a new booking.
		this.jdbc.update("UPDATE public_request_claims SET created_at = now() - interval '61 seconds'");
		HttpResponse<String> later = client().post("/api/public/requests", request(2, null));
		assertThat(later.statusCode()).as(later.body()).isEqualTo(201);
		assertThat(bookings()).isEqualTo(2);
	}

	@Test
	void anotherKeyOrOtherDataGivesTwoBookings() throws Exception {
		assertThat(client().header("Idempotency-Key", UUID.randomUUID().toString())
			.post("/api/public/requests", request(2, null)).statusCode()).isEqualTo(201);
		assertThat(client().header("Idempotency-Key", UUID.randomUUID().toString())
			.post("/api/public/requests", request(2, null)).statusCode()).isEqualTo(201);
		assertThat(bookings()).isEqualTo(2);
		// No key: other tickets, another email, another payment choice.
		assertThat(client().post("/api/public/requests", request(2, null)).statusCode()).isEqualTo(201);
		assertThat(client().post("/api/public/requests", request(3, null)).statusCode()).isEqualTo(201);
		assertThat(client().post("/api/public/requests",
				request(2, null).replace("emma@example.com", "paul@example.com")).statusCode()).isEqualTo(201);
		assertThat(client().post("/api/public/requests", request(2, "deposit")).statusCode()).isEqualTo(201);
		assertThat(bookings()).isEqualTo(6);
		assertThat(this.jdbc.queryForObject("SELECT count(DISTINCT reference) FROM bookings", Integer.class)).isEqualTo(6);
	}

	@Test
	void twoRequestsAtTheSameMomentWithTheSameKeyGiveOneBooking() throws Exception {
		String key = UUID.randomUUID().toString();
		int n = 4;
		CountDownLatch go = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(n);
		try {
			List<Future<HttpResponse<String>>> sent = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				Client visitor = client().header("Idempotency-Key", key);
				String body = request(2, "full");
				Callable<HttpResponse<String>> call = () -> {
					go.await();
					return visitor.post("/api/public/requests", body);
				};
				sent.add(pool.submit(call));
			}
			go.countDown();
			List<Integer> codes = new ArrayList<>();
			List<String> references = new ArrayList<>();
			List<String> urls = new ArrayList<>();
			for (Future<HttpResponse<String>> f : sent) {
				HttpResponse<String> r = f.get(60, TimeUnit.SECONDS);
				codes.add(r.statusCode());
				JsonNode body = JSON.readTree(r.body());
				references.add(body.get("reference").asString());
				urls.add(body.get("payment").get("clientSecret").asString());
			}
			assertThat(codes).containsOnly(201, 200);
			assertThat(codes.stream().filter((c) -> c == 201).count()).isEqualTo(1);
			assertThat(references).hasSize(n).containsOnly(references.get(0));
			assertThat(urls).containsOnly(urls.get(0));
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(bookings()).isEqualTo(1);
		assertThat(this.paymentGateway.intents).hasSize(1);
	}

	@Test
	void theSameRequestWithoutAKeyAtTheSameMomentGivesOneBooking() throws Exception {
		int n = 3;
		CountDownLatch go = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(n);
		try {
			List<Future<HttpResponse<String>>> sent = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				Client visitor = client();
				String body = request(2, null);
				sent.add(pool.submit(() -> {
					go.await();
					return visitor.post("/api/public/requests", body);
				}));
			}
			go.countDown();
			List<String> references = new ArrayList<>();
			for (Future<HttpResponse<String>> f : sent) {
				HttpResponse<String> r = f.get(60, TimeUnit.SECONDS);
				assertThat(r.statusCode()).as(r.body()).isIn(200, 201);
				references.add(JSON.readTree(r.body()).get("reference").asString());
			}
			assertThat(references).containsOnly(references.get(0));
		}
		finally {
			pool.shutdownNow();
		}
		assertThat(bookings()).isEqualTo(1);
	}

	@Test
	void aFailedOrCancelledRequestFreesTheKey() throws Exception {
		// A bad key.
		HttpResponse<String> bad = client().header("Idempotency-Key", "a b")
			.post("/api/public/requests", request(2, null));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("\"idempotencyKey\":\"invalid\"");
		// A request with an error books nothing and keeps nothing: the fixed request with the same key books.
		String key = UUID.randomUUID().toString();
		HttpResponse<String> wrong = client().header("Idempotency-Key", key)
			.post("/api/public/requests", request(2, null).replace("\"time\":\"09:00\"", "\"time\":\"10:00\""));
		assertThat(wrong.statusCode()).isEqualTo(400);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM public_request_claims", Integer.class)).isZero();
		assertThat(client().header("Idempotency-Key", key).post("/api/public/requests", request(2, null)).statusCode())
			.isEqualTo(201);
		// Old form: the first booking was cancelled (payment expired): the same request books again.
		HttpResponse<String> first = client().post("/api/public/requests", request(4, "full"));
		assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE reference = ?",
				JSON.readTree(first.body()).get("reference").asString());
		HttpResponse<String> again = client().post("/api/public/requests", request(4, "full"));
		assertThat(again.statusCode()).as(again.body()).isEqualTo(201);
		assertThat(bookings()).isEqualTo(3);
	}

	private int bookings() {
		return this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class);
	}

	private String request(int adults, String payment) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"adult":%d},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en",%s"website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.optionId, this.day, adults,
					(payment != null) ? "\"payment\":\"" + payment + "\"," : "", Instant.now().minusSeconds(60));
	}

}
