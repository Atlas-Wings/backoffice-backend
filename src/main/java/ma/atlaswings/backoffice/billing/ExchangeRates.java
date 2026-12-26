package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The daily EUR → MAD rate (design/billing-edit/contract.md 4), cached in {@code exchange_rates}: the first request of
 * the day (Africa/Casablanca) asks the outside source, the others read the table. A failed fetch keeps the last stored
 * rate ("stale") and is not tried again for an hour. {@code app.billing.rates.enabled=false}: never asks outside.
 */
@Service
public class ExchangeRates {

	private static final Logger logger = LoggerFactory.getLogger(ExchangeRates.class);

	static final Duration RETRY_AFTER = Duration.ofHours(1);

	public static final Attribution ATTRIBUTION = new Attribution("Rates By Exchange Rate API",
			"https://www.exchangerate-api.com");

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final ZoneId zone;

	private final RateSource source;

	private final boolean enabled;

	private volatile Instant lastTry;

	public ExchangeRates(JdbcTemplate jdbc, Clock clock, @Value("${app.time-zone}") String timeZone, RateSource source,
			@Value("${app.billing.rates.enabled:true}") boolean enabled) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
		this.source = source;
		this.enabled = enabled;
	}

	public record Attribution(String text, String url) {
	}

	/** @param stale the last stored rate, today's could not be fetched; @param message why, or null */
	public record Rate(BigDecimal rate, LocalDate rateDate, String source, Instant fetchedAt, boolean stale,
			String message, Attribution attribution) {
	}

	/** A rate from the outside source. */
	public record Fetched(BigDecimal rate, LocalDate rateDate, String source) {
	}

	/** Where the rate comes from (one call, no customer data). */
	public interface RateSource {

		/** EUR → quote, or empty when every source failed. */
		Optional<Fetched> eurTo(String quote);

	}

	/** EUR → MAD: today's, else the last stored one (stale), else empty. */
	public Optional<Rate> eurToMad() {
		return eurTo("MAD");
	}

	public synchronized Optional<Rate> eurTo(String quote) {
		LocalDate today = LocalDate.now(this.clock.withZone(this.zone));
		Optional<Rate> stored = last(quote);
		if (stored.isPresent() && !stored.get().fetchedAt().atZone(this.zone).toLocalDate().isBefore(today)) {
			return stored;
		}
		Instant now = this.clock.instant();
		if (this.enabled && (this.lastTry == null || this.lastTry.plus(RETRY_AFTER).isBefore(now))) {
			Optional<Fetched> fetched = Optional.empty();
			try {
				fetched = this.source.eurTo(quote);
			}
			catch (RuntimeException ex) {
				logger.warn("Exchange rate: the fetch failed ({})", ex.getClass().getSimpleName());
			}
			if (fetched.isPresent() && fetched.get().rate().signum() > 0) {
				Fetched f = fetched.get();
				this.jdbc.update("""
						INSERT INTO exchange_rates (base, quote, rate_date, rate, source, fetched_at)
						VALUES ('EUR', ?, ?, ?, ?, ?)
						ON CONFLICT (base, quote, rate_date) DO UPDATE SET rate = EXCLUDED.rate, source = EXCLUDED.source,
						  fetched_at = EXCLUDED.fetched_at""", quote, java.sql.Date.valueOf(f.rateDate()), f.rate(),
						f.source(), java.sql.Timestamp.from(now));
				this.lastTry = null;
				return last(quote);
			}
			// Failed: not tried again for an hour.
			this.lastTry = now;
		}
		return stored.map((r) -> new Rate(r.rate(), r.rateDate(), r.source(), r.fetchedAt(), true,
				"Today's rate could not be fetched; using the rate of " + r.rateDate(), r.attribution()));
	}

	private Optional<Rate> last(String quote) {
		List<Rate> rows = this.jdbc.query("""
				SELECT rate, rate_date, source, fetched_at FROM exchange_rates WHERE base = 'EUR' AND quote = ?
				ORDER BY fetched_at DESC LIMIT 1""", (rs, n) -> new Rate(rs.getBigDecimal("rate"),
				rs.getDate("rate_date").toLocalDate(), rs.getString("source"), rs.getTimestamp("fetched_at").toInstant(),
				false, null, ATTRIBUTION), quote);
		return rows.stream().findFirst();
	}

	/** Forgets the last failed try (tests). */
	void reset() {
		this.lastTry = null;
	}

}
