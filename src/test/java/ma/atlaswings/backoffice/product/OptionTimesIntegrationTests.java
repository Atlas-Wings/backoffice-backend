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

	private String formSettings;

	@BeforeEach
	void setUp() {
		this.formSettings = this.jdbc.queryForObject("SELECT settings::text FROM form_settings WHERE id = 1",
				String.class);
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
		if (this.formSettings != null) {
			this.jdbc.update("UPDATE form_settings SET settings = ?::jsonb WHERE id = 1", this.formSettings);
		}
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

	private static String repeating(String windows) {
		return "{\"weekdays\":" + DAYS + ",\"mode\":\"repeating\",\"everyMinutes\":30,\"windows\":" + windows + "}";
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

		// Equal times, overlaps around midnight (also with the next open day, also repeating), an unknown mode.
		HttpResponse<String> bad = owner.post("/api/products", product(
				option("Same", open("[{\"from\":\"10:00\",\"to\":\"10:00\"}]")),
				option("Overlap", open("[{\"from\":\"18:00\",\"to\":\"03:00\"},{\"from\":\"01:00\",\"to\":\"05:00\"}]")),
				option("Next day", open("[{\"from\":\"02:00\",\"to\":\"04:00\"},{\"from\":\"18:00\",\"to\":\"03:00\"}]")),
				option("Repeating", repeating("[{\"from\":\"18:00\",\"to\":\"03:00\"},{\"from\":\"02:00\",\"to\":\"04:00\"}]")),
				option("Unknown", "{\"weekdays\":" + DAYS + ",\"mode\":\"later\"}")));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("options[0].schedule.windows[0]: use two different times",
				"options[1].schedule.windows: they overlap", "options[2].schedule.windows: they overlap",
				"options[3].schedule.windows: they overlap",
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
		JsonNode made2 = JSON.readTree(staffBooking.body());
		assertThat(made2.get("startTime").isNull()).isTrue();
		// The mode is kept on the booking, so "No time" is told apart from open hours.
		assertThat(made2.get("scheduleMode").asString()).isEqualTo("none");
		assertThat(made2.get("scheduleWindows").isNull()).isTrue();
		assertThat(made2.get("cardText").asString()).doesNotContain("null");

		// The calendar shows both on that day, with the mode.
		JsonNode calendar = JSON.readTree(owner.get("/api/calendar?from=" + this.day + "&to=" + this.day).body());
		assertThat(calendar.get("days").get(0).get("bookingCount").asInt()).isEqualTo(2);
		assertThat(calendar.get("days").get(0).get("bookings").get(0).get("scheduleMode").asString()).isEqualTo("none");
		assertThat(JSON.readTree(owner.get("/api/bookings").body()).get("items").get(0).get("scheduleMode").asString())
			.isEqualTo("none");
	}

	@Test
	void repeatingStartsAfterMidnightBelongToTheEvening() throws Exception {
		Client owner = loggedIn("owner@example.com");
		// Form settings › Time slots must allow night starts (00:00–23:45); 01:00 outside the range is refused as usual.
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings, '{dates}', coalesce(settings -> 'dates', '{}'::jsonb)
				  || '{"firstSlot": "00:00", "lastSlot": "23:45"}', true) WHERE id = 1""");
		HttpResponse<String> made = owner.post("/api/products", product(option("Day and night",
				repeating("[{\"from\":\"09:00\",\"to\":\"12:00\"},{\"from\":\"18:00\",\"to\":\"03:00\"}]"))));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String productId = p.get("id").asString();
		JsonNode option = p.get("options").get(0);
		String optionId = option.get("id").asString();
		// In the order of the day: the starts after midnight come last.
		List<String> times = new java.util.ArrayList<>();
		option.get("startTimes").forEach((t) -> times.add(t.asString()));
		assertThat(times).startsWith("09:00", "09:30")
			.endsWith("23:30", "00:00", "00:30", "01:00", "01:30", "02:00", "02:30", "03:00")
			.contains("12:00", "18:00");
		// The window that holds the start decides: 01:00 = next day, 09:30 = the same day.
		JsonNode publicOption = JSON.readTree(client().get("/api/public/form?brand=" + BRAND + "&product=" + productId)
			.body()).get("product").get("options").get(0);
		List<String> nextDay = new java.util.ArrayList<>();
		publicOption.get("nextDayTimes").forEach((t) -> nextDay.add(t.asString()));
		assertThat(nextDay).containsExactly("00:00", "00:30", "01:00", "01:30", "02:00", "02:30", "03:00");

		// A request at 01:00 is booked on the evening's day with the flag; 18:00 and 09:30 are not.
		String late = send(productId, optionId, "01:00", "emma@example.com");
		String evening = send(productId, optionId, "18:00", "paul@example.com");
		String morning = send(productId, optionId, "09:30", "ines@example.com");
		assertThat(this.jdbc.queryForList("SELECT reference || ' ' || trip_date || ' ' || starts_next_day FROM bookings "
				+ "WHERE reference IN (?, ?, ?) ORDER BY start_time", String.class, late, evening, morning))
			.containsExactly(late + " " + this.day + " true", morning + " " + this.day + " false",
					evening + " " + this.day + " false");
		String lateId = this.jdbc.queryForObject("SELECT id::text FROM bookings WHERE reference = ?", String.class, late);
		JsonNode booking = JSON.readTree(owner.get("/api/bookings/" + lateId).body());
		assertThat(booking.get("startsNextDay").asBoolean()).isTrue();
		assertThat(booking.get("startTime").asString()).isEqualTo("01:00");
		assertThat(booking.get("cardText").asString()).contains("01:00 (next day)");
		// Sorted by the real moment: 09:30, 18:00, then 01:00 (next day).
		JsonNode list = JSON.readTree(owner.get("/api/bookings?sort=tripDate").body()).get("items");
		List<String> order = new java.util.ArrayList<>();
		list.forEach((b) -> order.add(b.get("reference").asString()));
		assertThat(order).containsSubsequence(morning, evening, late);
		assertThat(list.get(order.indexOf(late)).get("startsNextDay").asBoolean()).isTrue();
		// The staff email says it.
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		assertThat(this.mails.to("owner@example.com").stream().map(MailMessage::html).filter((h) -> h.contains(late))
			.findFirst().orElseThrow()).contains("01:00 (next day)");

		// The schedule edited later: the old booking keeps its flag.
		HttpResponse<String> edited = owner.put("/api/products/" + productId, product(option("Day and night",
				repeating("[{\"from\":\"00:30\",\"to\":\"03:00\"}]")).replace("{\"name\":\"Day and night\"",
						"{\"id\":\"" + optionId + "\",\"name\":\"Day and night\"")));
		assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
		assertThat(this.jdbc.queryForObject("SELECT starts_next_day FROM bookings WHERE reference = ?", Boolean.class,
				late)).isTrue();
	}

	@Test
	void theRealMomentOfANextDayStart() {
		// A time slot that ends at midnight is not "(next day)"; one that ends after it is.
		assertThat(ma.atlaswings.backoffice.booking.BookingResponse.window(new ProductRequest.TimeWindow("18:00", "00:00")))
			.isEqualTo("18:00–00:00");
		assertThat(ma.atlaswings.backoffice.booking.BookingResponse.window(new ProductRequest.TimeWindow("18:00", "03:00")))
			.isEqualTo("18:00–03:00 (next day)");
		LocalDate friday = LocalDate.of(2027, 1, 8);
		assertThat(OptionDefaults.start(friday, "01:00", true)).isEqualTo(friday.plusDays(1).atTime(1, 0));
		assertThat(OptionDefaults.start(friday, "18:00", false)).isEqualTo(friday.atTime(18, 0));
	}

	private String send(String productId, String optionId, String time, String email) throws Exception {
		HttpResponse<String> sent = client().header("X-Forwarded-For", "10.7." + time.substring(0, 2) + ".1")
			.post("/api/public/requests", """
					{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","time":"%s","tickets":{"traveler":1},
					 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"%s",
					 "language":"en","website":"","startedAt":"%s"}"""
				.formatted(productId, BRAND, optionId, this.day, time, email, Instant.now().minusSeconds(60)));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		return JSON.readTree(sent.body()).get("reference").asString();
	}

	@Test
	void anOpenBookingKeepsItsHoursAsBooked() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> made = owner.post("/api/products", product(option("Night",
				open("[{\"from\":\"18:00\",\"to\":\"03:00\"}]"))));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String productId = p.get("id").asString();
		String optionId = p.get("options").get(0).get("id").asString();
		HttpResponse<String> staff = owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","people":{"traveler":1},
				 "customer":{"fullName":"Paul Martin","phone":"+33 6 98 76 54 32"}}""".formatted(productId, optionId,
				this.day));
		assertThat(staff.statusCode()).as(staff.body()).isEqualTo(201);
		String id = JSON.readTree(staff.body()).get("id").asString();
		// The hours are edited later: the booking keeps those it was made with.
		HttpResponse<String> edited = owner.put("/api/products/" + productId, product(option("Night",
				open("[{\"from\":\"10:00\",\"to\":\"14:00\"}]")).replace("{\"name\":\"Night\"",
						"{\"id\":\"" + optionId + "\",\"name\":\"Night\"")));
		assertThat(edited.statusCode()).as(edited.body()).isEqualTo(200);
		JsonNode booking = JSON.readTree(owner.get("/api/bookings/" + id).body());
		assertThat(booking.get("scheduleMode").asString()).isEqualTo("open");
		assertThat(booking.get("scheduleWindows").toString()).isEqualTo("[{\"from\":\"18:00\",\"to\":\"03:00\"}]");
		assertThat(booking.get("cardText").asString()).contains("Time slot: 18:00–03:00 (next day)");
	}

	@Test
	void freeCancellationCountsFromTheTimeSlotStart() throws Exception {
		LocalDate trip = LocalDate.of(2027, 1, 3);
		List<ProductRequest.TimeWindow> slot = List.of(new ProductRequest.TimeWindow("18:00", "03:00"));
		// A time slot: its first window's start; "No time" and old bookings: 00:00; a next-day start: the next day.
		assertThat(ma.atlaswings.backoffice.booking.BookingResponse.tripStart(trip, null, false, "open", slot))
			.isEqualTo(trip.atTime(18, 0));
		assertThat(ma.atlaswings.backoffice.booking.BookingResponse.tripStart(trip, null, false, "none", null))
			.isEqualTo(trip.atStartOfDay());
		assertThat(ma.atlaswings.backoffice.booking.BookingResponse.tripStart(trip, null, false, null, null))
			.isEqualTo(trip.atStartOfDay());
		assertThat(ma.atlaswings.backoffice.booking.BookingResponse.tripStart(trip, "01:00", true, "repeating", null))
			.isEqualTo(trip.plusDays(1).atTime(1, 0));

		// The email says what the booking form says: 24 h before 18:00.
		Client owner = loggedIn("owner@example.com");
		String body = product(option("Night", open("[{\"from\":\"18:00\",\"to\":\"03:00\"}]")));
		HttpResponse<String> made = owner.post("/api/products",
				body.substring(0, body.lastIndexOf('}')) + ",\"freeCancellationHours\":24}");
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		HttpResponse<String> sent = client().post("/api/public/requests", """
				{"productRef":"%s","brandId":"%s","optionId":"%s","date":"%s","tickets":{"traveler":1},
				 "fullName":"Emma Laurent","phone":{"country":"FR","e164":"+33612345678"},"email":"emma@example.com",
				 "language":"en","website":"","startedAt":"%s"}"""
			.formatted(p.get("id").asString(), BRAND, p.get("options").get(0).get("id").asString(), this.day,
					Instant.now().minusSeconds(60)));
		assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
		assertThat(this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10))).isTrue();
		String until = this.day.minusDays(1).atTime(18, 0)
			.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", java.util.Locale.UK));
		assertThat(this.mails.to("owner@example.com").get(0).html()).contains(until)
			.doesNotContain(this.day.minusDays(1).atStartOfDay()
				.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", java.util.Locale.UK)));
	}

	@Test
	void insideADayNoTimeComesFirstThenTimeSlotsThenTimesThenNextDay() throws Exception {
		Client owner = loggedIn("owner@example.com");
		this.jdbc.update("""
				UPDATE form_settings SET settings = jsonb_set(settings, '{dates}', coalesce(settings -> 'dates', '{}'::jsonb)
				  || '{"firstSlot": "00:00", "lastSlot": "23:45"}', true) WHERE id = 1""");
		HttpResponse<String> made = owner.post("/api/products", product(
				option("Fixed", "{\"weekdays\":" + DAYS + ",\"mode\":\"fixed\",\"times\":[\"09:00\"]}"),
				option("Night", repeating("[{\"from\":\"18:00\",\"to\":\"03:00\"}]")),
				option("Slot", open("[{\"from\":\"18:00\",\"to\":\"03:00\"}]")),
				option("Any time", "{\"weekdays\":" + DAYS + ",\"mode\":\"none\"}")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode p = JSON.readTree(made.body());
		String productId = p.get("id").asString();
		java.util.Map<String, String> ids = new java.util.LinkedHashMap<>();
		// Made in a mixed order: 09:00, 01:00 (next day), no time, time slot, 09:00.
		for (String[] b : new String[][] { { "Fixed", "\"09:00\"" }, { "Night", "\"01:00\"" }, { "Any time", "null" },
				{ "Slot", "null" }, { "Fixed", "\"09:00\"" } }) {
			String optionId = null;
			for (JsonNode o : p.get("options")) {
				if (o.get("name").asString().equals(b[0])) {
					optionId = o.get("id").asString();
				}
			}
			HttpResponse<String> sent = owner.post("/api/bookings", """
					{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":%s,"people":{"traveler":1},
					 "customer":{"fullName":"Paul Martin","phone":"+33 6 98 76 54 32"}}""".formatted(productId, optionId,
					this.day, b[1]));
			assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
			ids.put(JSON.readTree(sent.body()).get("id").asString(), b[0] + " " + b[1]);
		}
		List<String> asc = new java.util.ArrayList<>();
		JSON.readTree(owner.get("/api/bookings?sort=tripDate").body()).get("items")
			.forEach((b) -> asc.add(ids.get(b.get("id").asString())));
		assertThat(asc).containsExactly("Any time null", "Slot null", "Fixed \"09:00\"", "Fixed \"09:00\"",
				"Night \"01:00\"");
		List<String> desc = new java.util.ArrayList<>();
		JSON.readTree(owner.get("/api/bookings?sort=-tripDate").body()).get("items")
			.forEach((b) -> desc.add(ids.get(b.get("id").asString())));
		List<String> reversed = new java.util.ArrayList<>(asc);
		java.util.Collections.reverse(reversed);
		assertThat(desc.subList(1, 3)).containsExactly("Fixed \"09:00\"", "Fixed \"09:00\"");
		assertThat(desc.get(0)).isEqualTo(reversed.get(0));
		assertThat(desc.subList(3, 5)).isEqualTo(reversed.subList(3, 5));
		// The calendar day uses the same order.
		List<String> day = new java.util.ArrayList<>();
		JSON.readTree(owner.get("/api/calendar?from=" + this.day + "&to=" + this.day).body()).get("days").get(0)
			.get("bookings").forEach((b) -> day.add(ids.get(b.get("id").asString())));
		assertThat(day).isEqualTo(asc);
	}

}
