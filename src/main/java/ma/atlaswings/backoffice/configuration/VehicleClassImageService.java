package ma.atlaswings.backoffice.configuration;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.ProductImageService;
import ma.atlaswings.backoffice.storage.ImageDimensions;
import ma.atlaswings.backoffice.storage.ImageStorage;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Vehicle class images (design/vehicle-class-images): 0 to 10 per class, in order; the first is the
 * cover. Same rules and storage as product images: JPG, PNG or WebP (from the bytes, never the
 * name), 5 MB each, the bytes in the {@link ImageStorage}, the order and key in the database.
 */
@Service
public class VehicleClassImageService {

	public static final int MAX_IMAGES = 10;

	private final JdbcTemplate jdbc;

	private final ImageStorage storage;

	private final AuditLog auditLog;

	private final Clock clock;

	public VehicleClassImageService(JdbcTemplate jdbc, ImageStorage storage, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.storage = storage;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * Adds the images last, in the order given. All or nothing: one bad file and none is kept.
	 * @return the class's images
	 * @throws ApiException 404 vehicle_class_not_found, 400 invalid_image, 413 file_too_large, 409
	 * too_many_images
	 */
	@Transactional
	public List<ImageResponse> add(UUID actorId, UUID classId, List<byte[]> files) {
		lockClass(classId);
		if (files == null || files.isEmpty()) {
			throw ApiException.badRequest("invalid_image", "No image", List.of("files: at least one image"));
		}
		List<String> types = new ArrayList<>();
		for (byte[] bytes : files) {
			types.add(ProductImageService.contentType(bytes));
		}
		Integer count = this.jdbc.queryForObject(
				"SELECT count(*) FROM vehicle_class_images WHERE vehicle_class_id = ?", Integer.class, classId);
		if ((count != null ? count : 0) + files.size() > MAX_IMAGES) {
			throw new ApiException(HttpStatus.CONFLICT, "too_many_images",
					"A vehicle class can have " + MAX_IMAGES + " images at most");
		}
		Integer last = this.jdbc.queryForObject(
				"SELECT coalesce(max(position), 0) FROM vehicle_class_images WHERE vehicle_class_id = ?", Integer.class,
				classId);
		List<String> saved = new ArrayList<>();
		try {
			for (int i = 0; i < files.size(); i++) {
				byte[] bytes = files.get(i);
				String contentType = types.get(i);
				UUID id = UUID.randomUUID();
				String key = "vehicle-classes/" + classId + "/" + id + ProductImageService.extension(contentType);
				this.storage.save(key, bytes);
				saved.add(key);
				ImageDimensions.Size size = ImageDimensions.of(bytes, contentType);
				this.jdbc.update("""
						INSERT INTO vehicle_class_images (id, vehicle_class_id, position, content_type, size_bytes, width,
						       height, storage_key, created_at)
						VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, classId, last + 1 + i, contentType, bytes.length,
						(size != null) ? size.width() : null, (size != null) ? size.height() : null, key,
						Timestamp.from(this.clock.instant()));
				Map<String, Object> logged = new LinkedHashMap<>();
				logged.put("imageId", id);
				logged.put("contentType", contentType);
				logged.put("sizeBytes", bytes.length);
				this.auditLog.record(AuditAction.VEHICLE_CLASS_IMAGE_ADDED, actorId, VehicleClassService.TARGET, classId,
						null, logged);
			}
			touch(actorId, classId);
		}
		catch (RuntimeException ex) {
			saved.forEach(this.storage::delete);
			throw ex;
		}
		// A rolled-back transaction must not leave files behind.
		onRollback(() -> saved.forEach(this.storage::delete));
		return list(classId);
	}

	/** The images of one class, cover first. */
	@Transactional(readOnly = true)
	public List<ImageResponse> list(UUID classId) {
		return images(List.of(classId)).getOrDefault(classId, List.of());
	}

	/** The images of these classes, cover first, by class id. */
	@Transactional(readOnly = true)
	public Map<UUID, List<ImageResponse>> images(List<UUID> classIds) {
		Map<UUID, List<ImageResponse>> found = new LinkedHashMap<>();
		if (classIds.isEmpty()) {
			return found;
		}
		this.jdbc.query("""
				SELECT id, vehicle_class_id, content_type, size_bytes, width, height FROM vehicle_class_images
				WHERE vehicle_class_id = ANY (?) ORDER BY vehicle_class_id, position, id""", (rs) -> {
			UUID classId = rs.getObject("vehicle_class_id", UUID.class);
			UUID id = rs.getObject("id", UUID.class);
			found.computeIfAbsent(classId, (k) -> new ArrayList<>())
				.add(new ImageResponse(id, url(classId, id), rs.getObject("width", Integer.class),
						rs.getObject("height", Integer.class), rs.getInt("size_bytes"), rs.getString("content_type")));
		}, (Object) classIds.toArray(new UUID[0]));
		return found;
	}

	/**
	 * The bytes of one image.
	 * @param activeOnly true for the public URL: only images of classes that are on
	 * @throws ApiException 404 image_not_found
	 */
	@Transactional(readOnly = true)
	public ProductImageService.Image read(UUID classId, UUID imageId, boolean activeOnly) {
		List<ProductImageService.Image> found = this.jdbc.query("""
				SELECT i.content_type, i.storage_key FROM vehicle_class_images i
				JOIN vehicle_classes v ON v.id = i.vehicle_class_id
				WHERE i.id = ? AND i.vehicle_class_id = ? AND (v.active OR NOT ?)""", (rs, n) -> {
			String contentType = rs.getString("content_type");
			return this.storage.read(rs.getString("storage_key"))
				.map((bytes) -> new ProductImageService.Image(contentType, bytes))
				.orElse(null);
		}, imageId, classId, activeOnly);
		if (found.isEmpty() || found.get(0) == null) {
			throw imageNotFound();
		}
		return found.get(0);
	}

	/** New order: every image id once; the first becomes the cover. @throws ApiException 400 invalid_order */
	@Transactional
	public List<ImageResponse> reorder(UUID actorId, UUID classId, List<UUID> ids) {
		lockClass(classId);
		List<UUID> before = list(classId).stream().map(ImageResponse::id).toList();
		if (ids == null || ids.size() != before.size() || !new HashSet<>(before).equals(new HashSet<>(ids))) {
			throw ApiException.badRequest("invalid_order", "The order is not valid",
					List.of("ids: every image id of this vehicle class, each once"));
		}
		if (!before.equals(ids)) {
			for (int i = 0; i < ids.size(); i++) {
				this.jdbc.update("UPDATE vehicle_class_images SET position = ? WHERE id = ?", i + 1, ids.get(i));
			}
			touch(actorId, classId);
			this.auditLog.record(AuditAction.VEHICLE_CLASS_IMAGES_REORDERED, actorId, VehicleClassService.TARGET,
					classId, Map.of("ids", before), Map.of("ids", ids));
		}
		return list(classId);
	}

	/** Removes one image; the others move up. @throws ApiException 404 image_not_found */
	@Transactional
	public void remove(UUID actorId, UUID classId, UUID imageId) {
		lockClass(classId);
		List<String> keys = this.jdbc.queryForList(
				"SELECT storage_key FROM vehicle_class_images WHERE id = ? AND vehicle_class_id = ?", String.class,
				imageId, classId);
		if (keys.isEmpty()) {
			throw imageNotFound();
		}
		this.jdbc.update("DELETE FROM vehicle_class_images WHERE id = ?", imageId);
		List<UUID> rest = list(classId).stream().map(ImageResponse::id).toList();
		for (int i = 0; i < rest.size(); i++) {
			this.jdbc.update("UPDATE vehicle_class_images SET position = ? WHERE id = ?", i + 1, rest.get(i));
		}
		touch(actorId, classId);
		this.auditLog.record(AuditAction.VEHICLE_CLASS_IMAGE_REMOVED, actorId, VehicleClassService.TARGET, classId,
				Map.of("imageId", imageId), null);
		afterCommit(() -> this.storage.delete(keys.get(0)));
	}

	/** The storage keys of a class's images (the class is being deleted: the files go after the commit). */
	List<String> keys(UUID classId) {
		return this.jdbc.queryForList("SELECT storage_key FROM vehicle_class_images WHERE vehicle_class_id = ?",
				String.class, classId);
	}

	/** Deletes these files once the transaction has committed. */
	void deleteAfterCommit(List<String> keys) {
		afterCommit(() -> keys.forEach(this.storage::delete));
	}

	/** The back-office URL (needs the session cookie). */
	static String url(UUID classId, UUID imageId) {
		return "/api/config/vehicle-classes/" + classId + "/images/" + imageId;
	}

	private void lockClass(UUID classId) {
		if (this.jdbc.queryForList("SELECT id FROM vehicle_classes WHERE id = ? FOR UPDATE", UUID.class, classId)
			.isEmpty()) {
			throw VehicleClassService.notFound();
		}
	}

	private void touch(UUID actorId, UUID classId) {
		this.jdbc.update("UPDATE vehicle_classes SET updated_at = ?, updated_by = ? WHERE id = ?",
				Timestamp.from(this.clock.instant()), actorId, classId);
	}

	private static void afterCommit(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					action.run();
				}
			});
		}
		else {
			action.run();
		}
	}

	private static void onRollback(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					if (status == STATUS_ROLLED_BACK) {
						action.run();
					}
				}
			});
		}
	}

	private static ApiException imageNotFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "image_not_found", "Image not found");
	}

	/**
	 * One image, cover first in a list.
	 * @param url the back-office URL (session cookie); the public one is /api/public/vehicle-classes/{id}/images/{imageId}
	 * @param width null when the header can't be read
	 */
	public record ImageResponse(UUID id, String url, Integer width, Integer height, int sizeBytes,
			String contentType) {
	}

}
