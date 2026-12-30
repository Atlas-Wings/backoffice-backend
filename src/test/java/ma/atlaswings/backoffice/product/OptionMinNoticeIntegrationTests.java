package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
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
 * A minimum notice per option (owner, 2026-12-30): its own value overrides the Form settings one, null = the Form
 * settings one, read live. The day D is in 2 days; H = the whole hours from now to D 12:00, so a notice of H hours
 * still opens 12:00 and H + 1 closes it.
 */
class OptionMinNoticeIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testnotice";

	private static final String DAYS = "[\"mon\",\"tue\",\"wed\",\"thu\",\"fri\",\"sat\",\"sun\"]";

	private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController form;

	private UUID category;

	private LocalDate day;

	private int hours;

	private int lateNotice;

	private String formSettings;

	private String productId;

	private JsonNode options;

	@BeforeEach
	void setUp() throws Exception {
		this.formSettings = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1",
				String.class);
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZONE).plusDays(2);
		long minutes = minutesToNoon();
		// Keep away from the half-hour edges (the night starts are 30 minutes apart): move the test clock a little.
		if (minutes % 30 < 3 || minutes % 30 > 27) {
			this.clock.advance(Duration.ofMinutes(8));
			minutes = minutesToNoon();
		}
		this.hours = (int) (minutes / 60);
		// 23:30 on D is H + 11.5 h away, 00:30 the next day H + 12.5 h: a notice between the two.
		this.lateNotice = this.hours + ((minutes % 60 < 30) ? 12 : 13);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test notice', 99, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Notice Tours', 'https://notice.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		// Night starts allowed; the general notice closes 12:00 on D.
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings, '{dates}', coalesce(settings -> 'dates', '{}'::jsonb)
				  || jsonb_build_object('firstSlot', '00:00', 'lastSlot', '23:45', 'minNoticeHours', ?::int), true)
				WHERE id = 1""", this.hours + 5);
		HttpResponse<String> made = loggedIn("owner@example.com").post("/api/products", product(
				option("Normal", fixed(), null), option("Quick", fixed(), this.hours - 2),
				option("Slow", fixed(), this.hours + 2), option("Free", fixed(), 0),
				option("No time", "{\"weekdays\":" + DAYS + ",\"mode\":\"none\"}", this.hours + 2),
				option("Late night", "{\"weekdays\":" + DAYS + ",\"mode\":\"repeating\",\"everyMinutes\":30,"
						+ "\"windows\":[{\"from\":\"23:30\",\"to\":\"01:00\"}]}", this.lateNotice)));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		this.productId = p.get("id").asString();
		this.options = p.get("options");
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM booking_holds");
		this.jdbc.update("DELETE FROM booking_leads");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test notice'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
		this.clock.reset();
		if (this.formSettings != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.formSettings);
		}
	}

	@Test
	void eachOptionUsesItsOwnNoticeElseTheGeneralOne() throws Exception {
		// The hub: the option's own value, null = the general one; the general one in /options.
		assertThat(this.options.get(0).get("minNoticeHours").isNull()).isTrue();
		assertThat(this.options.get(1).get("minNoticeHours").asInt()).isEqualTo(this.hours - 2);
		assertThat(this.options.get(3).get("minNoticeHours").asInt()).isZero();
		Client owner = loggedIn("owner@example.com");
		assertThat(JSON.readTree(owner.get("/api/products/options").body()).get("minNoticeHours").asInt())
			.isEqualTo(this.hours + 5);
		// The form: the EFFECTIVE value of each option, never null.
		JsonNode form = publicOptions();
		assertThat(form.get(0).get("minNoticeHours").asInt()).isEqualTo(this.hours + 5);
		assertThat(form.get(1).get("minNoticeHours").asInt()).isEqualTo(this.hours - 2);
		assertThat(form.get(3).get("minNoticeHours").asInt()).isZero();
		// The day: open (Quick, Free, No time, Late night), closed for Normal (general) and Slow (bigger).
		JsonNode d = availability();
		assertThat(d.get("status").asString()).isEqualTo("open");
		assertThat(status(d, 0)).isEqualTo("closed");
		assertThat(status(d, 1)).isEqualTo("open");
		assertThat(status(d, 2)).isEqualTo("closed");
		assertThat(status(d, 3)).isEqualTo("open");
		// No time counts to the end of the day: 12:00 + 2 h is still that day.
		assertThat(status(d, 4)).isEqualTo("open");
		// The night starts count from their real moment (the next day): 00:30 is after the notice, 23:30 before.
		assertThat(status(d, 5)).isEqualTo("open");

		// Hold and request follow the option's notice.
		assertThat(reason(client().post("/api/public/holds?brand=" + BRAND, hold(0, "12:00")))).isEqualTo("too_soon");
		assertThat(reason(client().post("/api/public/holds?brand=" + BRAND, hold(2, "12:00")))).isEqualTo("too_soon");
		assertThat(client().post("/api/public/holds?brand=" + BRAND, hold(1, "12:00")).statusCode()).isEqualTo(201);
		assertThat(reason(client().header("X-Forwarded-For", "10.9.0.1").post("/api/public/requests",
				request(0, "12:00", "emma@example.com")))).isEqualTo("too_soon");
		assertThat(client().header("X-Forwarded-For", "10.9.0.2").post("/api/public/requests",
				request(1, "12:00", "paul@example.com")).statusCode()).isEqualTo(201);
		assertThat(client().header("X-Forwarded-For", "10.9.0.3").post("/api/public/requests",
				request(3, "12:00", "zoe@example.com")).statusCode()).isEqualTo(201);
		assertThat(client().header("X-Forwarded-For", "10.9.0.4").post("/api/public/requests",
				request(5, "00:30", "ines@example.com")).statusCode()).isEqualTo(201);
		// 23:30 on D is before the notice: refused.
		assertThat(reason(client().header("X-Forwarded-For", "10.9.0.5").post("/api/public/requests",
				request(5, "23:30", "noa@example.com")))).isEqualTo("too_soon");

		// The general one is read live: lowered to 0, Normal opens; the options with their own don't move.
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings, '{dates,minNoticeHours}', '0') WHERE id = 1""");
		JsonNode later = publicOptions();
		assertThat(later.get(0).get("minNoticeHours").asInt()).isZero();
		assertThat(later.get(2).get("minNoticeHours").asInt()).isEqualTo(this.hours + 2);
		JsonNode d2 = availability();
		assertThat(status(d2, 0)).isEqualTo("open");
		assertThat(status(d2, 2)).isEqualTo("closed");
	}

	@Test
	void theHubSavesKeepsAndResetsIt() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String quick = this.options.get(1).get("id").asString();
		// Left out = kept; null = back to the general one; 0 stays 0.
		JsonNode kept = JSON.readTree(owner.put("/api/products/" + this.productId,
				product(withId(quick, option("Quick", fixed(), null).replace(",\"minNoticeHours\":null", ""))))
			.body());
		assertThat(kept.get("options").get(0).get("minNoticeHours").asInt()).isEqualTo(this.hours - 2);
		JsonNode reset = JSON.readTree(owner.put("/api/products/" + this.productId,
				product(withId(quick, option("Quick", fixed(), null)))).body());
		assertThat(reset.get("options").get(0).get("minNoticeHours").isNull()).isTrue();
		JsonNode zero = JSON.readTree(owner.put("/api/products/" + this.productId,
				product(withId(quick, option("Quick", fixed(), 0)))).body());
		assertThat(zero.get("options").get(0).get("minNoticeHours").asInt()).isZero();
		// 0 to 720 only.
		for (int wrong : new int[] { -1, 721 }) {
			HttpResponse<String> bad = owner.put("/api/products/" + this.productId,
					product(withId(quick, option("Quick", fixed(), wrong))));
			assertThat(bad.statusCode()).as("" + wrong).isEqualTo(400);
			assertThat(bad.body()).contains("options[0].minNoticeHours: 0 to 720");
		}
		assertThat(owner.put("/api/products/" + this.productId,
				product(withId(quick, option("Quick", fixed(), 720)))).statusCode()).isEqualTo(200);
		// A duplicate sends it: the copy keeps it.
		HttpResponse<String> copy = owner.post("/api/products", product(option("Quick copy", fixed(), 48))
			.replace("\"name\":\"Notice tour\"", "\"name\":\"Notice tour copy\""));
		assertThat(copy.statusCode()).as(copy.body()).isEqualTo(201);
		assertThat(JSON.readTree(copy.body()).get("options").get(0).get("minNoticeHours").asInt()).isEqualTo(48);
	}

	// ---------------------------------------------------------------- helpers

	private long minutesToNoon() {
		return Duration.between(Instant.now(this.clock), ZonedDateTime.of(this.day, java.time.LocalTime.NOON, ZONE)
			.toInstant()).toMinutes();
	}

	private static String fixed() {
		return "{\"weekdays\":" + DAYS + ",\"mode\":\"fixed\",\"times\":[\"12:00\"]}";
	}

	private static String option(String name, String schedule, Integer notice) {
		return """
				{"name":"%s","tier":"CLASSIC","privacy":"shared","schedule":%s,
				 "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40},"minNoticeHours":%s}"""
			.formatted(name, schedule, notice);
	}

	private static String withId(String id, String option) {
		return "{\"id\":\"" + id + "\"," + option.strip().substring(1);
	}

	private String product(String... options) {
		return """
				{"name":"Notice tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[%s],"faqs":[]}""".formatted(this.category, String.join(",", options));
	}

	private JsonNode publicOptions() throws Exception {
		return JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + this.productId).body())
			.get("product")
			.get("options");
	}

	private JsonNode availability() throws Exception {
		JsonNode a = JSON.readTree(client().get("/api/public/availability?brand=" + BRAND + "&product="
				+ this.productId + "&month=" + java.time.YearMonth.from(this.day)).body());
		for (JsonNode d : a.get("days")) {
			if (d.get("date").asString().equals(this.day.toString())) {
				return d;
			}
		}
		throw new AssertionError("no day: " + a);
	}

	private String status(JsonNode day, int option) {
		return day.get("options").get(this.options.get(option).get("id").asString()).get("status").asString();
	}

	private String hold(int option, String time) {
		return """
				{"productId":"%s","optionId":"%s","date":"%s","time":"%s","tickets":{"traveler":1}}"""
			.formatted(this.productId, this.options.get(option).get("id").asString(), this.day, time);
	}

	private String request(int option, String time, String email) {
		return """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"%s","tickets":{"traveler":1},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"%s",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(this.productId, BRAND, this.options.get(option).get("id").asString(), this.day, time, email,
					Instant.now().minusSeconds(60));
	}

	private static String reason(HttpResponse<String> response) throws Exception {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
		return JSON.readTree(response.body()).get("reasons").get("date").asString();
	}

}
