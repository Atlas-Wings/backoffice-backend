package ma.atlaswings.backoffice.configuration;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

/**
 * Brand logos, kept in the database ({@code brand_logos.bytes}): they are small (512 KB at
 * most), so a backup of the database is enough, and there is no file volume to manage.
 */
@Component
public class BrandLogos {

	private final JdbcTemplate jdbc;

	public BrandLogos(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void put(UUID brandId, String contentType, byte[] bytes, Instant now) {
		this.jdbc.update("""
				INSERT INTO brand_logos (brand_id, content_type, bytes, updated_at) VALUES (?, ?, ?, ?)
				ON CONFLICT (brand_id) DO UPDATE SET content_type = EXCLUDED.content_type, bytes = EXCLUDED.bytes,
				                                     updated_at = EXCLUDED.updated_at""",
				brandId, contentType, bytes, Timestamp.from(now));
	}

	/** @return true if there was a logo */
	public boolean delete(UUID brandId) {
		return this.jdbc.update("DELETE FROM brand_logos WHERE brand_id = ?", brandId) > 0;
	}

	public Optional<Logo> find(UUID brandId) {
		return this.jdbc
			.query("SELECT content_type, bytes, updated_at FROM brand_logos WHERE brand_id = ?",
					(row, n) -> new Logo(row.getString("content_type"), row.getBytes("bytes"),
							row.getTimestamp("updated_at").toInstant()),
					brandId)
			.stream()
			.findFirst();
	}

	/** When each brand's logo last changed (brands without a logo are not in the map). */
	public Map<UUID, Instant> versions() {
		Map<UUID, Instant> versions = new HashMap<>();
		this.jdbc.query("SELECT brand_id, updated_at FROM brand_logos", (RowCallbackHandler) (row) -> versions
			.put(row.getObject("brand_id", UUID.class), row.getTimestamp("updated_at").toInstant()));
		return versions;
	}

	public record Logo(String contentType, byte[] bytes, Instant updatedAt) {
	}

}
