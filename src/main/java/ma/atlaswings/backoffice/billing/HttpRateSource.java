package ma.atlaswings.backoffice.billing;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The free, no-key daily rate (design/billing-edit/contract.md 4): ExchangeRate-API Open Access only (owner,
 * 2026-12-26; attribution "Rates By Exchange Rate API" required). Only "EUR rates, please" is sent; 5 s. A failure =
 * empty (the last stored rate is used, marked stale).
 */
@Component
public class HttpRateSource implements ExchangeRates.RateSource {

	private static final Logger logger = LoggerFactory.getLogger(HttpRateSource.class);

	static final String OPEN_ER_API = "https://open.er-api.com/v6/latest/EUR";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
		.followRedirects(HttpClient.Redirect.NORMAL)
		.build();

	@Override
	public Optional<ExchangeRates.Fetched> eurTo(String quote) {
		return openErApi(get(OPEN_ER_API), quote);
	}

	/** {"result":"success","time_last_update_unix":…,"rates":{"MAD":11.01…}} */
	static Optional<ExchangeRates.Fetched> openErApi(JsonNode body, String quote) {
		if (body == null || !"success".equals(body.path("result").asString("")) || !body.path("rates").path(quote).isNumber()) {
			return Optional.empty();
		}
		LocalDate day = body.path("time_last_update_unix").isNumber()
				? Instant.ofEpochSecond(body.path("time_last_update_unix").asLong()).atZone(ZoneOffset.UTC).toLocalDate()
				: LocalDate.now(ZoneOffset.UTC);
		return Optional.of(new ExchangeRates.Fetched(body.path("rates").path(quote).decimalValue(), day,
				"open.er-api.com"));
	}

	private JsonNode get(String url) {
		try {
			HttpResponse<String> response = this.http.send(HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(5))
				.header("Accept", "application/json")
				.GET()
				.build(), HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200) {
				logger.warn("Exchange rate: {} answered {}", URI.create(url).getHost(), response.statusCode());
				return null;
			}
			return JSON.readTree(response.body());
		}
		catch (java.io.IOException | RuntimeException ex) {
			logger.warn("Exchange rate: {} failed ({})", URI.create(url).getHost(), ex.getClass().getSimpleName());
			return null;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return null;
		}
	}

}
