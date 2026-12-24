package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Form settings › booking time slots used by the products (owner, 2026-12-24). */
class TimeSlotsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private UUID category;

	@BeforeEach
	void setUp() {
		clean();
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test slots', 99, true, NULL, 'booking', now(), now())""", this.category);
		user("owner@example.com", Role.OWNER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test slots'");
		slots("08:00", "20:00", 15);
		// The tests save other settings too: put the default ticket limit back for the next classes.
		this.jdbc.update("UPDATE form_settings SET settings = jsonb_set(settings, '{tickets}', coalesce(settings -> "
				+ "'tickets', '{}'::jsonb) || '{\"maxPerBooking\":15,\"infantsCountTowardMax\":true}'::jsonb) WHERE id = 1");
	}

	/** Sets the slots without the API (as if saved before the rule). */
	private void slots(String first, String last, int step) {
		// A version 1 row is read as the defaults: write version 3 with these dates.
		this.jdbc.update("UPDATE form_settings SET settings = jsonb_set(settings || '{\"version\":3}'::jsonb, '{dates}', "
				+ "coalesce(settings -> 'dates', '{}'::jsonb) || jsonb_build_object('firstSlot', ?::text, 'lastSlot', ?::text, "
				+ "'slotStepMinutes', ?::int)) WHERE id = 1", first, last, step);
	}

	private String product(String optionId, String schedule) {
		return """
				{"name":"Slots tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{%s"name":"Morning","tier":"CLASSIC","privacy":"shared","schedule":%s,
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}],"faqs":[]}"""
			.formatted(this.category, (optionId != null) ? "\"id\":\"" + optionId + "\"," : "", schedule);
	}

	private static String fixed(String... times) {
		return "{\"weekdays\":[\"mon\",\"tue\",\"wed\",\"thu\",\"fri\",\"sat\",\"sun\"],\"mode\":\"fixed\",\"times\":[\""
				+ String.join("\",\"", times) + "\"]}";
	}

	private static String window(String mode, String from, String to, Integer every) {
		return "{\"weekdays\":[\"mon\"],\"mode\":\"" + mode + "\",\"windows\":[{\"from\":\"" + from + "\",\"to\":\"" + to
				+ "\"}]" + ((every != null) ? ",\"everyMinutes\":" + every : "") + "}";
	}

	private static String settings(String first, String last, int step, int maxPerBooking) {
		return """
				{"version":3,"dates":{"minNoticeHours":24,"maxMonthsAhead":6,"firstSlot":"%s","lastSlot":"%s",
				 "slotStepMinutes":%d},"tickets":{"maxPerBooking":%d,"infantsCountTowardMax":true},
				 "contact":{"languages":["en","fr"],"allowPasteConfirmEmail":true},"help":{"whatsappNumber":null}}"""
			.formatted(first, last, step, maxPerBooking).replace("\n", "");
	}

	@Test
	void newStartTimesMustFitTheSlots() throws Exception {
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> late = owner.post("/api/products", product(null, fixed("09:00", "21:10")));
		assertThat(late.statusCode()).isEqualTo(400);
		assertThat(late.body()).contains("invalid_product",
				"options[0].startTimes: 21:10 is outside the booking time slots 08:00–20:00 every 15 min");
		HttpResponse<String> offGrid = owner.post("/api/products", product(null, fixed("08:10", "07:45")));
		assertThat(offGrid.body()).contains("options[0].startTimes: 07:45, 08:10 are outside");
		HttpResponse<String> open = owner.post("/api/products", product(null, window("open", "07:00", "12:00", null)));
		assertThat(open.body()).contains("options[0].schedule.windows: 07:00 is outside the booking time slots 08:00–20:00");
		// A repeating window makes 09:00 and 09:45: on the grid.
		assertThat(owner.post("/api/products", product(null, window("repeating", "09:00", "10:00", 45))).statusCode())
			.isEqualTo(201);
		assertThat(owner.post("/api/products", product(null, fixed("08:00", "20:00"))).statusCode()).isEqualTo(201);
		// Whole day = 00:00 to 23:45.
		slots("00:00", "23:45", 15);
		assertThat(owner.post("/api/products", product(null, fixed("00:00", "23:45"))).statusCode()).isEqualTo(201);
		// The product editor reads the slots here.
		JsonNode options = JSON.readTree(owner.get("/api/products/options").body());
		assertThat(options.get("timeSlots").toString())
			.isEqualTo("{\"firstSlot\":\"00:00\",\"lastSlot\":\"23:45\",\"slotStepMinutes\":15}");
	}

	@Test
	void timesAProductAlreadyHadAreKept() throws Exception {
		Client owner = loggedIn("owner@example.com");
		slots("08:00", "23:00", 15);
		HttpResponse<String> made = owner.post("/api/products", product(null, fixed("09:00", "21:30")));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		JsonNode created = JSON.readTree(made.body());
		String id = created.get("id").asString();
		String optionId = created.get("options").get(0).get("id").asString();
		slots("08:00", "20:00", 15);
		// Saved again with its old 21:30 and a new 10:00: fine.
		HttpResponse<String> kept = owner.put("/api/products/" + id, product(optionId, fixed("09:00", "10:00", "21:30")));
		assertThat(kept.statusCode()).as(kept.body()).isEqualTo(200);
		// A new 21:45 is refused, the old 21:30 is not named.
		HttpResponse<String> added = owner.put("/api/products/" + id, product(optionId, fixed("09:00", "21:30", "21:45")));
		assertThat(added.statusCode()).isEqualTo(400);
		assertThat(added.body()).contains("options[0].startTimes: 21:45 is outside").doesNotContain("21:30 is");
		// A new option (no id) does not keep another option's times.
		assertThat(owner.put("/api/products/" + id, product(null, fixed("21:30"))).statusCode()).isEqualTo(400);
	}

	@Test
	void settingsThatLeaveOutUsedTimesAreRefused() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode created = JSON.readTree(owner.post("/api/products", product(null, fixed("09:00", "19:30"))).body());
		String id = created.get("id").asString();
		String optionId = created.get("options").get(0).get("id").asString();
		JsonNode open = JSON.readTree(owner.post("/api/products", product(null, window("open", "08:00", "12:00", null)))
			.body());
		// Off products count too.
		HttpResponse<String> off = owner.post("/api/products/" + id + "/deactivate", "{}");
		assertThat(off.statusCode()).as(off.body()).isEqualTo(200);

		HttpResponse<String> narrow = owner.put("/api/config/form-settings", settings("08:30", "19:00", 30, 15));
		assertThat(narrow.statusCode()).as(narrow.body()).isEqualTo(409);
		JsonNode body = JSON.readTree(narrow.body());
		assertThat(body.get("error").asString()).isEqualTo("time_slots_conflict");
		assertThat(body.get("conflicts").size()).isEqualTo(2);
		JsonNode first = body.get("conflicts").get(0);
		assertThat(first.get("productName").asString()).isEqualTo("Slots tour");
		JsonNode tour = null;
		for (JsonNode c : body.get("conflicts")) {
			if (c.get("productId").asString().equals(id)) {
				tour = c;
			}
		}
		assertThat(tour).isNotNull();
		assertThat(tour.get("optionId").asString()).isEqualTo(optionId);
		assertThat(tour.get("optionName").asString()).isEqualTo("Morning");
		assertThat(tour.get("times").toString()).isEqualTo("[\"19:30\"]");
		assertThat(body.get("conflicts").toString()).contains(open.get("id").asString(), "\"times\":[\"08:00\"]");
		// Nothing was saved.
		assertThat(JSON.readTree(owner.get("/api/config/form-settings").body()).get("dates").get("firstSlot").asString())
			.isEqualTo("08:00");
		// The step alone also counts (19:30 is not on an hourly grid from 08:00).
		assertThat(owner.put("/api/config/form-settings", settings("08:00", "20:00", 60, 15)).statusCode())
			.isEqualTo(409);
		// Same slots, other settings: saved.
		assertThat(owner.put("/api/config/form-settings", settings("08:00", "20:00", 15, 9)).statusCode()).isEqualTo(200);
		// A wider range: saved.
		assertThat(owner.put("/api/config/form-settings", settings("07:00", "21:00", 15, 9)).statusCode()).isEqualTo(200);
	}

}
