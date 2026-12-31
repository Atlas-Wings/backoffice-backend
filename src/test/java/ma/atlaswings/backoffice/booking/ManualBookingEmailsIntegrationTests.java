package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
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

/** Owner, 2026-12-31: every booking added by hand emails the client (no switch). */
class ManualBookingEmailsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String CLIENT = "client.manual@example.com";

	@Autowired
	private BookingEmails emails;

	private String productId;

	private String optionId;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(5);
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, 'Mail tours', 1, true, NULL, now(), now())""", category);
		JsonNode product = created(owner.post("/api/products", """
				{"name":"Imlil walk","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				   "prices":[{"peopleType":"adult","price":40}]}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20},"faqs":[]}""".formatted(category)));
		this.productId = product.get("id").asString();
		this.optionId = product.get("options").get(0).get("id").asString();
		this.mails.clear();
		this.mails.failing = false;
	}

	@AfterEach
	void clean() {
		if (this.mails != null) {
			this.mails.failing = false;
		}
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
	}

	private String booking(String status, String email) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"adult":2},%s
				 "customer":{"fullName":"Lina Haddad","phone":"+33 6 12 34 56 78"%s}}"""
			.formatted(this.productId, this.optionId, this.day, (status != null) ? "\"status\":\"" + status + "\"," : "",
					(email != null) ? ",\"email\":\"" + email + "\"" : "");
	}

	@Test
	void aConfirmedBookingSendsTheConfirmationOnce() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode made = created(owner.post("/api/bookings", booking(null, CLIENT)));
		assertThat(made.get("status").asString()).isEqualTo("CONFIRMED");
		assertThat(made.get("customerEmail").asString()).isEqualTo("queued");
		assertThat(this.emails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		var sent = this.mails.to(CLIENT);
		assertThat(sent).hasSize(1);
		assertThat(sent.get(0).subject()).isEqualTo("Your booking " + made.get("reference").asString() + " is confirmed");
		assertThat(sent.get(0).text()).contains("Your booking is confirmed", "Imlil walk");
		// The staff get nothing for a booking they added; an edit sends nothing; reading it sends nothing.
		assertThat(this.mails.to("owner@example.com")).isEmpty();
		String id = made.get("id").asString();
		ok(owner.put("/api/bookings/" + id, booking("CONFIRMED", CLIENT).replace("\"adult\":2", "\"adult\":3")));
		ok(owner.get("/api/bookings/" + id));
		assertThat(this.emails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		assertThat(this.mails.to(CLIENT)).hasSize(1);
		// Other answers don't carry the field.
		assertThat(ok(owner.get("/api/bookings/" + id)).get("customerEmail").isNull()).isTrue();
	}

	@Test
	void aNewBookingSendsRequestReceivedThenTheConfirmation() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode made = created(owner.post("/api/bookings", booking("NEW", CLIENT)));
		String reference = made.get("reference").asString();
		assertThat(this.emails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		var first = this.mails.to(CLIENT);
		assertThat(first).hasSize(1);
		assertThat(first.get(0).subject()).isEqualTo("We received your booking request " + reference);
		assertThat(first.get(0).text()).contains("We received your booking request").doesNotContain("is confirmed");
		// A later confirm sends its email, as today.
		ok(owner.post("/api/bookings/" + made.get("id").asString() + "/confirm", "{}"));
		assertThat(this.mails.awaitTo(CLIENT, 2)).hasSize(2);
		assertThat(this.mails.to(CLIENT).get(1).subject()).isEqualTo("Your booking " + reference + " is confirmed");
	}

	@Test
	void noAddressOrAFailedMailNeverFailsTheBooking() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode none = created(owner.post("/api/bookings", booking(null, null)));
		assertThat(none.get("customerEmail").asString()).isEqualTo("no_address");
		this.mails.failing = true;
		JsonNode down = created(owner.post("/api/bookings", booking(null, CLIENT)));
		assertThat(down.get("customerEmail").asString()).isEqualTo("queued");
		assertThat(this.emails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		assertThat(this.mails.count()).isZero();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isEqualTo(2);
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
