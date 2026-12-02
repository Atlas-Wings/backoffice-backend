package ma.atlaswings.backoffice.configuration;

import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.SignInActivity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * DEV ONLY (profile "dev", used by the local compose stack): fills
 * {@code channel_visits_daily} with sample numbers for the last {@link #DAYS} days, so the
 * Channels page shows data locally. Runs only when the table is empty. Never in prod or in
 * the tests (they do not use the "dev" profile). Same numbers every time (fixed seed).
 */
@Component
@Profile("dev")
public class DevChannelVisits implements ApplicationRunner {

	static final int DAYS = 400;

	private static final Logger logger = LoggerFactory.getLogger(DevChannelVisits.class);

	private final JdbcTemplate jdbc;

	private final Clock clock;

	public DevChannelVisits(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	@Override
	public void run(ApplicationArguments args) {
		Integer rows = this.jdbc.queryForObject("SELECT count(*) FROM channel_visits_daily", Integer.class);
		if (rows != null && rows > 0) {
			return;
		}
		List<UUID> channels = this.jdbc.queryForList("SELECT id FROM channels ORDER BY built_in DESC, code", UUID.class);
		LocalDate today = LocalDate.ofInstant(this.clock.instant(), SignInActivity.ZONE);
		Random random = new Random(42);
		List<Object[]> batch = new ArrayList<>();
		for (int c = 0; c < channels.size(); c++) {
			int base = 40 + (c * 25);
			for (int i = 0; i < DAYS; i++) {
				LocalDate day = today.minusDays(i);
				int weekend = (day.getDayOfWeek().getValue() >= 6) ? 15 : 0;
				int visits = Math.max(0, base + weekend + random.nextInt(40) - 20);
				int requests = visits / 12 + random.nextInt(3);
				batch.add(new Object[] { channels.get(c), Date.valueOf(day), visits, requests });
			}
		}
		this.jdbc.batchUpdate("INSERT INTO channel_visits_daily (channel_id, day, visits, requests) VALUES (?, ?, ?, ?)",
				batch);
		logger.info("DEV: added sample channel visits ({} rows) for {} channels", batch.size(), channels.size());
	}

}
