package ma.atlaswings.backoffice.audit;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.Devices;
import ma.atlaswings.backoffice.user.User;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sign-in activity of one user, per day in Africa/Casablanca time, from the action log.
 * <ul>
 * <li>ok = {@code LOGIN_SUCCESS} (a full login, after the 2FA step when there is one)</li>
 * <li>failed = {@code LOGIN_FAILED} (wrong password or code), {@code ACCOUNT_LOCKED} (the
 * wrong try that locked the account) and {@code LOGIN_BLOCKED} (a try while locked)</li>
 * </ul>
 * Uses the {@code audit_log_actor_idx (actor_id, created_at)} index: one user's rows only.
 */
@Service
public class SignInActivity {

	public static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");

	/** Max range, both days included. */
	public static final int MAX_DAYS = 366;

	static final List<String> FAILED_ACTIONS = List.of(AuditAction.LOGIN_FAILED.name(),
			AuditAction.ACCOUNT_LOCKED.name(), AuditAction.LOGIN_BLOCKED.name());

	private final JdbcTemplate jdbc;

	public SignInActivity(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * @param from first day (Africa/Casablanca), required
	 * @param to last day, included, required; at most {@link #MAX_DAYS} days after from
	 * @throws ApiException 400 {@code invalid_range}
	 */
	@Transactional(readOnly = true)
	public SignInActivityResponse of(User user, String from, String to) {
		LocalDate first = day(from, "from");
		LocalDate last = day(to, "to");
		if (last.isBefore(first) || ChronoUnit.DAYS.between(first, last) + 1 > MAX_DAYS) {
			throw invalidRange("to must be on or after from, at most " + MAX_DAYS + " days in all");
		}
		Instant start = first.atStartOfDay(ZONE).toInstant();
		Instant end = last.plusDays(1).atStartOfDay(ZONE).toInstant();

		// Days are counted here, in Java's Africa/Casablanca rules, so the result does not depend
		// on the database session time zone. One user, one year at most: a small number of rows.
		Map<LocalDate, long[]> counts = new TreeMap<>();
		this.jdbc.query("""
				SELECT created_at, action FROM audit_log
				WHERE actor_id = ? AND created_at >= ? AND created_at < ?
				  AND action IN ('LOGIN_SUCCESS', ?, ?, ?)""", (RowCallbackHandler) (row) -> {
			LocalDate day = LocalDate.ofInstant(row.getTimestamp("created_at").toInstant(), ZONE);
			long[] okAndFailed = counts.computeIfAbsent(day, (key) -> new long[2]);
			okAndFailed["LOGIN_SUCCESS".equals(row.getString("action")) ? 0 : 1]++;
		}, user.getId(), Timestamp.from(start), Timestamp.from(end), FAILED_ACTIONS.get(0), FAILED_ACTIONS.get(1),
				FAILED_ACTIONS.get(2));
		List<SignInActivityResponse.Day> days = counts.entrySet()
			.stream()
			.map((entry) -> new SignInActivityResponse.Day(entry.getKey(), entry.getValue()[0], entry.getValue()[1]))
			.toList();

		long daysWithSignIn = days.stream().filter((day) -> day.ok() > 0).count();
		long signIns = days.stream().mapToLong(SignInActivityResponse.Day::ok).sum();
		long failed = days.stream().mapToLong(SignInActivityResponse.Day::failed).sum();

		Instant joinedAt = (user.getActivatedAt() != null) ? user.getActivatedAt() : user.getCreatedAt();
		return new SignInActivityResponse(first, last, days,
				new SignInActivityResponse.Totals(daysWithSignIn, signIns, failed), lastSignIn(user.getId()), joinedAt);
	}

	/** The latest sign-in ever (not only in the range), or null. */
	private SignInActivityResponse.Last lastSignIn(UUID userId) {
		return this.jdbc.query("""
				SELECT created_at, client_ip, user_agent FROM audit_log
				WHERE actor_id = ? AND action = 'LOGIN_SUCCESS'
				ORDER BY created_at DESC, id DESC LIMIT 1""", (row, n) -> {
			String userAgent = row.getString("user_agent");
			return new SignInActivityResponse.Last(row.getTimestamp("created_at").toInstant(),
					Devices.describe(userAgent), userAgent, row.getString("client_ip"));
		}, userId).stream().findFirst().orElse(null);
	}

	private static LocalDate day(String value, String name) {
		if (value == null || value.isBlank()) {
			throw invalidRange(name + " is required (YYYY-MM-DD)");
		}
		try {
			return LocalDate.parse(value.trim());
		}
		catch (RuntimeException ex) {
			throw invalidRange(name + " must be a date like 2026-01-31");
		}
	}

	private static ApiException invalidRange(String reason) {
		return ApiException.badRequest("invalid_range", "The date range is not valid", List.of(reason));
	}

}
