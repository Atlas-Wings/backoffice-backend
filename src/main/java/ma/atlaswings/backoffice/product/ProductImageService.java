package ma.atlaswings.backoffice.product;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.ProductResponse.ImageResponse;
import ma.atlaswings.backoffice.storage.ImageStorage;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Product images (PRD-06): several per product, in order; the first one is the main image.
 * JPG, PNG or WebP (from the file's bytes, never its name), 5 MB at most, 20 per product. The
 * bytes go to the {@link ImageStorage}; the database keeps the order and the key.
 */
@Service
public class ProductImageService {

	public static final int MAX_BYTES = 5 * 1024 * 1024;

	public static final int MAX_IMAGES = 20;

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' };

	private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF };

	private final JdbcTemplate jdbc;

	private final ImageStorage storage;

	private final AuditLog auditLog;

	private final Clock clock;

	public ProductImageService(JdbcTemplate jdbc, ImageStorage storage, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.storage = storage;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * Adds the image last.
	 * @throws ApiException 404 product_not_found, 400 invalid_image, 413 file_too_large, 409
	 * too_many_images
	 */
	@Transactional
	public ImageResponse add(UUID actorId, UUID productId, byte[] bytes) {
		lockProduct(productId);
		String contentType = contentType(bytes);
		Integer count = this.jdbc.queryForObject("SELECT count(*) FROM product_images WHERE product_id = ?",
				Integer.class, productId);
		if (count != null && count >= MAX_IMAGES) {
			throw new ApiException(HttpStatus.CONFLICT, "too_many_images",
					"A product can have " + MAX_IMAGES + " images at most");
		}
		Integer last = this.jdbc.queryForObject(
				"SELECT coalesce(max(position), 0) FROM product_images WHERE product_id = ?", Integer.class, productId);
		UUID id = UUID.randomUUID();
		String key = "products/" + productId + "/" + id + extension(contentType);
		this.storage.save(key, bytes);
		try {
			this.jdbc.update("""
					INSERT INTO product_images (id, product_id, position, content_type, size_bytes, storage_key, created_at)
					VALUES (?, ?, ?, ?, ?, ?, ?)""", id, productId, last + 1, contentType, bytes.length, key,
					Timestamp.from(this.clock.instant()));
			touch(actorId, productId);
			this.auditLog.record(AuditAction.PRODUCT_IMAGE_ADDED, actorId, ProductService.TARGET, productId, null,
					Map.of("imageId", id, "contentType", contentType, "sizeBytes", bytes.length));
		}
		catch (RuntimeException ex) {
			this.storage.delete(key);
			throw ex;
		}
		return list(productId).stream().filter((image) -> image.id().equals(id)).findFirst().orElseThrow();
	}

	@Transactional(readOnly = true)
	public List<ImageResponse> list(UUID productId) {
		return this.jdbc.query("""
				SELECT id, content_type, size_bytes, position FROM product_images WHERE product_id = ?
				ORDER BY position""", (rs, n) -> {
			UUID imageId = rs.getObject("id", UUID.class);
			return new ImageResponse(imageId, ProductService.imageUrl(productId, imageId),
					rs.getString("content_type"), rs.getInt("size_bytes"), rs.getInt("position"), n == 0);
		}, productId);
	}

	/** The main image's id (position 1), or null when the product has no image. */
	@Transactional(readOnly = true)
	public UUID mainImageId(UUID productId) {
		return this.jdbc
			.queryForList("SELECT id FROM product_images WHERE product_id = ? ORDER BY position, id LIMIT 1",
					UUID.class, productId)
			.stream()
			.findFirst()
			.orElse(null);
	}

	/** The image bytes. @throws ApiException 404 image_not_found */
	@Transactional(readOnly = true)
	public Image read(UUID productId, UUID imageId) {
		List<Image> found = this.jdbc.query(
				"SELECT content_type, storage_key FROM product_images WHERE id = ? AND product_id = ?",
				(rs, n) -> {
					String contentType = rs.getString("content_type");
					return this.storage.read(rs.getString("storage_key"))
						.map((bytes) -> new Image(contentType, bytes))
						.orElse(null);
				},
				imageId, productId);
		if (found.isEmpty() || found.get(0) == null) {
			throw imageNotFound();
		}
		return found.get(0);
	}

	/** New order: every image id once; the first one becomes the main image. @throws ApiException 400 invalid_order */
	@Transactional
	public List<ImageResponse> reorder(UUID actorId, UUID productId, List<UUID> ids) {
		lockProduct(productId);
		List<UUID> before = list(productId).stream().map(ImageResponse::id).toList();
		if (ids == null || ids.size() != before.size() || !new HashSet<>(before).equals(new HashSet<>(ids))) {
			throw ApiException.badRequest("invalid_order", "The order is not valid",
					List.of("ids: every image id of this product, each once"));
		}
		if (!before.equals(ids)) {
			for (int i = 0; i < ids.size(); i++) {
				this.jdbc.update("UPDATE product_images SET position = ? WHERE id = ?", i + 1, ids.get(i));
			}
			touch(actorId, productId);
			this.auditLog.record(AuditAction.PRODUCT_IMAGES_REORDERED, actorId, ProductService.TARGET, productId,
					Map.of("ids", before), Map.of("ids", ids));
		}
		return list(productId);
	}

	/** Removes one image; the others move up. @throws ApiException 404 image_not_found */
	@Transactional
	public void remove(UUID actorId, UUID productId, UUID imageId) {
		lockProduct(productId);
		List<String> keys = this.jdbc.queryForList(
				"SELECT storage_key FROM product_images WHERE id = ? AND product_id = ?", String.class, imageId,
				productId);
		if (keys.isEmpty()) {
			throw imageNotFound();
		}
		this.jdbc.update("DELETE FROM product_images WHERE id = ?", imageId);
		List<UUID> rest = list(productId).stream().map(ImageResponse::id).toList();
		for (int i = 0; i < rest.size(); i++) {
			this.jdbc.update("UPDATE product_images SET position = ? WHERE id = ?", i + 1, rest.get(i));
		}
		touch(actorId, productId);
		this.auditLog.record(AuditAction.PRODUCT_IMAGE_REMOVED, actorId, ProductService.TARGET, productId,
				Map.of("imageId", imageId), null);
		ProductService.afterCommit(() -> this.storage.delete(keys.get(0)));
	}

	/**
	 * @return image/jpeg, image/png or image/webp
	 * @throws ApiException 413 file_too_large, 400 invalid_image
	 */
	public static String contentType(byte[] bytes) {
		if (bytes == null || bytes.length == 0) {
			throw invalidImage();
		}
		if (bytes.length > MAX_BYTES) {
			throw tooLarge();
		}
		if (startsWith(bytes, JPEG)) {
			return "image/jpeg";
		}
		if (startsWith(bytes, PNG)) {
			return "image/png";
		}
		if (bytes.length > 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
				&& bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
			return "image/webp";
		}
		throw invalidImage();
	}

	public static String extension(String contentType) {
		return switch (contentType) {
			case "image/jpeg" -> ".jpg";
			case "image/png" -> ".png";
			default -> ".webp";
		};
	}

	private static boolean startsWith(byte[] bytes, byte[] prefix) {
		if (bytes.length < prefix.length) {
			return false;
		}
		for (int i = 0; i < prefix.length; i++) {
			if (bytes[i] != prefix[i]) {
				return false;
			}
		}
		return true;
	}

	/** One change at a time per product (positions stay 1, 2, 3...). @throws ApiException 404 */
	private void lockProduct(UUID productId) {
		if (this.jdbc.queryForList("SELECT id FROM products WHERE id = ? FOR UPDATE", UUID.class, productId)
			.isEmpty()) {
			throw ProductService.notFound();
		}
	}

	private void touch(UUID actorId, UUID productId) {
		this.jdbc.update("UPDATE products SET updated_at = ?, updated_by = ? WHERE id = ?",
				Timestamp.from(this.clock.instant()), actorId, productId);
	}

	public static ApiException tooLarge() {
		return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "file_too_large", "The image is larger than 5 MB");
	}

	private static ApiException invalidImage() {
		return ApiException.badRequest("invalid_image", "Not a JPG, PNG or WebP", List.of("file: JPG, PNG or WebP"));
	}

	private static ApiException imageNotFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "image_not_found", "Image not found");
	}

	public record Image(String contentType, byte[] bytes) {
	}

}
