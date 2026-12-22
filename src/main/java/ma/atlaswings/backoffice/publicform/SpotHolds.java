package ma.atlaswings.backoffice.publicform;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batch 16 (design/batch-16/spot-hold-contract.md): the booking form's spot holds. An ACTIVE hold not past its
 * expires_at takes its seats in every seat count (ProductUsage, BookingService), except for its own customer.
 */
@Component
public class SpotHolds {

	private static final Logger logger = LoggerFactory.getLogger(SpotHolds.class);

	/** At most this many ACTIVE holds per visitor (hashed IP + browser). */
	static final int MAX_PER_VISITOR = 2;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final SecureRandom random = new SecureRandom();

	public SpotHolds(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** One hold as stored. */
	public record Hold(UUID id, String token, UUID brandId, UUID productId, UUID optionId, LocalDate date, String time,
			Map<String, Integer> tickets, int seats, String visitor, String status, Instant expiresAt) {

		/** ACTIVE and not past its time. */
		boolean activeAt(Instant now) {
			return "ACTIVE".equals(this.status) && this.expiresAt.isAfter(now);
		}

		/** What the GET answers: an ACTIVE hold past its time is EXPIRED (the job writes it a moment later). */
		String statusAt(Instant now) {
			return ("ACTIVE".equals(this.status) && !this.expiresAt.isAfter(now)) ? "EXPIRED" : this.status;
		}

	}

	/** One lock per option and day: holds and form bookings for the same spots wait for each other. */
	void lockDay(UUID productId, UUID optionId, LocalDate date) {
		this.jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class,
				"spots:" + productId + ":" + optionId + ":" + date);
	}

	Hold find(String token) {
		if (token == null || token.isBlank() || token.length() > 64) {
			return null;
		}
		List<Hold> found = this.jdbc.query("""
				SELECT id, token, brand_id, product_id, option_id, trip_date, start_time, tickets::text AS tickets, seats,
				       visitor, status, expires_at FROM booking_holds WHERE token = ?""", (rs, n) -> new Hold(
				rs.getObject("id", UUID.class), rs.getString("token"), rs.getObject("brand_id", UUID.class),
				rs.getObject("product_id", UUID.class), rs.getObject("option_id", UUID.class),
				rs.getDate("trip_date").toLocalDate(), rs.getString("start_time"), tickets(rs.getString("tickets")),
				rs.getInt("seats"), rs.getString("visitor"), rs.getString("status"),
				rs.getTimestamp("expires_at").toInstant()), token.strip());
		return found.isEmpty() ? null : found.get(0);
	}

	/** The visitor's ACTIVE holds not past their time. */
	int activeFor(String visitor) {
		Integer count = this.jdbc.queryForObject("""
				SELECT count(*) FROM booking_holds WHERE visitor = ? AND status = 'ACTIVE' AND expires_at > ?""",
				Integer.class, visitor, Timestamp.from(this.clock.instant()));
		return (count != null) ? count : 0;
	}

	/** @return the new hold's token */
	String create(UUID brandId, UUID productId, UUID optionId, LocalDate date, String time,
			Map<String, Integer> tickets, int seats, String visitor, Instant expiresAt) {
		byte[] bytes = new byte[32];
		this.random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		this.jdbc.update("""
				INSERT INTO booking_holds (id, token, brand_id, product_id, option_id, trip_date, start_time, tickets,
				                           seats, visitor, status, expires_at, created_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, 'ACTIVE', ?, ?)""", UUID.randomUUID(), token, brandId,
				productId, optionId, java.sql.Date.valueOf(date), time, JSON.writeValueAsString(tickets), seats, visitor,
				Timestamp.from(expiresAt), Timestamp.from(this.clock.instant()));
		return token;
	}

	/** ACTIVE → RELEASED (the customer changed their choice or left). Anything else: nothing. */
	boolean release(String token) {
		if (token == null || token.isBlank() || token.length() > 64) {
			return false;
		}
		return this.jdbc.update("UPDATE booking_holds SET status = 'RELEASED' WHERE token = ? AND status = 'ACTIVE'",
				token.strip()) > 0;
	}

	/** ACTIVE → CONVERTED: the booking was made with it. */
	void convert(String token, UUID bookingId) {
		this.jdbc.update("""
				UPDATE booking_holds SET status = 'CONVERTED', booking_id = ? WHERE token = ? AND status = 'ACTIVE'""",
				bookingId, token);
	}

	/** Every 30 s: ACTIVE holds past their time → EXPIRED (they already stopped counting at expires_at). */
	@Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
	public void expire() {
		int n = this.jdbc.update("UPDATE booking_holds SET status = 'EXPIRED' WHERE status = 'ACTIVE' AND expires_at <= ?",
				Timestamp.from(this.clock.instant()));
		if (n > 0) {
			logger.debug("Spot holds: {} expired", n);
		}
	}

	private static Map<String, Integer> tickets(String json) {
		Map<String, Integer> tickets = new java.util.LinkedHashMap<>();
		Map<?, ?> raw = JSON.readValue(json, Map.class);
		raw.forEach((k, v) -> tickets.put(String.valueOf(k), (v instanceof Number n) ? n.intValue() : 0));
		return tickets;
	}

}
