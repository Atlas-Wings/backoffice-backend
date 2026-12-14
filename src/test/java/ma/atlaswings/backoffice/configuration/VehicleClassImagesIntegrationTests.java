package ma.atlaswings.backoffice.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.storage.ImageDimensions;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Vehicle class images: upload (one or many), sizes, order, remove, public URL, class delete, log, permissions. */
class VehicleClassImagesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Path UPLOADS = Path.of("target/test-uploads");

	private String classId;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		user("owner@example.com", Role.OWNER);
		this.classId = created(loggedIn("owner@example.com").post("/api/config/vehicle-classes",
				"{\"name\":\"Test van\",\"capacity\":8}")).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM vehicle_classes WHERE name LIKE 'Test %'");
	}

	@Test
	void uploadManyReadSizesReorderRemoveAndLog() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String images = "/api/config/vehicle-classes/" + this.classId + "/images";
		JsonNode added = created(owner.postFiles(images, "files", List.of(png(1200, 800), jpeg(640, 480), webp(300, 200))));
		assertThat(added).hasSize(3);
		assertThat(added.get(0).get("contentType").asString()).isEqualTo("image/png");
		assertThat(added.get(0).get("width").asInt()).isEqualTo(1200);
		assertThat(added.get(0).get("height").asInt()).isEqualTo(800);
		assertThat(added.get(1).get("width").asInt()).isEqualTo(640);
		assertThat(added.get(1).get("height").asInt()).isEqualTo(480);
		assertThat(added.get(2).get("contentType").asString()).isEqualTo("image/webp");
		assertThat(added.get(2).get("width").asInt()).isEqualTo(300);
		assertThat(added.get(2).get("sizeBytes").asInt()).isPositive();
		// One file in the "file" part works too; the class shows its images, cover first.
		created(owner.postFile(images, "x.jpg", jpeg(10, 10)));
		JsonNode one = ok(owner.get("/api/config/vehicle-classes/" + this.classId)).get("images");
		assertThat(one).hasSize(4);
		JsonNode inList = ok(owner.get("/api/config/vehicle-classes"));
		for (JsonNode c : inList) {
			if (c.get("id").asString().equals(this.classId)) {
				assertThat(c.get("images")).hasSize(4);
			}
			else {
				assertThat(c.get("images").isArray()).isTrue();
			}
		}
		String cover = one.get(0).get("id").asString();
		String url = one.get(0).get("url").asString();
		HttpResponse<byte[]> bytes = owner.getBytes(url);
		assertThat(bytes.statusCode()).isEqualTo(200);
		assertThat(bytes.headers().firstValue("Content-Type").orElse("")).isEqualTo("image/png");
		assertThat(ImageIO.read(new java.io.ByteArrayInputStream(bytes.body())).getWidth()).isEqualTo(1200);

		// Reorder: the last becomes the cover.
		List<String> ids = new ArrayList<>();
		one.forEach((i) -> ids.add(i.get("id").asString()));
		List<String> order = List.of(ids.get(3), ids.get(0), ids.get(1), ids.get(2));
		JsonNode reordered = ok(owner.put(images + "/order", "{\"ids\":" + JSON.writeValueAsString(order) + "}"));
		assertThat(reordered.get(0).get("id").asString()).isEqualTo(ids.get(3));
		assertError(owner.put(images + "/order", "{\"ids\":[\"" + ids.get(0) + "\"]}"), 400, "invalid_order");

		// Remove: the file goes, the others move up.
		owner.delete(images + "/" + cover);
		JsonNode after = ok(owner.get("/api/config/vehicle-classes/" + this.classId)).get("images");
		assertThat(after).hasSize(3);
		assertThat(after.toString()).doesNotContain(cover);
		assertThat(owner.getBytes(url).statusCode()).isEqualTo(404);
		assertError(owner.delete(images + "/" + cover), 404, "image_not_found");

		assertThat(count("VEHICLE_CLASS_IMAGE_ADDED")).isEqualTo(4);
		assertThat(count("VEHICLE_CLASS_IMAGES_REORDERED")).isEqualTo(1);
		assertThat(count("VEHICLE_CLASS_IMAGE_REMOVED")).isEqualTo(1);
	}

	@Test
	void badFilesLimitsAndAllOrNothing() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String images = "/api/config/vehicle-classes/" + this.classId + "/images";
		// One bad file: nothing is kept.
		assertError(owner.postFiles(images, "files", List.of(png(10, 10), "not an image".getBytes())), 400,
				"invalid_image");
		assertThat(ok(owner.get("/api/config/vehicle-classes/" + this.classId)).get("images")).isEmpty();
		assertThat(storedFiles()).isZero();
		assertError(owner.postFile(images, "big.png", new byte[5 * 1024 * 1024 + 1]), 413, "file_too_large");
		List<byte[]> ten = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			ten.add(png(5, 5));
		}
		created(owner.postFiles(images, "files", ten));
		assertError(owner.postFile(images, "eleven.png", png(5, 5)), 409, "too_many_images");
		assertError(owner.postFile("/api/config/vehicle-classes/" + UUID.randomUUID() + "/images", "a.png", png(5, 5)),
				404, "vehicle_class_not_found");
	}

	@Test
	void publicUrlOnlyForClassesThatAreOn() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String imageId = created(owner.postFile("/api/config/vehicle-classes/" + this.classId + "/images", "a.png",
				png(20, 10))).get(0).get("id").asString();
		String publicUrl = "/api/public/vehicle-classes/" + this.classId + "/images/" + imageId;
		HttpResponse<byte[]> image = client().getBytes(publicUrl);
		assertThat(image.statusCode()).isEqualTo(200);
		assertThat(image.headers().firstValue("Cache-Control").orElse("")).contains("public", "max-age=86400");
		ok(owner.post("/api/config/vehicle-classes/" + this.classId + "/deactivate", "{}"));
		assertThat(client().getBytes(publicUrl).statusCode()).isEqualTo(404);
		// The back-office URL needs a login.
		assertThat(client().getBytes("/api/config/vehicle-classes/" + this.classId + "/images/" + imageId).statusCode())
			.isEqualTo(401);
	}

	@Test
	void deletingAClassDeletesItsImageFiles() throws Exception {
		Client owner = loggedIn("owner@example.com");
		created(owner.postFiles("/api/config/vehicle-classes/" + this.classId + "/images", "files",
				List.of(png(5, 5), jpeg(5, 5))));
		assertThat(storedFiles()).isEqualTo(2);
		assertThat(owner.delete("/api/config/vehicle-classes/" + this.classId).statusCode()).isEqualTo(204);
		assertThat(storedFiles()).isZero();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM vehicle_class_images", Integer.class)).isZero();
		assertThat(count("VEHICLE_CLASS_DELETED")).isEqualTo(1);
		assertError(owner.delete("/api/config/vehicle-classes/" + this.classId), 404, "vehicle_class_not_found");
	}

	@Test
	void aClassUsedByABookingCantBeDeleted() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String used = created(owner.post("/api/config/vehicle-classes", "{\"name\":\"Test used\",\"capacity\":4}")).get("id")
			.asString();
		this.jdbc.update("ALTER TABLE bookings DISABLE TRIGGER ALL");
		try {
			this.jdbc.update("""
					INSERT INTO bookings (id, reference, product_id, option_id, option_name, trip_date, start_time, status,
					  people, people_count, seats, payment_rule, total, deposit_due, customer_name, customer_phone, source,
					  vehicle_class_id, created_at, updated_at)
					VALUES (gen_random_uuid(), 'AW-VCLS1', gen_random_uuid(), gen_random_uuid(), 'X', current_date, '08:00',
					  'CONFIRMED', '[]', 1, 1, '{}', 0, 0, 'A', '+212600000000', 'MANUAL', ?::uuid, now(), now())""", used);
			assertError(owner.delete("/api/config/vehicle-classes/" + used), 409, "vehicle_class_in_use");
		}
		finally {
			this.jdbc.update("DELETE FROM bookings WHERE reference = 'AW-VCLS1'");
			this.jdbc.update("ALTER TABLE bookings ENABLE TRIGGER ALL");
		}
	}

	@Test
	void managersNeedTheVehicleClassKeys() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client managerClient = loggedIn("manager@example.com");
		String images = "/api/config/vehicle-classes/" + this.classId + "/images";
		assertError(managerClient.postFile(images, "a.png", png(5, 5)), 403, "missing_permission");
		Client owner = loggedIn("owner@example.com");
		ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"vehicle-classes.view\",\"vehicle-classes.edit\"]}"));
		assertThat(managerClient.postFile(images, "a.png", png(5, 5)).statusCode()).isEqualTo(201);
		assertError(managerClient.delete("/api/config/vehicle-classes/" + this.classId), 403, "missing_permission");
	}

	@Test
	void headerSizesOfEachFormat() throws Exception {
		assertThat(ImageDimensions.of(png(31, 17), "image/png")).isEqualTo(new ImageDimensions.Size(31, 17));
		assertThat(ImageDimensions.of(jpeg(33, 19), "image/jpeg")).isEqualTo(new ImageDimensions.Size(33, 19));
		assertThat(ImageDimensions.of(webp(1920, 1080), "image/webp")).isEqualTo(new ImageDimensions.Size(1920, 1080));
		assertThat(ImageDimensions.of(new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF }, "image/jpeg")).isNull();
	}

	// ---------------------------------------------------------------- helpers

	private static byte[] png(int width, int height) throws Exception {
		return encode(width, height, "png");
	}

	private static byte[] jpeg(int width, int height) throws Exception {
		return encode(width, height, "jpg");
	}

	private static byte[] encode(int width, int height, String format) throws Exception {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, format, out);
		return out.toByteArray();
	}

	/** A lossless WebP header (VP8L) with this size; the pixels are not needed (never decoded). */
	private static byte[] webp(int width, int height) {
		byte[] b = new byte[40];
		System.arraycopy("RIFF".getBytes(), 0, b, 0, 4);
		b[4] = 32;
		System.arraycopy("WEBPVP8L".getBytes(), 0, b, 8, 8);
		b[16] = 20;
		b[20] = 0x2f;
		int bits = (width - 1) | ((height - 1) << 14);
		b[21] = (byte) bits;
		b[22] = (byte) (bits >> 8);
		b[23] = (byte) (bits >> 16);
		b[24] = (byte) (bits >> 24);
		return b;
	}

	private long storedFiles() throws Exception {
		Path dir = UPLOADS.resolve("vehicle-classes").resolve(this.classId);
		if (!Files.exists(dir)) {
			return 0;
		}
		try (var files = Files.list(dir)) {
			return files.count();
		}
	}

	private int count(String action) {
		return this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = ? AND target_id = ?",
				Integer.class, action, this.classId);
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

}
