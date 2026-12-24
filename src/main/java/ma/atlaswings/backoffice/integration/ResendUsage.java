package ma.atlaswings.backoffice.integration;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.mail.ResendUsageListener;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Resend card's "N emails left" (batch 24). Resend has no usage API: each send's response says how many emails
 * were USED this month (and today, on the free plan). The last counts and their time are kept in the database
 * (they survive a restart); the owner sets the plan's limits on the card. A new UTC day or month starts from 0. A
 * send refused with a quota error shows "quota reached" until the day (daily) or month (monthly) ends.
 */
@Component
public class ResendUsage implements ResendUsageListener {

	private static final Logger logger = LoggerFactory.getLogger(ResendUsage.class);

	static final int MAX_LIMIT = 100_000_000;

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	public ResendUsage(JdbcTemplate jdbc, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/**
	 * What the card shows. Before the first counted send: used, left and asOf are null.
	 * @param dailyLimit null = no daily limit (paid plans): nothing is shown for today
	 * @param dailyLeft null when there is no daily limit or Resend sent no daily count
	 * @param asOf when Resend last gave the counts
	 * @param quotaReached "daily" or "monthly" when a send was refused for it (today / this month), else absent
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Usage(Integer dailyLimit, int monthlyLimit, Integer dailyUsed, Integer monthlyUsed, Integer dailyLeft,
			Integer monthlyLeft, Instant asOf, String quotaReached) {
	}

	public record LimitsRequest(Integer dailyLimit, Integer monthlyLimit) {
	}

	private record Row(Integer dailyLimit, int monthlyLimit, Integer dailyUsed, Integer monthlyUsed, Instant usedAt,
			String quotaReached, Instant quotaAt) {
	}

	@Override
	public void used(Integer daily, Integer monthly) {
		try {
			this.jdbc.update("""
					UPDATE resend_usage SET daily_used = ?, monthly_used = ?, used_at = ?, quota_reached = NULL,
					       quota_at = NULL WHERE id = 1""", daily, monthly, Timestamp.from(this.clock.instant()));
		}
		catch (RuntimeException ex) {
			logger.warn("Resend usage could not be saved ({})", ex.getClass().getSimpleName());
		}
	}

	@Override
	public void quotaReached(String which) {
		try {
			this.jdbc.update("UPDATE resend_usage SET quota_reached = ?, quota_at = ? WHERE id = 1", which,
					Timestamp.from(this.clock.instant()));
		}
		catch (RuntimeException ex) {
			logger.warn("Resend quota state could not be saved ({})", ex.getClass().getSimpleName());
		}
	}

	public Usage usage() {
		Row r = row();
		Instant now = this.clock.instant();
		LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
		YearMonth month = YearMonth.from(today);
		Integer monthlyUsed = null;
		Integer dailyUsed = null;
		if (r.usedAt() != null) {
			LocalDate day = LocalDate.ofInstant(r.usedAt(), ZoneOffset.UTC);
			monthlyUsed = YearMonth.from(day).equals(month) ? r.monthlyUsed() : Integer.valueOf(0);
			if (r.dailyLimit() != null && r.dailyUsed() != null) {
				dailyUsed = day.equals(today) ? r.dailyUsed() : Integer.valueOf(0);
			}
		}
		String reached = null;
		if (r.quotaReached() != null && r.quotaAt() != null) {
			LocalDate day = LocalDate.ofInstant(r.quotaAt(), ZoneOffset.UTC);
			boolean still = "daily".equals(r.quotaReached()) ? day.equals(today) : YearMonth.from(day).equals(month);
			reached = still ? r.quotaReached() : null;
		}
		return new Usage(r.dailyLimit(), r.monthlyLimit(), dailyUsed, monthlyUsed,
				(dailyUsed != null) ? Math.max(0, r.dailyLimit() - dailyUsed) : null,
				(monthlyUsed != null) ? Math.max(0, r.monthlyLimit() - monthlyUsed) : null, r.usedAt(), reached);
	}

	/**
	 * The plan's limits (no password: nothing secret).
	 * @throws ApiException 400 invalid_limits
	 */
	@Transactional
	public void setLimits(UUID actorId, LimitsRequest body) {
		List<String> reasons = new ArrayList<>();
		Integer daily = (body != null) ? body.dailyLimit() : null;
		Integer monthly = (body != null) ? body.monthlyLimit() : null;
		if (daily != null && (daily < 1 || daily > MAX_LIMIT)) {
			reasons.add("dailyLimit: empty, or 1 to " + MAX_LIMIT);
		}
		if (monthly == null || monthly < 1 || monthly > MAX_LIMIT) {
			reasons.add("monthlyLimit: 1 to " + MAX_LIMIT);
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_limits", "Some fields need a fix", reasons);
		}
		Row before = row();
		this.jdbc.update("""
				UPDATE resend_usage SET daily_limit = ?, monthly_limit = ?, updated_at = ?, updated_by = ?
				WHERE id = 1""", daily, monthly, Timestamp.from(this.clock.instant()), actorId);
		if (!java.util.Objects.equals(before.dailyLimit(), daily) || before.monthlyLimit() != monthly) {
			this.auditLog.record(AuditAction.INTEGRATION_LIMITS_CHANGED, actorId, "INTEGRATION_SERVICE", "resend",
					limits(before.dailyLimit(), before.monthlyLimit()), limits(daily, monthly));
		}
	}

	private static Map<String, Object> limits(Integer daily, int monthly) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("dailyLimit", daily);
		m.put("monthlyLimit", monthly);
		return m;
	}

	private Row row() {
		return this.jdbc.queryForObject("""
				SELECT daily_limit, monthly_limit, daily_used, monthly_used, used_at, quota_reached, quota_at
				FROM resend_usage WHERE id = 1""", (rs, n) -> new Row((Integer) rs.getObject("daily_limit"),
				rs.getInt("monthly_limit"), (Integer) rs.getObject("daily_used"), (Integer) rs.getObject("monthly_used"),
				instant(rs.getTimestamp("used_at")), rs.getString("quota_reached"), instant(rs.getTimestamp("quota_at"))));
	}

	private static Instant instant(Timestamp t) {
		return (t != null) ? t.toInstant() : null;
	}

}
