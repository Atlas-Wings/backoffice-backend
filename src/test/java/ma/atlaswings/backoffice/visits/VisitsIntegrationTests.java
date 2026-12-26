package ma.atlaswings.backoffice.visits;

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

/** Brand website visits and the channel stats (design/channels/visits-contract.md). */
class VisitsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testvisit";

	@Autowired
	private VisitController controller;

	@Autowired
	private VisitService service;

	private UUID brandId;

	@BeforeEach
	void setUp() {
		clean();
		this.controller.clearLimits();
		this.brandId = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'DayTrip', 'https://daytrip.test', true, now(), now())""", this.brandId, BRAND);
		this.jdbc.update("""
				INSERT INTO channels (id, name, code, active, built_in, created_at, updated_at)
				VALUES (gen_random_uuid(), 'Facebook', 'facebook', true, false, now(), now())""");
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM channel_visits_daily");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test visits'");
		this.jdbc.update("DELETE FROM channels WHERE code IN ('facebook', 'fb')");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	private int visits(String code) {
		Integer n = this.jdbc.queryForObject("""
				SELECT coalesce(sum(v.visits), 0) FROM channel_visits_daily v JOIN channels c ON c.id = v.channel_id
				WHERE c.code = ? AND v.brand_id = ?""", Integer.class, code, this.brandId);
		return (n != null) ? n : 0;
	}

	private HttpResponse<String> visit(String body) throws Exception {
		return client().post("/api/public/visits", body);
	}

	@Test
	void eachVisitCountsForItsChannel() throws Exception {
		// A known code; an unknown one = Direct; a search engine = SEO; a social host mapped to an active channel.
		assertThat(visit("{\"brand\":\"" + BRAND + "\",\"channel\":\"facebook\",\"landingPath\":\"/en\"}").statusCode())
			.isEqualTo(204);
		assertThat(visit("{\"brand\":\"" + BRAND + "\",\"channel\":\"fb-ads-old\"}").statusCode()).isEqualTo(204);
		visit("{\"brand\":\"" + BRAND + "\",\"referrerHost\":\"www.google.co.ma\"}");
		assertThat(visits("facebook")).isEqualTo(1);
		assertThat(visits("direct")).isEqualTo(1);
		assertThat(visits("seo")).isEqualTo(1);
		// The same IP and browser again (hotel guests share one): counted every time (the site sends one per session).
		visit("{\"brand\":\"" + BRAND + "\",\"referrerHost\":\"m.facebook.com\"}");
		visit("{\"brand\":\"" + BRAND + "\",\"referrerHost\":\"daytrip.test\"}");
		assertThat(visits("facebook")).isEqualTo(2);
		assertThat(visits("direct")).isEqualTo(2);
		// No personal data stored: only counts (one row per channel, brand and day).
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM channel_visits_daily", Integer.class)).isEqualTo(3);
		// Bots are not counted.
		assertThat(this.service.count(new VisitService.Visit(BRAND, null, null, "/"), "bot", "Googlebot/2.1")).isNull();
		// A social host takes the first ACTIVE usual code: live Facebook is "fb".
		this.jdbc.update("UPDATE channels SET active = false WHERE code = 'facebook'");
		this.jdbc.update("""
				INSERT INTO channels (id, name, code, active, built_in, created_at, updated_at)
				VALUES (gen_random_uuid(), 'Facebook ads', 'fb', true, false, now(), now())""");
		assertThat(this.service.count(new VisitService.Visit(BRAND, null, "l.facebook.com", "/"), "other", "Mozilla/5.0"))
			.isEqualTo("fb");
		assertThat(this.service.count(new VisitService.Visit(BRAND, null, "instagram.com", "/"), "other", "Mozilla/5.0"))
			.isEqualTo("direct");
		// The day is Casablanca's.
		assertThat(this.jdbc.queryForObject("SELECT DISTINCT day FROM channel_visits_daily", LocalDate.class))
			.isEqualTo(LocalDate.now(ZoneId.of("Africa/Casablanca")));

		// The brand is checked.
		assertThat(visit("{}").body()).contains("brand_required");
		assertThat(visit("{\"brand\":\"brand_nope\"}").statusCode()).isEqualTo(404);
		this.jdbc.update("UPDATE brands SET active = false WHERE id = ?", this.brandId);
		assertThat(visit("{\"brand\":\"" + BRAND + "\"}").statusCode()).isEqualTo(410);
	}

	@Test
	void anUntaggedReferralBookingGetsTheVisitChannel() {
		this.jdbc.update("UPDATE channels SET active = false WHERE code = 'facebook'");
		this.jdbc.update("""
				INSERT INTO channels (id, name, code, active, built_in, created_at, updated_at)
				VALUES (gen_random_uuid(), 'Facebook ads', 'fb', true, false, now(), now())""");
		java.util.function.Function<String, String> code = (id) -> (id == null) ? null
				: this.jdbc.queryForObject("SELECT code FROM channels WHERE id = ?::uuid", String.class, id);
		java.util.function.Function<java.util.Map<String, String>, String> of = (tracking) -> {
			UUID id = this.service.bookingChannel(tracking);
			return code.apply((id != null) ? id.toString() : null);
		};
		// The website passes utm_source=<referrer host>&utm_medium=referral for an untagged visit.
		assertThat(of.apply(java.util.Map.of("utm_source", "www.google.com", "utm_medium", "referral"))).isEqualTo("seo");
		assertThat(of.apply(java.util.Map.of("utm_source", "l.facebook.com", "utm_medium", "Referral"))).isEqualTo("fb");
		assertThat(of.apply(java.util.Map.of("utm_source", "blog.example.org", "utm_medium", "referral")))
			.isEqualTo("direct");
		// An active code wins; without referral an unknown code is Direct; aw_ch is never read as a host.
		assertThat(of.apply(java.util.Map.of("utm_source", "FB", "utm_medium", "cpc"))).isEqualTo("fb");
		assertThat(of.apply(java.util.Map.of("utm_source", "www.google.com"))).isEqualTo("direct");
		assertThat(of.apply(java.util.Map.of("aw_ch", "www.google.com", "utm_medium", "referral"))).isEqualTo("direct");
		assertThat(of.apply(java.util.Map.of())).isEqualTo("direct");
	}

	@Test
	void theStatsShowVisitsRequestsAndBookingsPerChannel() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		visit("{\"brand\":\"" + BRAND + "\",\"channel\":\"facebook\"}");
		// A form request from Facebook that became a booking (made here, then marked as a form request).
		UUID category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test visits', 99, true, NULL, 'booking', now(), now())""", category);
		JsonNode product = JSON.readTree(owner.post("/api/products", """
				{"name":"Visits tour","categoryId":"%s","peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","privacy":"shared","startTimes":["09:00"],"people":{"mode":"travelers"},
				   "prices":[{"peopleType":"traveler","price":20}],"capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}],
				 "faqs":[]}""".formatted(category)).body());
		String day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(5).toString();
		HttpResponse<String> made = owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":2},
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(product.get("id").asString(),
				product.get("options").get(0).get("id").asString(), day));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		String booking = JSON.readTree(made.body()).get("id").asString();
		this.jdbc.update("""
				UPDATE bookings SET source = 'FORM', brand_id = ?, status = 'CONFIRMED',
				  channel_id = (SELECT id FROM channels WHERE code = 'facebook') WHERE id = ?::uuid""", this.brandId, booking);

		String today = LocalDate.now(ZoneId.of("Africa/Casablanca")).toString();
		JsonNode stats = JSON.readTree(owner.get("/api/config/channels/stats?from=" + today + "&to=" + today
				+ "&brandId=" + this.brandId).body());
		JsonNode facebook = null;
		for (JsonNode line : stats.get("channels")) {
			if (line.get("code").asString().equals("facebook")) {
				facebook = line;
			}
		}
		assertThat(facebook).isNotNull();
		assertThat(facebook.get("visits").asLong()).isEqualTo(1);
		assertThat(facebook.get("requests").asLong()).isEqualTo(1);
		assertThat(facebook.get("bookings").asLong()).isEqualTo(1);
		// A cancelled one stays a request but is no longer a booking.
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE id = ?::uuid", booking);
		JsonNode after = JSON.readTree(owner.get("/api/config/channels/stats?from=" + today + "&to=" + today).body());
		for (JsonNode line : after.get("channels")) {
			if (line.get("code").asString().equals("facebook")) {
				assertThat(line.get("requests").asLong()).isEqualTo(1);
				assertThat(line.get("bookings").asLong()).isZero();
			}
		}
	}

}
