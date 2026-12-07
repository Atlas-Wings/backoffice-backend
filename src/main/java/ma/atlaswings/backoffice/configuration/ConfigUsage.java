package ma.atlaswings.backoffice.configuration;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * How much each configuration item is used. Products are counted (Module 3); requests
 * (Module 4) do not exist yet, so those counts are 0 until that module fills them in. Nothing in
 * Configuration is ever deleted (owner decision): items are only deactivated.
 */
@Component
public class ConfigUsage {

	private final JdbcTemplate jdbc;

	public ConfigUsage(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Products in this category itself (Module 3), not counting its sub-categories. */
	public long productCount(UUID categoryId) {
		Long count = this.jdbc.queryForObject("SELECT count(*) FROM products WHERE category_id = ?", Long.class,
				categoryId);
		return (count != null) ? count : 0;
	}

	/** Requests that came from this brand (Module 4). */
	public long requestCount(UUID brandId) {
		return 0;
	}

	/**
	 * Booking requests from this brand per quarter of a year (Q1 Jan-Mar ... Q4 Oct-Dec, days in
	 * Africa/Casablanca). Module 4 fills this in; zeros until then.
	 */
	public long[] requestsPerQuarter(UUID brandId, int year) {
		return new long[4];
	}

	/** Requests from this channel in the last 30 days (Module 4). */
	public long requestCount30d(UUID channelId) {
		return 0;
	}

}
