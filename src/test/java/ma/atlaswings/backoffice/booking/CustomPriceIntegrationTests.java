package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.publicform.PublicFormController;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Batch 20: a price agreed with the client (staff, bookings.edit). */
class CustomPriceIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testcustom";

	@Autowired
	private PublicFormController form;

	private UUID category;

	private LocalDate day;

	private ma.atlaswings.backoffice.user.User manager;

	@BeforeEach
	void setUp() {
		clean();
		this.form.clearLimits();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test custom', 96, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'Safe Tours', 'https://safe-tours.example', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		this.manager = user("manager@example.com", Role.MANAGER);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test custom'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	@Test
	void staffCanAgreeAPriceAndRemoveIt() throws Exception {
		Client owner = loggedIn("owner@example.com");
		JsonNode product = created(owner.post("/api/products", product("null")));
		String id = product.get("id").asString();
		String optionId = product.get("options").get(0).get("id").asString();

		// Bad values, each field-prefixed (2 x 20 = 40 computed).
		assertThat(owner.post("/api/bookings/quote", booking(id, optionId, "{\"total\":0}")).body())
			.contains("customPrice.total: more than 0, 2 decimals at most");
		assertThat(owner.post("/api/bookings/quote", booking(id, optionId, "{\"total\":30,\"deposit\":31}")).body())
			.contains("customPrice.deposit: 0 to 30.00");

		// Agreed 30 (computed 40): the total is 30, the history says who and from what.
		JsonNode made = created(owner.post("/api/bookings", booking(id, optionId, "{\"total\":30,\"deposit\":10}")));
		String bookingId = made.get("id").asString();
		JsonNode price = made.get("price");
		assertThat(price.get("total").decimalValue()).isEqualByComparingTo("30");
		assertThat(price.get("computedTotal").decimalValue()).isEqualByComparingTo("40");
		assertThat(price.get("customTotal").decimalValue()).isEqualByComparingTo("30");
		assertThat(price.get("customDeposit").decimalValue()).isEqualByComparingTo("10");
		assertThat(price.get("depositDue").decimalValue()).isEqualByComparingTo("10");
		JsonNode loaded = ok(owner.get("/api/bookings/" + bookingId));
		assertThat(loaded.get("price").get("customPriceSetBy").get("id").asString()).isNotBlank();
		assertThat(loaded.get("price").get("customPriceSetAt").isNull()).isFalse();
		assertThat(loaded.get("cardText").asString()).contains("Price agreed: 30.00 EUR (computed 40.00 EUR)");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'BOOKING_PRICE_SET' AND target_id::text = ?",
				Integer.class, bookingId)).isEqualTo(1);

		// An edit without it keeps it; 3 people now: computed 60, still 30.
		JsonNode kept = ok(owner.put("/api/bookings/" + bookingId, booking(id, optionId, null).replace(
				"\"traveler\":2", "\"traveler\":3")));
		assertThat(kept.get("price").get("total").decimalValue()).isEqualByComparingTo("30");
		assertThat(kept.get("price").get("computedTotal").decimalValue()).isEqualByComparingTo("60");

		// Removed: back to the computed total.
		JsonNode cleared = ok(owner.put("/api/bookings/" + bookingId, booking(id, optionId, "{\"total\":null}")));
		assertThat(cleared.get("price").get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(cleared.get("price").has("customTotal") && !cleared.get("price").get("customTotal").isNull())
			.isFalse();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'BOOKING_PRICE_CLEARED' AND target_id::text = ?",
				Integer.class, bookingId)).isEqualTo(1);

		// A manager with bookings.create only may add bookings, not with an agreed price.
		ok(owner.put("/api/users/" + this.manager.getId() + "/permissions",
				"{\"permissions\":[\"bookings.create\"]}"));
		Client manager = loggedIn("manager@example.com");
		HttpResponse<String> refused = manager.post("/api/bookings", booking(id, optionId, "{\"total\":30}"));
		assertThat(refused.statusCode()).as(refused.body()).isEqualTo(403);
		assertThat(manager.post("/api/bookings", booking(id, optionId, null)).statusCode()).isEqualTo(201);
	}

	private String booking(String productId, String optionId, String customPrice) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":2},
				 %s"customer":{"fullName":"Phone client","phone":"+33 6 12 34 56 78"}}"""
			.formatted(productId, optionId, this.day,
					(customPrice != null) ? "\"customPrice\":" + customPrice + "," : "");
	}

	private String product(String safety) {
		return """
				{"name":"Family tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"safety":%s,
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":20}}],"faqs":[]}"""
			.formatted(this.category, safety);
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
