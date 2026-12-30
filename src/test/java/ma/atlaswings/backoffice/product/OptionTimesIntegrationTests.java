package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Option times (design/option-times, owner 2026-12-30): "No time", and open hours that pass midnight. */
class OptionTimesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testtimes";

	private static final String DAYS = "[\"mon\",\"tue\",\"wed\",\"thu\",\"fri\",\"sat\",\"sun\"]";

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController form;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	private UUID category;

	private LocalDate day;

	@BeforeEach
	void setUp() {
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test times', 99, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Times Tours', 'https://times.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM booking_holds");
		this.jdbc.update("DELETE FROM booking_leads");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test times'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	private static String option(String name, String schedule) {
		return """
				{"name":"%s","tier":"CLASSIC","privacy":"shared","schedule":%s,
				 "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				 "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}""".formatted(name, schedule);
	}

	private static String open(String windows) {
		return "{\"weekdays\":" + DAYS + ",\"mode\":\"open\",\"windows\":" + windows + "}";
	}

	private String product(String... options) {
		return """
				{"name":"Night tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[%s],"faqs":[]}""".formatted(this.category, String.join(",", options));
	}

	@Test
	void openHoursMayEndTheNextDay() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// 18:00–03:00 and 18:00–00:00 end the next day: saved.
		HttpResponse<String> made = owner.post("/api/products", product(
				option("Night", open("[{\"from\":\"18:00\",\"to\":\"03:00\"}]")),
				option("Evening", open("[{\"from\":\"18:00\",\"to\":\"00:00\"}]")),
				option("Day and night", open("[{\"from\":\"09:00\",\"to\":\"12:00\"},{\"from\":\"18:00\",\"to\":\"03:00\"}]"))));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		assertThat(p.get("options").get(0).get("schedule").get("windows").toString())
			.isEqualTo("[{\"from\":\"18:00\",\"to\":\"03:00\"}]");
		// The booking form keeps such a window.
		JsonNode form = JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product="
				+ p.get("id").asString()).body());
		assertThat(form.get("product").get("options").get(0).get("windows").toString())
			.isEqualTo("[{\"from\":\"18:00\",\"to\":\"03:00\"}]");

		// Equal times, overlaps around midnight (also with the next open day), repeating past midnight (later).
		HttpResponse<String> bad = owner.post("/api/products", product(
				option("Same", open("[{\"from\":\"10:00\",\"to\":\"10:00\"}]")),
				option("Overlap", open("[{\"from\":\"18:00\",\"to\":\"03:00\"},{\"from\":\"01:00\",\"to\":\"05:00\"}]")),
				option("Next day", open("[{\"from\":\"02:00\",\"to\":\"04:00\"},{\"from\":\"18:00\",\"to\":\"03:00\"}]")),
				option("Repeating", "{\"weekdays\":" + DAYS
						+ ",\"mode\":\"repeating\",\"everyMinutes\":60,\"windows\":[{\"from\":\"18:00\",\"to\":\"03:00\"}]}"),
				option("Unknown", "{\"weekdays\":" + DAYS + ",\"mode\":\"later\"}")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].schedule.windows[0]: use two different times",
				"options[1].schedule.windows: they overlap", "options[2].schedule.windows: they overlap",
				"options[3].schedule.windows[0].to: after from",
				"options[4].schedule.mode: fixed, repeating, open or none");
	}

	@Test
	void theNoticeCountsToTheWindowEndOnTheNextDay() {
		ProductRequest.OptionSchedule night = new ProductRequest.OptionSchedule(List.of("mon"), "open", List.of(),
				List.of(new ProductRequest.TimeWindow("09:00", "12:00"), new ProductRequest.TimeWindow("18:00", "03:00")),
				null);
		ProductRequest.Option open = new ProductRequest.Option(UUID.randomUUID(), "Night", null, null, List.of(), null,
				null, List.of(), null, null, null, null, "shared", null, night, null);
		LocalDate friday = LocalDate.of(2027, 1, 8);
		assertThat(OptionDefaults.dayEnd(open, friday)).isEqualTo(friday.plusDays(1).atTime(3, 0));
		ProductRequest.Option none = new ProductRequest.Option(UUID.randomUUID(), "Any time", null, null, List.of(),
				null, null, List.of(), null, null, null, null, "shared", null,
				new ProductRequest.OptionSchedule(List.of("mon"), "none", List.of(), List.of(), null), null);
		assertThat(OptionDefaults.dayEnd(none, friday)).isEqualTo(friday.plusDays(1).atStartOfDay());
		assertThat(OptionDefaults.noStartTime(none)).isTrue();
	}

	@Test
	void noTimeIsADateOnlyEverywhere() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> made = owner.post("/api/products", product(option("Any time",
				"{\"weekdays\":" + DAYS + ",\"mode\":\"none\",\"times\":[\"09:00\"],\"windows\":[{\"from\":\"09:00\",\"to\":\"10:00\"}],\"everyMinutes\":30}")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String productId = p.get("id").asString();
		JsonNode option = p.get("options").get(0);
		String optionId = option.get("id").asString();
		// Saved with no times, no windows, no step.
		assertThat(option.get("schedule").toString()).isEqualTo("{\"weekdays\":" + DAYS
				+ ",\"mode\":\"none\",\"times\":[],\"windows\":[],\"everyMinutes\":null}");
		assertThat(option.get("startTimes").size()).isZero();
		JsonNode publicOption = JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)
			.body()).get("product").get("options").get(0);
		assertThat(publicOption.get("scheduleMode").asString()).isEqualTo("none");

		// The day is bookable (seats per day).
		JsonNode month = JSON.readTree(client().get("/api/public/availability?brand=" + BRAND + "&product=" + productId
				+ "&month=" + java.time.YearMonth.from(this.day)).body());
		boolean open = false;
		for (JsonNode d : month.get("days")) {
			open |= d.get("date").asString().equals(this.day.toString()) && d.get("status").asString().equals("open");
		}
		assertThat(open).isTrue();

		// Hold and request without a time; a sent time is ignored.
		String held = """
				{"productId":"%s","optionId":"%s","date":"%s","tickets":{"traveler":2}}"""
			.formatted(productId, optionId, this.day);
		HttpResponse<String> hold = client().post("/api/public/holds?brand=" + BRAND, held);
		assertThat(hold.statusCode()).as(hold.body()).isEqualTo(201);
		String token = JSON.readTree(hold.body()).get("token").asString();
		HttpResponse<String> sent = client().post("/api/public/requests", """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"09:00","tickets":{"traveler":2},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","holdToken":"%s","website":"","startedAt":"%s"}"""
			.formatted(productId, BRAND, optionId, this.day, token, Instant.now().minusSeconds(60)));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		String reference = JSON.readTree(sent.body()).get("reference").asString();
		assertThat(this.jdbc.queryForObject("SELECT start_time FROM bookings WHERE reference = ?", String.class,
				reference)).isNull();

		// The staff email: no empty or "null" time.
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		MailMessage staff = this.mails.to("owner@example.com").get(0);
		assertThat(staff.html()).contains("Any time").doesNotContain("null", "--:--", "Time slot");
		assertThat(staff.text()).doesNotContain("null");

		// A staff booking in the hub: no time field needed.
		HttpResponse<String> staffBooking = owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","people":{"traveler":1},
				 "customer":{"fullName":"Paul Martin","phone":"+33 6 98 76 54 32"}}""".formatted(productId, optionId,
				this.day));
		assertThat(staffBooking.statusCode()).as(staffBooking.body()).isEqualTo(201);
		assertThat(JSON.readTree(staffBooking.body()).get("startTime").isNull()).isTrue();

		// The calendar shows both on that day.
		JsonNode calendar = JSON.readTree(owner.get("/api/calendar?from=" + this.day + "&to=" + this.day).body());
		assertThat(calendar.get("days").get(0).get("bookingCount").asInt()).isEqualTo(2);
	}

}
