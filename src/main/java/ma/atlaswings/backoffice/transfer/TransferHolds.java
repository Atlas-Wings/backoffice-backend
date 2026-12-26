package ma.atlaswings.backoffice.transfer;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The transfer form's holds (design/transfer-hold-pay/contract.md): the booking form's hold life (ACTIVE, RELEASED,
 * EXPIRED, CONVERTED; at most 2 ACTIVE per visitor) for a quote: its trip, car, promo and price. No seats: day-trip
 * availability never sees them.
 */
@Component
public class TransferHolds {

	private static final Logger logger = LoggerFactory.getLogger(TransferHolds.class);

	/** At most this many ACTIVE holds per visitor (hashed IP + browser), as the booking form. */
	static final int MAX_PER_VISITOR = 2;

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final SecureRandom random = new SecureRandom();

	public TransferHolds(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/** One hold as stored. tripKey and price are JSON text. */
	record Hold(UUID id, String token, UUID brandId, String tripKey, UUID vehicleClassId, String price, String status,
			Instant expiresAt) {

		boolean activeAt(Instant now) {
			return "ACTIVE".equals(this.status) && this.expiresAt.isAfter(now);
		}

		String statusAt(Instant now) {
			return ("ACTIVE".equals(this.status) && !this.expiresAt.isAfter(now)) ? "EXPIRED" : this.status;
		}

	}

	/** One lock per visitor: two holds made at once can't both pass the limit. */
	void lockVisitor(String visitor) {
		this.jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class,
				"transfer-holds:" + visitor);
	}

	Hold find(String token) {
		if (token == null || token.isBlank() || token.length() > 64) {
			return null;
		}
		List<Hold> found = this.jdbc.query("""
				SELECT id, token, brand_id, trip_key::text AS trip_key, vehicle_class_id, price::text AS price, status,
				       expires_at FROM transfer_holds WHERE token = ?""", (rs, n) -> new Hold(
				rs.getObject("id", UUID.class), rs.getString("token"), rs.getObject("brand_id", UUID.class),
				rs.getString("trip_key"), rs.getObject("vehicle_class_id", UUID.class), rs.getString("price"),
				rs.getString("status"), rs.getTimestamp("expires_at").toInstant()), token.strip());
		return found.isEmpty() ? null : found.get(0);
	}

	int activeFor(String visitor) {
		Integer count = this.jdbc.queryForObject("""
				SELECT count(*) FROM transfer_holds WHERE visitor = ? AND status = 'ACTIVE' AND expires_at > ?""",
				Integer.class, visitor, Timestamp.from(this.clock.instant()));
		return (count != null) ? count : 0;
	}

	/** @return the new hold's token */
	String create(UUID brandId, String tripKey, UUID vehicleClassId, String price, String visitor, Instant expiresAt) {
		byte[] bytes = new byte[32];
		this.random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		this.jdbc.update("""
				INSERT INTO transfer_holds (id, token, brand_id, trip_key, vehicle_class_id, price, visitor, status,
				                            expires_at, created_at)
				VALUES (?, ?, ?, ?::jsonb, ?, ?::jsonb, ?, 'ACTIVE', ?, ?)""", UUID.randomUUID(), token, brandId, tripKey,
				vehicleClassId, price, visitor, Timestamp.from(expiresAt), Timestamp.from(this.clock.instant()));
		return token;
	}

	/** ACTIVE → RELEASED. Anything else: nothing. */
	boolean release(String token) {
		if (token == null || token.isBlank() || token.length() > 64) {
			return false;
		}
		return this.jdbc.update("UPDATE transfer_holds SET status = 'RELEASED' WHERE token = ? AND status = 'ACTIVE'",
				token.strip()) > 0;
	}

	/** ACTIVE → CONVERTED: the bookings were made with it (the outbound leg). */
	void convert(String token, UUID bookingId) {
		this.jdbc.update("""
				UPDATE transfer_holds SET status = 'CONVERTED', booking_id = ? WHERE token = ? AND status = 'ACTIVE'""",
				bookingId, token);
	}

	/** Every 30 s: ACTIVE holds past their time → EXPIRED. */
	@Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
	public void expire() {
		int n = this.jdbc.update("UPDATE transfer_holds SET status = 'EXPIRED' WHERE status = 'ACTIVE' AND expires_at <= ?",
				Timestamp.from(this.clock.instant()));
		if (n > 0) {
			logger.debug("Transfer holds: {} expired", n);
		}
	}

}
