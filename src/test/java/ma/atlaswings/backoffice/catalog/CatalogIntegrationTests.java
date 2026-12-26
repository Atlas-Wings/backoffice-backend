package ma.atlaswings.backoffice.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The public catalog of a brand website (design/website-catalog/contract.md). */
class CatalogIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String BRAND = "brand_testcat01";

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 1 };

	@Autowired
	private CatalogController controller;

	@Autowired
	private ma.atlaswings.backoffice.publicform.PublicFormController formController;

	private UUID category;

	private String productId;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.controller.clearLimits();
		this.formController.clearLimits();
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Catalog trips', 1, true, NULL, 'booking', now(), now())""", this.category);
		this.jdbc.update("""
				INSERT INTO brands (id, public_id, name, website_url, active, created_at, updated_at)
				VALUES (?, ?, 'DayTrip', 'https://daytrip.test', true, now(), now())""", UUID.randomUUID(), BRAND);
		user("owner@example.com", Role.OWNER);
		Client owner = loggedIn("owner@example.com");
		HttpResponse<String> made = owner.post("/api/products", """
				{"name":"Ouzoud Waterfalls","categoryId":"%s","slug":"ouzoud-waterfalls",
				 "overview":"A day at the falls.\\n\\nSwim and see the monkeys.",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Shared","privacy":"shared","startTimes":["08:00"],"durationMinutes":600,
				   "ribbon":"Most popular","people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":35}],
				   "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}},
				  {"name":"Private","privacy":"private","startTimes":["08:00"],"durationMinutes":540,
				   "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":80}],
				   "capacity":{"minPeople":1,"maxPeople":6,"seatsPerDay":10}}],
				 "faqs":[{"question":"Can we swim?","answer":"Yes, in summer."}]}""".formatted(this.category));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		this.productId = JSON.readTree(made.body()).get("id").asString();
		assertThat(owner.postFile("/api/products/" + this.productId + "/images", "a.png", PNG).statusCode())
			.isEqualTo(201);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Catalog trips'");
		this.jdbc.update("DELETE FROM brands WHERE public_id = ?", BRAND);
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	@Test
	void aBrandSiteReadsThePublishedCatalog() throws Exception {
		Client site = client();
		HttpResponse<String> first = site.get("/api/public/catalog?brand=" + BRAND);
		JsonNode c = ok(first);
		assertThat(c.get("brand").get("publicId").asString()).isEqualTo(BRAND);
		assertThat(c.get("brand").get("companyName").asString()).isEqualTo("Atlas Wings");
		assertThat(c.get("currency").asString()).isEqualTo("EUR");
		JsonNode trip = c.get("dayTrips").get(0);
		assertThat(c.get("dayTrips").size()).isEqualTo(1);
		assertThat(trip.get("slug").asString()).isEqualTo("ouzoud-waterfalls");
		assertThat(trip.get("hub").asString()).isEqualTo("catalog-trips");
		assertThat(trip.get("priceFrom").decimalValue()).isEqualByComparingTo("35");
		assertThat(trip.get("priceUnit").asString()).isEqualTo("person");
		assertThat(trip.get("durationMinutes").asInt()).isEqualTo(540);
		assertThat(trip.get("groupType").asString()).isEqualTo("both");
		assertThat(trip.get("badge").asString()).isEqualTo("Most popular");
		assertThat(trip.get("rating").isNull()).isTrue();
		assertThat(trip.get("bookingUrl").asString())
			.isEqualTo("https://book.atlaswings.ma/?p=ouzoud-waterfalls&aw_brand=" + BRAND);
		String coverUrl = trip.get("cover").get("url").asString();
		assertThat(coverUrl).contains("/api/public/catalog/images/");
		assertThat(c.get("transfers").size()).isZero();
		assertThat(trip.get("featured").asBoolean()).isFalse();
		// Cached, with an ETag; the same ETag gets 304.
		assertThat(first.headers().firstValue("Cache-Control").orElse("")).contains("s-maxage=300", "public");
		String etag = first.headers().firstValue("ETag").orElseThrow();
		assertThat(client().header("If-None-Match", etag).get("/api/public/catalog?brand=" + BRAND).statusCode())
			.isEqualTo(304);

		// "Featured" (v1): a label named Featured. A destination gets its products' covers.
		UUID label = UUID.randomUUID();
		UUID place = UUID.randomUUID();
		this.jdbc.update("INSERT INTO labels (id, name, colour, active, created_at, updated_at) "
				+ "VALUES (?, 'Featured', 'gray', true, now(), now())", label);
		this.jdbc.update("INSERT INTO product_labels (product_id, label_id) VALUES (?::uuid, ?)", this.productId, label);
		this.jdbc.update("INSERT INTO destinations (id, name, colour, active, created_at, updated_at) "
				+ "VALUES (?, 'Ouzoud', 'gray', true, now(), now())", place);
		this.jdbc.update("INSERT INTO product_destinations (product_id, destination_id) VALUES (?::uuid, ?)",
				this.productId, place);
		JsonNode tagged = ok(client().get("/api/public/catalog?brand=" + BRAND));
		assertThat(tagged.get("dayTrips").get(0).get("featured").asBoolean()).isTrue();
		assertThat(tagged.get("dayTrips").get(0).get("tags").toString()).contains("\"slug\":\"featured\"",
				"\"slug\":\"ouzoud\"");
		assertThat(tagged.get("destinations").get(0).get("productSlugs").get(0).asString()).isEqualTo("ouzoud-waterfalls");
		assertThat(tagged.get("destinations").get(0).get("photos").size()).isEqualTo(1);
		this.jdbc.update("DELETE FROM product_labels WHERE label_id = ?", label);
		this.jdbc.update("DELETE FROM labels WHERE id = ?", label);
		this.jdbc.update("DELETE FROM product_destinations WHERE destination_id = ?", place);
		this.jdbc.update("DELETE FROM destinations WHERE id = ?", place);

		// The product page.
		JsonNode page = ok(site.get("/api/public/catalog/products/ouzoud-waterfalls?brand=" + BRAND));
		assertThat(page.get("card").get("slug").asString()).isEqualTo("ouzoud-waterfalls");
		assertThat(page.get("overview").size()).isEqualTo(2);
		assertThat(page.get("faq").get(0).get("question").asString()).isEqualTo("Can we swim?");
		assertThat(page.get("options").size()).isEqualTo(2);
		assertThat(page.get("seo").get("title").asString()).isEqualTo("Ouzoud Waterfalls");

		// The photo.
		String imagePath = coverUrl.substring(coverUrl.indexOf("/api/"));
		HttpResponse<String> image = site.get(imagePath);
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.headers().firstValue("Content-Type").orElse("")).isEqualTo("image/png");

		// The booking form takes the slug too (the catalog's links).
		assertThat(site.get("/api/public/form?brand=" + BRAND + "&product=ouzoud-waterfalls").statusCode())
			.isEqualTo(200);

		// A product turned off: gone from the catalog, its page and photo.
		Client owner = loggedIn("owner@example.com");
		assertThat(owner.post("/api/products/" + this.productId + "/deactivate", "{}").statusCode()).isEqualTo(200);
		assertThat(ok(client().get("/api/public/catalog?brand=" + BRAND)).get("dayTrips").size()).isZero();
		assertThat(site.get("/api/public/catalog/products/ouzoud-waterfalls?brand=" + BRAND).statusCode())
			.isEqualTo(404);
		assertThat(site.get(imagePath).statusCode()).isEqualTo(404);
		assertThat(site.get("/api/public/catalog/transfers?brand=" + BRAND).statusCode()).isEqualTo(200);
	}

	@Test
	void theBrandIsChecked() throws Exception {
		Client site = client();
		assertThat(site.get("/api/public/catalog").body()).contains("brand_required");
		assertThat(site.get("/api/public/catalog?brand=brand_nope").statusCode()).isEqualTo(404);
		this.jdbc.update("UPDATE brands SET active = false WHERE public_id = ?", BRAND);
		HttpResponse<String> off = site.get("/api/public/catalog?brand=" + BRAND);
		assertThat(off.statusCode()).isEqualTo(410);
		assertThat(off.body()).contains("brand_inactive");
	}

}
