package ma.atlaswings.backoffice.workspace;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import javax.imageio.ImageIO;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.configuration.LogoFiles;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The workspace favicon (owner, 2026-12-11): one for the whole workspace, set by the OWNER, seen
 * by everyone (browser tab, login page). PNG, SVG, ICO or WebP, 512 KB at most; the type comes
 * from the bytes. An SVG with scripts, event handlers or links is refused (and it is served with a
 * sandbox CSP). A PNG that is not 256 x 256 is centre-cropped to a square and resized to 256 x 256;
 * the other types are kept as they are. The bytes are in the database (workspace_settings,
 * since V27), saved in the same transaction as the type and the version.
 */
@Service
public class FaviconService {

	static final String TARGET = "WORKSPACE";

	static final int SIZE = 256;

	private static final String VERSION_LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789";

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	private final SecureRandom random = new SecureRandom();

	public FaviconService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/** The favicon URL with its version, or null when none is set. */
	@Transactional(readOnly = true)
	public String url() {
		return current().map((f) -> "/api/public/favicon?v=" + f.version()).orElse(null);
	}

	/**
	 * Sets (or replaces) the favicon.
	 * @throws ApiException 413 file_too_large, 400 invalid_favicon
	 */
	@Transactional
	public Favicon set(UUID actorId, byte[] bytes) {
		String contentType = check(bytes);
		byte[] stored = "image/png".equals(contentType) ? squarePng(bytes) : bytes;
		Optional<Stored> before = lockAndRead();
		String version = version();
		this.jdbc.update("""
				UPDATE workspace_settings SET favicon_bytes = ?, favicon_key = NULL, favicon_content_type = ?,
				       favicon_size_bytes = ?, favicon_version = ?, updated_at = ?, updated_by = ? WHERE id = 1""",
				stored, contentType, stored.length, version, Timestamp.from(this.clock.instant()), actorId);
		this.auditLog.record(AuditAction.FAVICON_CHANGED, actorId, TARGET, null,
				before.map(FaviconService::logged).orElse(null),
				Map.of("contentType", contentType, "sizeBytes", stored.length, "version", version));
		return new Favicon(contentType, stored.length, "/api/public/favicon?v=" + version);
	}

	/** Removes the favicon (the frontend shows the default icon). Nothing to remove: no error. */
	@Transactional
	public void remove(UUID actorId) {
		Optional<Stored> before = lockAndRead();
		if (before.isEmpty()) {
			return;
		}
		this.jdbc.update("""
				UPDATE workspace_settings SET favicon_bytes = NULL, favicon_key = NULL, favicon_content_type = NULL,
				       favicon_size_bytes = NULL, favicon_version = NULL, updated_at = ?, updated_by = ? WHERE id = 1""",
				Timestamp.from(this.clock.instant()), actorId);
		this.auditLog.record(AuditAction.FAVICON_REMOVED, actorId, TARGET, null, logged(before.get()), null);
	}

	/** The bytes, for GET /api/public/favicon. Empty when none is set (or the file is gone). */
	@Transactional(readOnly = true)
	public Optional<Image> image() {
		return this.jdbc.query("""
				SELECT favicon_content_type, favicon_version, favicon_bytes FROM workspace_settings
				WHERE id = 1 AND favicon_bytes IS NOT NULL""", (rs, n) -> new Image(rs.getString("favicon_content_type"),
				rs.getString("favicon_version"), rs.getBytes("favicon_bytes")))
			.stream()
			.findFirst();
	}

	/**
	 * PNG, SVG (safe), ICO or WebP.
	 * @throws ApiException 413 file_too_large, 400 invalid_favicon
	 */
	static String check(byte[] bytes) {
		String type;
		try {
			type = LogoFiles.check(bytes);
		}
		catch (ApiException ex) {
			if (ex.getStatus() == HttpStatus.PAYLOAD_TOO_LARGE) {
				throw ex;
			}
			throw invalid(ex.getReasons());
		}
		if ("image/jpeg".equals(type)) {
			throw invalid(List.of("file: PNG, SVG, ICO or WebP only"));
		}
		return type;
	}

	/** A 256 x 256 PNG: centre-cropped to a square, then resized. Kept as it is when it can't be read. */
	static byte[] squarePng(byte[] bytes) {
		try {
			BufferedImage source = ImageIO.read(new ByteArrayInputStream(bytes));
			if (source == null || (source.getWidth() == SIZE && source.getHeight() == SIZE)) {
				return bytes;
			}
			int side = Math.min(source.getWidth(), source.getHeight());
			BufferedImage square = source.getSubimage((source.getWidth() - side) / 2, (source.getHeight() - side) / 2,
					side, side);
			BufferedImage out = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
			Graphics2D g = out.createGraphics();
			g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
			g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
			g.drawImage(square, 0, 0, SIZE, SIZE, null);
			g.dispose();
			ByteArrayOutputStream png = new ByteArrayOutputStream();
			ImageIO.write(out, "png", png);
			return png.toByteArray();
		}
		catch (IOException | RuntimeException ex) {
			return bytes;
		}
	}

	private Optional<Stored> current() {
		return this.jdbc.query("""
				SELECT favicon_content_type, favicon_size_bytes, favicon_version FROM workspace_settings
				WHERE id = 1 AND favicon_bytes IS NOT NULL""", (rs, n) -> new Stored(rs.getString("favicon_content_type"),
				rs.getInt("favicon_size_bytes"), rs.getString("favicon_version")))
			.stream()
			.findFirst();
	}

	private Optional<Stored> lockAndRead() {
		this.jdbc.queryForList("SELECT id FROM workspace_settings WHERE id = 1 FOR UPDATE", Integer.class);
		return current();
	}

	private String version() {
		StringBuilder version = new StringBuilder();
		for (int i = 0; i < 10; i++) {
			version.append(VERSION_LETTERS.charAt(this.random.nextInt(VERSION_LETTERS.length())));
		}
		return version.toString();
	}

	private static Map<String, Object> logged(Stored s) {
		return Map.of("contentType", s.contentType(), "sizeBytes", s.sizeBytes(), "version", s.version());
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_favicon", "The favicon is not valid",
				(reasons != null && !reasons.isEmpty()) ? reasons : List.of("file: PNG, SVG, ICO or WebP only"));
	}

	private record Stored(String contentType, int sizeBytes, String version) {
	}

	/** @param url the public URL with its version */
	public record Favicon(String contentType, int sizeBytes, String url) {
	}

	public record Image(String contentType, String version, byte[] bytes) {
	}

}
