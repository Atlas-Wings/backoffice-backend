package ma.atlaswings.backoffice.product;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * How much each product is used, from the bookings (Module 4). A booking copies the product's
 * prices, payment rule and extras when it is made (PRD-23, PRD-27), so changing a product never
 * changes bookings already received.
 */
@Component
public class ProductUsage {

	private final JdbcTemplate jdbc;

	private final String zone;

	private final java.time.Clock clock;

	public ProductUsage(JdbcTemplate jdbc, @Value("${app.time-zone}") String timeZone, java.time.Clock clock) {
		this.clock = clock;
		this.jdbc = jdbc;
		this.zone = ZoneId.of(timeZone).getId();
	}

	/** Every booking of this product, cancelled ones too (owner). A product with bookings can't be deleted. */
	public long requestCount(UUID productId) {
		Long count = this.jdbc.queryForObject("SELECT count(*) FROM bookings WHERE product_id = ?", Long.class,
				productId);
		return (count != null) ? count : 0;
	}

	/**
	 * Bookings of this product per month of a year, by the day they were received (January first,
	 * days in Africa/Casablanca), for the Requests chart of the list.
	 */
	public long[] requestsPerMonth(UUID productId, int year) {
		long[] months = new long[12];
		this.jdbc.query("""
				SELECT extract(month FROM created_at AT TIME ZONE ?)::int AS m, count(*) AS n FROM bookings
				WHERE product_id = ? AND extract(year FROM created_at AT TIME ZONE ?)::int = ?
				GROUP BY 1""", (rs) -> {
			months[rs.getInt("m") - 1] = rs.getLong("n");
		}, this.zone, productId, this.zone, year);
		return months;
	}

	/**
	 * Bookings and seats taken per day by one option, from {@code from} to {@code to} included.
	 * Every booking except cancelled ones takes its seats (in its own option only, V34).
	 */
	public Map<LocalDate, Taken> taken(UUID productId, UUID optionId, LocalDate from, LocalDate to) {
		Map<LocalDate, Taken> taken = new HashMap<>();
		this.jdbc.query("""
				SELECT trip_date, count(*) AS n, sum(seats) AS s FROM bookings
				WHERE product_id = ? AND option_id = ? AND trip_date BETWEEN ? AND ? AND status <> 'CANCELLED'
				GROUP BY trip_date""", (rs) -> {
			taken.put(rs.getDate("trip_date").toLocalDate(), new Taken(rs.getInt("n"), rs.getInt("s")));
		}, productId, optionId, Date.valueOf(from), Date.valueOf(to));
		// Batch 16: the ACTIVE spot holds take their seats too (not the caller's own, see HoldScope).
		this.jdbc.query("""
				SELECT trip_date, sum(seats) AS s FROM booking_holds
				WHERE product_id = ? AND option_id = ? AND trip_date BETWEEN ? AND ? AND status = 'ACTIVE'
				  AND expires_at > ? AND token <> ?
				GROUP BY trip_date""", (rs) -> {
			LocalDate day = rs.getDate("trip_date").toLocalDate();
			Taken t = taken.getOrDefault(day, new Taken(0, 0));
			taken.put(day, new Taken(t.reservations(), t.seats() + rs.getInt("s")));
		}, productId, optionId, Date.valueOf(from), Date.valueOf(to),
				java.sql.Timestamp.from(this.clock.instant()), HoldScope.mine());
		return taken;
	}

	/** @param seats people counted in seats (infants only if the form settings say so) */
	public record Taken(int reservations, int seats) {
	}

}
