package ma.atlaswings.backoffice.configuration;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * How much each configuration item is used: products (Module 3) and booking requests (Module 4,
 * cancelled ones too). Nothing in Configuration is ever deleted (owner decision): items are only
 * deactivated.
 */
@Component
public class ConfigUsage {

	/** Business days and months (the API stays UTC). */
	private static final String ZONE = "Africa/Casablanca";

	private final JdbcTemplate jdbc;

	public ConfigUsage(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Products in this category itself (Module 3), not counting its sub-categories. */
	public long productCount(UUID categoryId) {
		return count("SELECT count(*) FROM products WHERE category_id = ?", categoryId);
	}

	/** Requests that came from this brand's form (Module 4). */
	public long requestCount(UUID brandId) {
		return count("SELECT count(*) FROM bookings WHERE brand_id = ?", brandId);
	}

	/**
	 * Booking requests from this brand per quarter of a year (Q1 Jan-Mar ... Q4 Oct-Dec), by the
	 * day they were received in Africa/Casablanca.
	 */
	public long[] requestsPerQuarter(UUID brandId, int year) {
		long[] quarters = new long[4];
		this.jdbc.query("""
				SELECT extract(quarter FROM created_at AT TIME ZONE ?)::int AS q, count(*) AS n FROM bookings
				WHERE brand_id = ? AND extract(year FROM created_at AT TIME ZONE ?)::int = ?
				GROUP BY 1""", (rs) -> {
			quarters[rs.getInt("q") - 1] = rs.getLong("n");
		}, ZONE, brandId, ZONE, year);
		return quarters;
	}

	/** Requests from this channel in the last 30 days. */
	public long requestCount30d(UUID channelId) {
		return count("SELECT count(*) FROM bookings WHERE channel_id = ? AND created_at > now() - interval '30 days'",
				channelId);
	}

	private long count(String sql, UUID id) {
		Long count = this.jdbc.queryForObject(sql, Long.class, id);
		return (count != null) ? count : 0;
	}

}
