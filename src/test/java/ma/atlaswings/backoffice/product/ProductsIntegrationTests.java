package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Module 3, Products: access, vehicle classes, create/edit, rules, list, images, delete, calendar. */
class ProductsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 1 };

	private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F' };

	private static final byte[] WEBP = { 'R', 'I', 'F', 'F', 30, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ' };

	private static final Path UPLOADS = Path.of("target/test-uploads");

	private String comfort;

	private String luxury;

	@BeforeEach
	void cleanProducts() {
		clean();
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name NOT IN ('Comfort', 'Luxury')");
		this.jdbc.update("""
				UPDATE vehicle_classes SET active = true, description = NULL, updated_by = NULL,
				       display_order = CASE name WHEN 'Comfort' THEN 1 ELSE 2 END""");
		this.comfort = this.jdbc.queryForObject("SELECT id::text FROM vehicle_classes WHERE name = 'Comfort'",
				String.class);
		this.luxury = this.jdbc.queryForObject("SELECT id::text FROM vehicle_classes WHERE name = 'Luxury'",
				String.class);
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
	}

	@Test
	void ownerAndManagerOnly() throws Exception {
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		String category = category("Tours", null);
		Client manager = loggedIn("manager@example.com");
		Client driver = loggedIn("driver@example.com");

		// A Manager creates and edits (PRD-01).
		JsonNode product = created(manager.post("/api/products", product("Ourika", category)));
		String id = product.get("id").asString();
		assertThat(ok(manager.put("/api/products/" + id, product("Ourika valley", category))).get("name").asString())
			.isEqualTo("Ourika valley");
		JsonNode options = ok(manager.get("/api/products/options"));
		assertThat(options.get("peopleTypes")).hasSize(3);
		assertThat(options.get("trustSignals")).hasSize(9);
		assertThat(options.get("trustSignals").get(0).get("code").asString()).isEqualTo("private_licensed");
		assertThat(options.get("trustSignals").get(0).get("label").asString()).isEqualTo("Private & Licensed");
		assertThat(options.get("trustSignals").get(0).get("description").asString())
			.isEqualTo("Atlas Wings licensed private tours, no shared vehicles.");
		assertThat(options.get("trustSignals").get(8).get("label").asString()).isEqualTo("Door-to-Door");
		assertThat(options.get("trustSignals").get(7).get("description").asString())
			.isEqualTo("Dedicated kosher programme \u2014 certified ingredients");
		assertThat(options.get("freeCancellationHours").toString()).isEqualTo("[24,48,72]");
		assertThat(options.get("currency").asString()).isEqualTo("EUR");

		// Fleet is refused, even by URL; no session: 401.
		for (String path : List.of("/api/products", "/api/products/options", "/api/products/" + id,
				"/api/products/" + id + "/calendar")) {
			assertThat(driver.get(path).statusCode()).as(path).isEqualTo(403);
			assertThat(client().get(path).statusCode()).as(path).isEqualTo(401);
		}
		assertThat(driver.post("/api/products", product("X", category)).statusCode()).isEqualTo(403);
		assertThat(driver.put("/api/products/" + id, product("X", category)).statusCode()).isEqualTo(403);
		assertThat(driver.delete("/api/products/" + id).statusCode()).isEqualTo(403);
		assertThat(driver.postFile("/api/products/" + id + "/images", "a.png", PNG).statusCode()).isEqualTo(403);
		// Vehicle classes are Configuration: OWNER only.
		assertThat(manager.get("/api/config/vehicle-classes").statusCode()).isEqualTo(403);
		assertThat(manager.post("/api/config/vehicle-classes", "{\"name\":\"Van\"}").statusCode()).isEqualTo(403);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM products", Integer.class)).isEqualTo(1);
	}

	@Test
	void vehicleClasses() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		JsonNode list = ok(client.get("/api/config/vehicle-classes"));
		assertThat(names(list)).containsExactly("Comfort", "Luxury");

		JsonNode van = created(client.post("/api/config/vehicle-classes",
				"{\"name\":\" Van \",\"description\":\"Up to 16 people\",\"capacity\":16}"));
		assertThat(van.get("name").asString()).isEqualTo("Van");
		assertThat(van.get("capacity").asInt()).isEqualTo(16);
		assertThat(van.get("displayOrder").asInt()).isEqualTo(3);
		assertThat(van.get("active").asBoolean()).isTrue();
		assertThat(van.get("updatedBy").get("id").asString()).isEqualTo(owner.getId().toString());
		String vanId = van.get("id").asString();

		assertError(client.post("/api/config/vehicle-classes", "{\"name\":\"comfort\",\"capacity\":4}"), 409,
				"vehicle_class_name_taken");
		assertError(client.post("/api/config/vehicle-classes", "{\"name\":\"V\"}"), 400, "validation_error");
		assertError(client.put("/api/config/vehicle-classes/" + vanId, "{\"name\":\"Luxury\"}"), 409,
				"vehicle_class_name_taken");
		JsonNode minivan = ok(client.put("/api/config/vehicle-classes/" + vanId, "{\"name\":\"Minivan\"}"));
		assertThat(minivan.get("description").isNull()).isTrue();
		// Capacity (batch 6): required on create; left out on edit = unchanged.
		assertThat(minivan.get("capacity").asInt()).isEqualTo(16);
		assertThat(client.post("/api/config/vehicle-classes", "{\"name\":\"Bus\"}").body())
			.contains("capacity: 1 to 60");
		assertThat(client.put("/api/config/vehicle-classes/" + vanId, "{\"name\":\"Minivan\",\"capacity\":61}")
			.body()).contains("capacity: 1 to 60");
		assertThat(names(ok(client.put("/api/config/vehicle-classes/order",
				"{\"ids\":[\"" + vanId + "\",\"" + this.comfort + "\",\"" + this.luxury + "\"]}"))))
			.containsExactly("Minivan", "Comfort", "Luxury");
		assertError(client.put("/api/config/vehicle-classes/order", "{\"ids\":[\"" + vanId + "\"]}"), 400,
				"invalid_order");
		assertThat(ok(client.post("/api/config/vehicle-classes/" + vanId + "/deactivate", null)).get("active")
			.asBoolean()).isFalse();
		assertError(client.get("/api/config/vehicle-classes/" + java.util.UUID.randomUUID()), 404,
				"vehicle_class_not_found");

		assertThat(ok(client.get("/api/config/vehicle-classes")).get(0).has("productCount")).isFalse();

		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category FROM audit_log WHERE target_type = 'VEHICLE_CLASS' AND actor_id = ?
				ORDER BY id""", String.class, owner.getId())).containsExactly("VEHICLE_CLASS_CREATED CONFIG",
						"VEHICLE_CLASS_UPDATED CONFIG", "VEHICLE_CLASSES_REORDERED CONFIG",
						"VEHICLE_CLASS_DEACTIVATED CONFIG");
	}

	@Test
	void createEditAndActionLog() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("manager@example.com");
		String tours = category("Tours", null);
		String dayTrips = category("Day trips", tours);

		JsonNode product = created(client.post("/api/products", full(dayTrips)));
		String id = product.get("id").asString();
		assertThat(product.get("name").asString()).isEqualTo("Ourika valley day trip");
		assertThat(product.get("categoryPath").get(0).get("name").asString()).isEqualTo("Tours");
		assertThat(product.get("categoryPath").get(1).get("name").asString()).isEqualTo("Day trips");
		assertThat(product.has("durationMinutes")).isFalse();
		assertThat(product.get("highlights").toString()).isEqualTo("[\"Berber village\",\"Waterfalls walk\"]");
		assertThat(product.get("needToKnow").get("whatToBring").toString()).isEqualTo("[\"Comfortable shoes\"]");
		assertThat(product.get("needToKnow").get("accessibility")).isEmpty();
		// Trust signals: in the server order.
		assertThat(product.get("trustSignals").toString()).isEqualTo("[\"private_licensed\",\"hotel_pickup\"]");
		// Every known people type is listed, with its label; infant is off here.
		JsonNode types = product.get("peopleTypes");
		assertThat(types).hasSize(3);
		assertThat(types.get(0).get("label").asString()).isEqualTo("Adult");
		assertThat(types.get(0).get("maxCount").asInt()).isEqualTo(10);
		assertThat(types.get(1).get("enabled").asBoolean()).isTrue();
		assertThat(types.get(2).get("code").asString()).isEqualTo("infant");
		assertThat(types.get(2).get("infant").asBoolean()).isTrue();
		assertThat(types.get(2).get("enabled").asBoolean()).isFalse();
		assertThat(types.get(2).get("maxCount").isNull()).isTrue();
		// Options: start times sorted, prices in the people type order, discount computed.
		JsonNode group = product.get("options").get(0);
		assertThat(group.get("id").asString()).isNotBlank();
		assertThat(group.get("startTimes").toString()).isEqualTo("[\"08:00\",\"09:30\"]");
		assertThat(group.get("notIncluded").toString()).isEqualTo("[\"Private vehicle\"]");
		assertThat(group.get("prices").get(0).get("peopleType").asString()).isEqualTo("adult");
		assertThat(group.get("prices").get(0).get("price").decimalValue()).isEqualByComparingTo("20");
		assertThat(group.get("prices").get(0).get("oldPrice").decimalValue()).isEqualByComparingTo("24");
		assertThat(group.get("prices").get(0).get("discountPercent").asInt()).isEqualTo(17);
		assertThat(group.get("prices").get(1).get("discountPercent").isNull()).isTrue();
		assertThat(group.get("durationMinutes").asInt()).isEqualTo(480);
		assertThat(product.get("options").get(1).get("durationMinutes").asInt()).isEqualTo(600);
		assertThat(product.get("optionCount").asInt()).isEqualTo(2);
		// From = the lowest adult price of all options.
		assertThat(product.get("priceFrom").decimalValue()).isEqualByComparingTo("20");
		JsonNode row = ok(client.get("/api/products")).get("items").get(0);
		assertThat(row.get("priceFrom").decimalValue()).isEqualByComparingTo("20");
		assertThat(row.get("priceFromOldPrice").decimalValue()).isEqualByComparingTo("24");
		// Seats per option (V33): the list shows both options together (2 x 30).
		assertThat(row.get("seatsPerDay").asInt()).isEqualTo(60);
		assertThat(row.get("pickupAvailable").asBoolean()).isTrue();
		assertThat(product.get("currency").asString()).isEqualTo("EUR");
		assertThat(product.get("freeCancellationHours").asInt()).isEqualTo(24);
		assertThat(product.get("pickup").toString())
			.isEqualTo("{\"available\":true,\"note\":\"We pick you up at your hotel\"}");
		assertThat(product.get("capacity").toString())
			.isEqualTo("{\"minPeople\":1,\"maxPeople\":16,\"seatsPerDay\":30}");
		assertThat(product.get("payment").get("depositType").asString()).isEqualTo("percent");
		assertThat(product.get("extras").get(0).get("pricing").asString()).isEqualTo("perGroup");
		assertThat(product.get("extras").get(1).get("peopleTypePrices").isNull()).isTrue();
		assertThat(product.get("extras").get(1).get("price").decimalValue()).isEqualByComparingTo("12");
		assertThat(product.get("active").asBoolean()).isTrue();
		assertThat(product.get("requestCount").asLong()).isZero();
		assertThat(product.get("canDelete").asBoolean()).isTrue();
		assertThat(product.get("images")).isEmpty();
		assertThat(product.get("updatedBy").get("id").asString()).isEqualTo(manager.getId().toString());

		// Saving what we got back changes nothing (and logs nothing).
		ObjectNodeEdit same = new ObjectNodeEdit(product);
		assertThat(ok(client.put("/api/products/" + id, same.toString())).get("updatedAt").asString())
			.isEqualTo(product.get("updatedAt").asString());

		// An edit: one option left, free cancellation and pickup off, payment and active left out.
		ObjectNodeEdit edit = new ObjectNodeEdit(product);
		edit.set("options", """
				[{"id":"%s","name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["08:00"],
				  "prices":[{"peopleType":"adult","price":18.5},{"peopleType":"child","price":0}]}]"""
			.formatted(group.get("id").asString()));
		edit.set("freeCancellationHours", "null");
		edit.remove("pickup");
		edit.remove("payment");
		edit.remove("active");
		JsonNode edited = ok(client.put("/api/products/" + id, edit.toString()));
		assertThat(edited.get("options")).hasSize(1);
		assertThat(edited.get("options").get(0).get("id").asString()).isEqualTo(group.get("id").asString());
		assertThat(edited.get("priceFrom").decimalValue()).isEqualByComparingTo("18.50");
		assertThat(edited.get("freeCancellationHours").isNull()).isTrue();
		assertThat(edited.get("pickup").toString()).isEqualTo("{\"available\":false,\"note\":null}");
		assertThat(edited.get("payment").toString())
			.isEqualTo("{\"depositType\":\"default\",\"depositValue\":null,\"allowFullPayment\":null}");
		assertThat(edited.get("active").asBoolean()).isTrue();
		assertThat(this.jdbc.queryForObject("SELECT price_from FROM products WHERE id = ?::uuid", String.class, id))
			.isEqualTo("18.50");

		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category FROM audit_log WHERE target_type = 'PRODUCT' AND target_id = ?
				ORDER BY id""", String.class, id)).containsExactly("PRODUCT_CREATED PRODUCTS",
						"PRODUCT_LABELS_CHANGED PRODUCTS", "PRODUCT_DESTINATIONS_CHANGED PRODUCTS", "PRODUCT_UPDATED PRODUCTS");
		assertThat(this.jdbc.queryForObject("""
				SELECT jsonb_array_length(old_value->'options') FROM audit_log WHERE action = 'PRODUCT_UPDATED'
				AND target_id = ?""", Integer.class, id)).isEqualTo(2);
	}

	@Test
	void theRulesAreChecked() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String tours = category("Tours", null);

		String bad = """
				{"name":"X","categoryId":"%s","overview":"%s",
				 "highlights":["A","a"],
				 "needToKnow":{"notAllowed":[""]},
				 "trustSignals":["licensed_driver","free_wifi"],
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":12,"maxAge":99,"minCount":2,"maxCount":1},
				                {"code":"child","enabled":true,"minAge":2,"maxAge":12},
				                {"code":"senior","enabled":true}],
				 "options":[{"name":"Group","durationMinutes":2,"tier":"CLASSIC","privacy":"shared","startTimes":["8:00","14:00","14:00"],
				             "prices":[{"peopleType":"adult","price":20,"oldPrice":20},{"peopleType":"infant","price":5}]},
				            {"name":"group","tier":"CLASSIC","privacy":"shared","startTimes":[]}],
				 "freeCancellationHours":12,
				 "capacity":{"minPeople":4,"maxPeople":2,"seatsPerDay":3},
				 "payment":{"depositType":"percent","depositValue":0},
				 "extras":[{"name":"Guide","type":"guide","pricing":"perPerson","price":100},
				           {"name":"Lunch","type":"food_drinks","item":"lunch","pricing":"perPerson","peopleTypePrices":[]},
				           {"name":"Quad","type":"other","pricing":"perGroup","price":-1}]}"""
			.formatted(tours, "o".repeat(161));
		HttpResponse<String> response = client.post("/api/products", bad);
		assertError(response, 400, "invalid_product");
		assertThat(response.body()).contains("name: 2 to 120 characters", "overview: 160 characters at most",
				"options[0].durationMinutes: empty, or 5 to 10080 minutes", "highlights[1]: already in the list",
				"needToKnow.notAllowed[0]: 1 to 120 characters", "trustSignals[0]: unknown trust signal",
				"trustSignals[1]: unknown trust signal",
				"peopleTypes[2].code: unknown people type", "peopleTypes[adult].maxCount",
				"the ages of Child and Adult overlap", "options[0].startTimes[0]: \\\"HH:mm\\\"",
				"options[0].startTimes[2]: already in the list",
				"options[0].prices[0].oldPrice: old price must be higher than the price",
				"options[0].prices[1].peopleType: not an enabled people type",
				"options[0].prices: a price for Child is required", "options[1].name: already used",
				"options[1].startTimes: 1 to 48 times", "options[1].prices: a price for Adult is required",
				"freeCancellationHours: null (none), 24, 48 or 72", "capacity.maxPeople: at least minPeople",
				"capacity.seatsPerDay: at least minPeople", "payment.depositValue: 1 to 100 (%)",
				"extras[0].type: one of food_drinks, accommodation, transport, experience, fees, other",
				"extras[1].price: 0 to 1000000 EUR, 2 decimals at most",
				"extras[2].price: 0 to 1000000 EUR");
		assertError(client.post("/api/products", "{\"name\":\"Ourika\",\"categoryId\":\"" + tours + "\"}"), 400,
				"invalid_product");
		assertThat(client.post("/api/products", product("Ourika", tours).replace("\"enabled\":true", "\"enabled\":false"))
			.body()).contains("peopleTypes: turn on at least one type");
		assertError(client.post("/api/products", product("Ourika", java.util.UUID.randomUUID().toString())), 400,
				"invalid_product");

		// A turned-off category takes no new product; a product already in it can still be saved.
		JsonNode product = created(client.post("/api/products", product("Ourika", tours)));
		this.jdbc.update("UPDATE categories SET active = false WHERE id = ?::uuid", tours);
		HttpResponse<String> refused = client.post("/api/products", product("Atlas", tours));
		assertError(refused, 400, "invalid_product");
		assertThat(refused.body()).contains("categoryId: this category (or one above it) is turned off");
		assertThat(ok(client.put("/api/products/" + product.get("id").asString(), product("Ourika 2", tours)))
			.get("name").asString()).isEqualTo("Ourika 2");
		assertError(client.put("/api/products/" + java.util.UUID.randomUUID(), product("X", tours)), 404,
				"product_not_found");
	}

	@Test
	void listFiltersAndSorts() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String tours = category("Tours", null);
		String dayTrips = category("Day trips", tours);
		String transfers = category("Transfers", null);
		created(client.post("/api/products", product("Ourika valley", dayTrips, 700)));
		created(client.post("/api/products", product("Atlas 100%", tours)));
		String airport = created(client.post("/api/products", product("Airport pickup", transfers, 300)))
			.get("id")
			.asString();
		client.post("/api/products/" + airport + "/deactivate", null);

		JsonNode all = ok(client.get("/api/products"));
		assertThat(all.get("totalItems").asLong()).isEqualTo(3);
		assertThat(rowNames(all)).containsExactly("Airport pickup", "Atlas 100%", "Ourika valley");
		JsonNode first = all.get("items").get(2);
		assertThat(first.get("categoryPath").toString()).isEqualTo("[\"Tours\",\"Day trips\"]");
		assertThat(first.get("priceFrom").decimalValue()).isEqualByComparingTo("700");
		assertThat(first.get("currency").asString()).isEqualTo("EUR");
		assertThat(first.get("optionCount").asInt()).isEqualTo(1);
		assertThat(first.get("priceFromOldPrice").isNull()).isTrue();
		assertThat(first.get("seatsPerDay").asInt()).isEqualTo(30);
		assertThat(first.get("pickupAvailable").asBoolean()).isFalse();
		assertThat(first.get("requestsPerMonth").toString()).isEqualTo("[0,0,0,0,0,0,0,0,0,0,0,0]");
		assertThat(ok(client.get("/api/products?year=2025")).get("items").get(0).get("requestsPerMonth"))
			.hasSize(12);
		assertError(client.get("/api/products?year=1999"), 400, "validation_error");
		assertThat(first.get("mainImageUrl").isNull()).isTrue();

		assertThat(rowNames(ok(client.get("/api/products?categoryId=" + tours)))).containsExactly("Atlas 100%",
				"Ourika valley");
		assertThat(rowNames(ok(client.get("/api/products?search=OURIKA")))).containsExactly("Ourika valley");
		assertThat(rowNames(ok(client.get("/api/products?search=100%25")))).containsExactly("Atlas 100%");
		assertThat(rowNames(ok(client.get("/api/products?search=_")))).isEmpty();
		assertThat(rowNames(ok(client.get("/api/products?active=false")))).containsExactly("Airport pickup");
		assertThat(rowNames(ok(client.get("/api/products?sort=-priceFrom")))).containsExactly("Atlas 100%",
				"Ourika valley", "Airport pickup");
		JsonNode page = ok(client.get("/api/products?size=2&page=1"));
		assertThat(rowNames(page)).containsExactly("Ourika valley");
		assertThat(page.get("totalPages").asInt()).isEqualTo(2);
		assertError(client.get("/api/products?sort=price"), 400, "validation_error");
		assertError(client.get("/api/products?size=101"), 400, "validation_error");
	}

	@Test
	void images() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String id = created(client.post("/api/products", product("Ourika", category("Tours", null)))).get("id")
			.asString();
		String base = "/api/products/" + id + "/images";

		JsonNode png = created(client.postFile(base, "logo.png", PNG));
		JsonNode jpeg = created(client.postFile(base, "photo.jpg", JPEG));
		JsonNode webp = created(client.postFile(base, "photo.webp", WEBP));
		assertThat(png.get("main").asBoolean()).isTrue();
		assertThat(png.get("contentType").asString()).isEqualTo("image/png");
		assertThat(jpeg.get("contentType").asString()).isEqualTo("image/jpeg");
		assertThat(webp.get("position").asInt()).isEqualTo(3);
		assertThat(webp.get("main").asBoolean()).isFalse();

		// The bytes come back as they were, with safe headers.
		HttpResponse<byte[]> bytes = client.getBytes(jpeg.get("url").asString());
		assertThat(bytes.statusCode()).isEqualTo(200);
		assertThat(bytes.body()).isEqualTo(JPEG);
		assertThat(bytes.headers().firstValue("Content-Type")).hasValue("image/jpeg");
		assertThat(bytes.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
		assertThat(bytes.headers().firstValue("Cache-Control").orElse("")).contains("private");

		// The type comes from the bytes; 5 MB at most.
		assertError(client.postFile(base, "fake.png", "<svg/>".getBytes()), 400, "invalid_image");
		byte[] big = new byte[ProductImageService.MAX_BYTES + 1];
		System.arraycopy(PNG, 0, big, 0, PNG.length);
		assertError(client.postFile(base, "big.png", big), 413, "file_too_large");

		// New order: the first one is the main image; it shows in the list.
		String order = "{\"ids\":[\"" + webp.get("id").asString() + "\",\"" + png.get("id").asString() + "\",\""
				+ jpeg.get("id").asString() + "\"]}";
		JsonNode reordered = ok(client.put(base + "/order", order));
		assertThat(reordered.get(0).get("id").asString()).isEqualTo(webp.get("id").asString());
		assertThat(reordered.get(0).get("main").asBoolean()).isTrue();
		assertThat(ok(client.get("/api/products")).get("items").get(0).get("mainImageUrl").asString())
			.isEqualTo(webp.get("url").asString());
		assertError(client.put(base + "/order", "{\"ids\":[]}"), 400, "invalid_order");

		// Remove one: the others move up, the file is gone.
		Path pngFile = UPLOADS.resolve("products/" + id + "/" + png.get("id").asString() + ".png");
		assertThat(pngFile).exists();
		assertThat(client.delete(base + "/" + png.get("id").asString()).statusCode()).isEqualTo(204);
		assertThat(pngFile).doesNotExist();
		JsonNode left = ok(client.get("/api/products/" + id)).get("images");
		assertThat(left).hasSize(2);
		assertThat(left.get(1).get("position").asInt()).isEqualTo(2);
		assertError(client.delete(base + "/" + png.get("id").asString()), 404, "image_not_found");
		assertThat(client.getBytes(png.get("url").asString()).statusCode()).isEqualTo(404);

		// Deleting the product removes its files too.
		assertThat(client.delete("/api/products/" + id).statusCode()).isEqualTo(204);
		assertThat(UPLOADS.resolve("products/" + id)).isEmptyDirectory();
		assertThat(this.jdbc.queryForList("""
				SELECT action FROM audit_log WHERE target_type = 'PRODUCT' AND target_id = ? ORDER BY id""",
				String.class, id)).containsExactly("PRODUCT_CREATED", "PRODUCT_LABELS_CHANGED",
						"PRODUCT_DESTINATIONS_CHANGED", "PRODUCT_IMAGE_ADDED", "PRODUCT_IMAGE_ADDED",
						"PRODUCT_IMAGE_ADDED", "PRODUCT_IMAGES_REORDERED", "PRODUCT_IMAGE_REMOVED", "PRODUCT_DELETED");
	}

	@Test
	void tooManyImages() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String id = created(client.post("/api/products", product("Ourika", category("Tours", null)))).get("id")
			.asString();
		for (int i = 0; i < ProductImageService.MAX_IMAGES; i++) {
			created(client.postFile("/api/products/" + id + "/images", "a.png", PNG));
		}
		assertError(client.postFile("/api/products/" + id + "/images", "a.png", PNG), 409, "too_many_images");
		assertError(client.postFile("/api/products/" + java.util.UUID.randomUUID() + "/images", "a.png", PNG), 404,
				"product_not_found");
	}

	@Test
	void switchAndDelete() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String id = created(client.post("/api/products", product("Ourika", category("Tours", null)))).get("id")
			.asString();

		assertThat(ok(client.post("/api/products/" + id + "/deactivate", null)).get("active").asBoolean()).isFalse();
		assertThat(ok(client.post("/api/products/" + id + "/deactivate", null)).get("active").asBoolean()).isFalse();
		assertThat(ok(client.post("/api/products/" + id + "/activate", null)).get("active").asBoolean()).isTrue();
		assertThat(client.delete("/api/products/" + id).statusCode()).isEqualTo(204);
		assertError(client.get("/api/products/" + id), 404, "product_not_found");
		assertError(client.delete("/api/products/" + id), 404, "product_not_found");
		assertThat(this.jdbc.queryForList("""
				SELECT action FROM audit_log WHERE target_type = 'PRODUCT' AND target_id = ? ORDER BY id""",
				String.class, id)).containsExactly("PRODUCT_CREATED", "PRODUCT_LABELS_CHANGED",
						"PRODUCT_DESTINATIONS_CHANGED", "PRODUCT_DEACTIVATED", "PRODUCT_ACTIVATED", "PRODUCT_DELETED");
		assertThat(this.jdbc.queryForObject(
				"SELECT old_value->>'name' FROM audit_log WHERE action = 'PRODUCT_DELETED' AND target_id = ?",
				String.class, id)).isEqualTo("Ourika");
	}

	@Test
	void calendar() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String id = created(client.post("/api/products", product("Ourika", category("Tours", null), 20))).get("id")
			.asString();

		JsonNode past = ok(client.get("/api/products/" + id + "/calendar?month=2020-02"));
		assertThat(past.get("from").asString()).isEqualTo("2020-02-01");
		assertThat(past.get("to").asString()).isEqualTo("2020-02-29");
		assertThat(past.get("days")).hasSize(29);
		assertThat(past.get("seatsPerDay").asInt()).isEqualTo(30);
		assertThat(past.get("currency").asString()).isEqualTo("EUR");
		assertThat(past.get("basePrice").decimalValue()).isEqualByComparingTo("20");
		assertThat(past.get("productActive").asBoolean()).isTrue();
		JsonNode day = past.get("days").get(0);
		assertThat(day.get("date").asString()).isEqualTo("2020-02-01");
		assertThat(day.get("active").asBoolean()).isTrue();
		assertThat(day.get("seatsLimit").asInt()).isEqualTo(30);
		assertThat(day.get("seatsTaken").asInt()).isZero();
		assertThat(day.get("bookings").asInt()).isZero();
		assertThat(day.get("full").asBoolean()).isFalse();
		assertThat(day.get("past").asBoolean()).isTrue();
		assertThat(day.get("price").decimalValue()).isEqualByComparingTo("20");
		assertThat(day.get("custom").asBoolean()).isFalse();
		assertThat(day.get("override").isNull()).isTrue();

		JsonNode now = ok(client.get("/api/products/" + id + "/calendar"));
		java.time.LocalDate today = java.time.LocalDate.parse(now.get("today").asString());
		assertThat(now.get("from").asString()).isEqualTo(today.withDayOfMonth(1).toString());
		JsonNode year = ok(client.get("/api/products/" + id + "/calendar?from=2027-01-01&to=2027-12-31"));
		assertThat(year.get("days")).hasSize(365);
		assertThat(ok(client.get("/api/products/" + id + "/calendar?from=2028-01-01&to=2028-12-31")).get("days"))
			.hasSize(366);
		for (String bad : List.of("from=2027-01-01&to=2028-01-02", "from=2027-01-02&to=2027-01-01",
				"from=2027-01-01", "from=2027-13-01&to=2027-12-01", "month=2026-13", "month=1999-12",
				"from=2100-12-01&to=2101-01-01")) {
			assertError(client.get("/api/products/" + id + "/calendar?" + bad), 400, "invalid_range");
		}
		assertError(client.get("/api/products/" + java.util.UUID.randomUUID() + "/calendar"), 404,
				"product_not_found");
	}

	@Test
	void calendarDayChanges() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		Client client = loggedIn("manager@example.com");
		String id = created(client.post("/api/products", full(category("Tours", null)))).get("id").asString();
		String days = "/api/products/" + id + "/calendar/days";
		java.time.LocalDate today = java.time.LocalDate
			.parse(ok(client.get("/api/products/" + id + "/calendar")).get("today").asString());
		String d1 = today.plusDays(5).toString();
		String d2 = today.plusDays(12).toString();
		String d3 = today.plusDays(19).toString();

		// Raise 3 days by 20% (cheapest adult price 20 -> 24), many days in one call.
		JsonNode raised = ok(client.put(days, """
				{"dates":["%s","%s","%s","%s"],"price":{"direction":"raise","type":"percent","value":20}}"""
			.formatted(d3, d1, d2, d1)));
		assertThat(raised.get("days")).hasSize(3);
		JsonNode first = raised.get("days").get(0);
		assertThat(first.get("date").asString()).isEqualTo(d1);
		assertThat(first.get("basePrice").decimalValue()).isEqualByComparingTo("20");
		assertThat(first.get("price").decimalValue()).isEqualByComparingTo("24");
		assertThat(first.get("custom").asBoolean()).isTrue();
		assertThat(first.get("active").asBoolean()).isTrue();
		assertThat(first.get("override").get("priceChange").get("direction").asString()).isEqualTo("raise");
		assertThat(first.get("override").get("priceChange").get("type").asString()).isEqualTo("percent");
		assertThat(first.get("override").get("priceChange").get("value").decimalValue()).isEqualByComparingTo("20");
		assertThat(first.get("override").get("seatsLimit").isNull()).isTrue();

		// Inactive + seats limit on one day: its price change stays.
		JsonNode closed = ok(client.put(days, "{\"dates\":[\"" + d1 + "\"],\"active\":false,\"seatsLimit\":20}"))
			.get("days")
			.get(0);
		assertThat(closed.get("active").asBoolean()).isFalse();
		assertThat(closed.get("seatsLimit").asInt()).isEqualTo(20);
		assertThat(closed.get("price").decimalValue()).isEqualByComparingTo("24");

		// Lower by EUR on another day, replacing its price change.
		JsonNode lowered = ok(client.put(days, """
				{"dates":["%s"],"price":{"direction":"lower","type":"amount","value":4.5}}""".formatted(d2)))
			.get("days")
			.get(0);
		assertThat(lowered.get("price").decimalValue()).isEqualByComparingTo("15.50");

		// The calendar reads product -> day override.
		JsonNode month = ok(client.get("/api/products/" + id + "/calendar?from=" + d1 + "&to=" + d3));
		assertThat(month.get("days")).hasSize(15);
		assertThat(month.get("days").get(0).get("active").asBoolean()).isFalse();
		assertThat(month.get("days").get(1).get("custom").asBoolean()).isFalse();
		assertThat(month.get("days").get(1).get("seatsLimit").asInt()).isEqualTo(30);
		assertThat(month.get("days").get(14).get("price").decimalValue()).isEqualByComparingTo("24");
		// One row per option (V34): no optionIds = both options.
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_day_overrides WHERE product_id = ?::uuid",
				Integer.class, id)).isEqualTo(6);

		// A day made plain again has no row; a call that changes nothing is not logged.
		String d4 = today.plusDays(25).toString();
		ok(client.put(days, "{\"dates\":[\"" + d4 + "\"],\"active\":false}"));
		JsonNode plain = ok(client.put(days, "{\"dates\":[\"" + d4 + "\"],\"active\":true}")).get("days").get(0);
		assertThat(plain.get("custom").asBoolean()).isFalse();
		ok(client.put(days, "{\"dates\":[\"" + d1 + "\"],\"active\":false}"));
		ok(client.put(days, "{\"dates\":[\"" + d3 + "\"],\"price\":{\"direction\":\"raise\",\"type\":\"percent\",\"value\":20.00}}"));
		// One row per option (V34): no optionIds = both options.
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_day_overrides WHERE product_id = ?::uuid",
				Integer.class, id)).isEqualTo(6);

		// Rules.
		assertError(client.put(days, "{\"dates\":[\"" + d1 + "\"]}"), 400, "invalid_day_change");
		assertError(client.put(days, "{\"dates\":[],\"active\":false}"), 400, "invalid_day_change");
		assertError(client.put(days, "{\"dates\":[\"" + today.minusDays(1) + "\"],\"active\":false}"), 400,
				"invalid_day_change");
		assertError(client.put(days, "{\"dates\":[\"" + d1 + "\"],\"seatsLimit\":0}"), 400, "invalid_day_change");
		HttpResponse<String> belowZero = client.put(days, """
				{"dates":["%s"],"price":{"direction":"lower","type":"amount","value":10.01}}""".formatted(d1));
		assertError(belowZero, 400, "invalid_day_change");
		assertThat(belowZero.body()).contains("can't go below 0 (the lowest price is 10");
		List<String> many = new ArrayList<>();
		for (int i = 0; i < 367; i++) {
			many.add("\"" + today.plusDays(i) + "\"");
		}
		assertError(client.put(days, "{\"dates\":[" + String.join(",", many) + "],\"active\":false}"), 400,
				"invalid_day_change");
		assertError(client.put("/api/products/" + java.util.UUID.randomUUID() + "/calendar/days",
				"{\"dates\":[\"" + d1 + "\"],\"active\":false}"), 404, "product_not_found");

		// Reset (one day without changes is fine).
		JsonNode reset = ok(client.delete(days, "{\"dates\":[\"" + d1 + "\",\"" + d2 + "\",\"" + d3 + "\"]}"));
		assertThat(reset.get("days")).hasSize(3);
		reset.get("days").forEach((d) -> {
			assertThat(d.get("custom").asBoolean()).isFalse();
			assertThat(d.get("active").asBoolean()).isTrue();
			assertThat(d.get("seatsLimit").asInt()).isEqualTo(30);
			assertThat(d.get("price").decimalValue()).isEqualByComparingTo("20");
		});
		assertError(client.delete(days, "{\"dates\":[]}"), 400, "invalid_day_change");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_day_overrides", Integer.class)).isZero();

		// Fleet: no access.
		Client driver = loggedIn("driver@example.com");
		assertThat(driver.put(days, "{\"dates\":[\"" + d1 + "\"],\"active\":false}").statusCode()).isEqualTo(403);
		assertThat(driver.delete(days, "{\"dates\":[\"" + d1 + "\"]}").statusCode()).isEqualTo(403);

		// Action log: OPERATIONS, one row per call that changed something.
		assertThat(this.jdbc.queryForList("""
				SELECT action || ' ' || category FROM audit_log WHERE target_type = 'PRODUCT' AND target_id = ?
				AND action LIKE 'PRODUCT_DAYS_%' ORDER BY id""", String.class, id)).containsExactly(
						"PRODUCT_DAYS_CHANGED OPERATIONS", "PRODUCT_DAYS_CHANGED OPERATIONS",
						"PRODUCT_DAYS_CHANGED OPERATIONS", "PRODUCT_DAYS_CHANGED OPERATIONS",
						"PRODUCT_DAYS_CHANGED OPERATIONS", "PRODUCT_DAYS_RESET OPERATIONS");
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value::text FROM audit_log WHERE action = 'PRODUCT_DAYS_CHANGED' AND target_id = ?
				ORDER BY id LIMIT 1""", String.class, id)).contains(d1, d2, d3, "\"raise\"");
		assertThat(this.jdbc.queryForObject(
				"SELECT actor_id FROM audit_log WHERE action = 'PRODUCT_DAYS_RESET' AND target_id = ?",
				java.util.UUID.class, id)).isEqualTo(manager.getId());

		// Deleting the product removes its days.
		ok(client.put(days, "{\"dates\":[\"" + d1 + "\"],\"seatsLimit\":5}"));
		assertThat(client.delete("/api/products/" + id).statusCode()).isEqualTo(204);
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM product_day_overrides", Integer.class)).isZero();
	}

	private String category(String name, String parentId) {
		java.util.UUID id = java.util.UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, ?, 1, true, ?::uuid, now(), now())""", id, name, parentId);
		return id.toString();
	}

	/** The smallest valid product: adults only, one option at one start time. */
	private String product(String name, String categoryId) {
		return product(name, categoryId, 900);
	}

	private String product(String name, String categoryId, int adultPrice) {
		return """
				{"name":"%s","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],"prices":[{"peopleType":"adult","price":%d}]}],
				 "capacity":{"minPeople":1,"maxPeople":8,"seatsPerDay":30}}""".formatted(name, categoryId, adultPrice);
	}

	private static String full(String categoryId) {
		return """
				{"name":" Ourika valley day trip ","categoryId":"%s","overview":"A day in the Atlas",
				 "description":"Long text",
				 "highlights":["Berber village","Waterfalls walk"],
				 "included":["Hotel pickup","Air-conditioned vehicle"],"notIncluded":["Tips"],
				 "needToKnow":{"whatToBring":["Comfortable shoes"],"notAllowed":["Pets"],
				               "additionalInfo":["Pickup from 08:00"]},
				 "trustSignals":["hotel_pickup","private_licensed"],
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99,"minCount":1,"maxCount":10},
				                {"code":"child","enabled":true,"minAge":10,"maxAge":17,"maxCount":9}],
				 "options":[
				   {"name":"Group tour","description":"Shared minivan","durationMinutes":480,"tier":"CLASSIC","privacy":"shared","startTimes":["09:30","08:00"],
				    "notIncluded":["Private vehicle"],
				    "prices":[{"peopleType":"child","price":10},{"peopleType":"adult","price":20,"oldPrice":24}]},
				   {"name":"Private tour","durationMinutes":600,"tier":"CLASSIC","privacy":"shared","startTimes":["08:00"],"included":["Private vehicle"],
				    "prices":[{"peopleType":"adult","price":60},{"peopleType":"child","price":30}]}],
				 "freeCancellationHours":24,
				 "pickup":{"available":true,"note":"We pick you up at your hotel"},
				 "capacity":{"minPeople":1,"maxPeople":16,"seatsPerDay":30},
				 "payment":{"depositType":"percent","depositValue":30,"allowFullPayment":true},
				 "extras":[{"name":"Guide","type":"other","pricing":"perGroup","price":30},
				           {"name":"Lunch","type":"food_drinks","item":"lunch","pricing":"perPerson","price":12},
				           {"name":"Quad ride","type":"other","pricing":"perPerson","price":25}]}"""
			.formatted(categoryId);
	}

	private static List<String> names(JsonNode list) {
		List<String> names = new ArrayList<>();
		list.forEach((item) -> names.add(item.get("name").asString()));
		return names;
	}

	private static List<String> rowNames(JsonNode page) {
		return names(page.get("items"));
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

	/** A product answer turned back into a request body (without the answer-only fields). */
	private static final class ObjectNodeEdit {

		private final tools.jackson.databind.node.ObjectNode node;

		ObjectNodeEdit(JsonNode product) {
			this.node = (tools.jackson.databind.node.ObjectNode) product.deepCopy();
			for (String key : List.of("id", "categoryPath", "images", "optionCount", "priceFrom", "currency",
					"requestCount", "canDelete", "createdAt", "updatedAt", "updatedBy")) {
				this.node.remove(key);
			}
			this.node.get("peopleTypes").forEach((type) -> {
				((tools.jackson.databind.node.ObjectNode) type).remove("label");
				((tools.jackson.databind.node.ObjectNode) type).remove("infant");
			});
			this.node.get("options")
				.forEach((option) -> option.get("prices")
					.forEach((price) -> ((tools.jackson.databind.node.ObjectNode) price).remove("discountPercent")));
		}

		void set(String key, String json) {
			this.node.set(key, JSON.readTree(json));
		}

		void remove(String key) {
			this.node.remove(key);
		}

		@Override
		public String toString() {
			return this.node.toString();
		}

	}

}
