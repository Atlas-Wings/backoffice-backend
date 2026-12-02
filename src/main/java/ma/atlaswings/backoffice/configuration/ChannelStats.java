package ma.atlaswings.backoffice.configuration;

import java.sql.Date;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.common.ApiException;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Visits and requests per channel for a date range (days in Africa/Casablanca, as stored in
 * {@code channel_visits_daily}). The series has every bucket of the range (0 when empty):
 * one per day, or one per week (Monday to Sunday) when the range is over
 * {@link #DAILY_MAX_DAYS} days.
 */
@Service
public class ChannelStats {

	/** Up to this many days: one point per day. More: one point per week. */
	public static final int DAILY_MAX_DAYS = 90;

	/** Max range, both days included. */
	public static final int MAX_DAYS = 366;

	private final JdbcTemplate jdbc;

	private final ChannelRepository channels;

	public ChannelStats(JdbcTemplate jdbc, ChannelRepository channels) {
		this.jdbc = jdbc;
		this.channels = channels;
	}

	/**
	 * @param brandId optional: only this brand's visits
	 * @throws ApiException 400 {@code invalid_range}
	 */
	@Transactional(readOnly = true)
	public ChannelStatsResponse of(String from, String to, UUID brandId) {
		LocalDate first = day(from, "from");
		LocalDate last = day(to, "to");
		long days = ChronoUnit.DAYS.between(first, last) + 1;
		if (days < 1 || days > MAX_DAYS) {
			throw invalidRange("to must be on or after from, at most " + MAX_DAYS + " days in all");
		}
		boolean weekly = days > DAILY_MAX_DAYS;
		List<LocalDate> buckets = buckets(first, last, weekly);

		// channel id -> bucket start -> {visits, requests}
		Map<UUID, Map<LocalDate, long[]>> counts = new HashMap<>();
		String sql = "SELECT channel_id, day, sum(visits) AS visits, sum(requests) AS requests "
				+ "FROM channel_visits_daily WHERE day >= ? AND day <= ?"
				+ ((brandId != null) ? " AND brand_id = ?" : "") + " GROUP BY channel_id, day";
		Object[] args = (brandId != null) ? new Object[] { Date.valueOf(first), Date.valueOf(last), brandId }
				: new Object[] { Date.valueOf(first), Date.valueOf(last) };
		this.jdbc.query(sql, (RowCallbackHandler) (row) -> {
			LocalDate day = row.getObject("day", LocalDate.class);
			LocalDate bucket = weekly ? weekStart(day, first) : day;
			long[] values = counts.computeIfAbsent(row.getObject("channel_id", UUID.class), (key) -> new HashMap<>())
				.computeIfAbsent(bucket, (key) -> new long[2]);
			values[0] += row.getLong("visits");
			values[1] += row.getLong("requests");
		}, args);

		List<ChannelStatsResponse.ChannelLine> lines = new ArrayList<>();
		for (Channel channel : this.channels.findAllOrdered()) {
			Map<LocalDate, long[]> mine = counts.getOrDefault(channel.getId(), Map.of());
			List<ChannelStatsResponse.Point> series = new ArrayList<>();
			long visits = 0;
			long requests = 0;
			for (LocalDate bucket : buckets) {
				long[] values = mine.getOrDefault(bucket, new long[2]);
				series.add(new ChannelStatsResponse.Point(bucket, values[0], values[1]));
				visits += values[0];
				requests += values[1];
			}
			lines.add(new ChannelStatsResponse.ChannelLine(channel.getId(), channel.getName(), channel.getCode(),
					channel.isBuiltIn(), channel.isActive(), visits, requests, series));
		}
		return new ChannelStatsResponse(first, last, weekly ? "week" : "day", brandId, lines);
	}

	/** Bucket starts: every day, or every Monday (the first bucket starts at from). */
	static List<LocalDate> buckets(LocalDate first, LocalDate last, boolean weekly) {
		Map<LocalDate, Boolean> starts = new LinkedHashMap<>();
		for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
			starts.put(weekly ? weekStart(day, first) : day, true);
		}
		return new ArrayList<>(starts.keySet());
	}

	/** The Monday of this day's week, but never before the range starts. */
	static LocalDate weekStart(LocalDate day, LocalDate first) {
		LocalDate monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
		return monday.isBefore(first) ? first : monday;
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
