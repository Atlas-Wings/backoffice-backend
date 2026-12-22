package ma.atlaswings.backoffice.transfer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Road km and minutes of a transfer leg (owner: Google Maps). Google Routes API with the SERVER key from the
 * environment (GOOGLE_MAPS_SERVER_KEY, never in git). No key, or Google failing: the straight-line km x 1.3 at
 * 60 km/h (source "estimate"). Answers are cached 24 h per (from, to).
 */
@Component
public class TransferRouter {

	private static final Logger logger = LoggerFactory.getLogger(TransferRouter.class);

	static final double ESTIMATE_FACTOR = 1.3;

	static final double ESTIMATE_KMH = 60;

	private static final Duration CACHE_TIME = Duration.ofHours(24);

	private static final URI ROUTES = URI.create("https://routes.googleapis.com/directions/v2:computeRoutes");

	private final String key;

	private final Clock clock;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

	private final JsonMapper json = JsonMapper.builder().build();

	private final Map<String, Cached> cache = new ConcurrentHashMap<>();

	private final ma.atlaswings.backoffice.integration.IntegrationKeys keys;

	public TransferRouter(String key, Clock clock) {
		this(key, clock, null);
	}

	/** The active Maps server key of Settings › Integrations (batch 15) first; the env value when none is on. */
	@org.springframework.beans.factory.annotation.Autowired
	public TransferRouter(@Value("${app.transfer.google-server-key:}") String key, Clock clock,
			ma.atlaswings.backoffice.integration.IntegrationKeys keys) {
		this.key = (key != null) ? key.strip() : "";
		this.clock = clock;
		this.keys = keys;
	}

	private String key() {
		String key = (this.keys != null) ? this.keys.activeOr("maps", "server_key", this.key) : this.key;
		return (key != null) ? key : "";
	}

	/** @param source google or estimate */
	public record Route(double km, int minutes, String source) {
	}

	public Route route(double fromLat, double fromLng, double toLat, double toLng) {
		String cacheKey = String.format(Locale.ROOT, "%.5f,%.5f>%.5f,%.5f", fromLat, fromLng, toLat, toLng);
		Instant now = this.clock.instant();
		Cached cached = this.cache.get(cacheKey);
		if (cached != null && cached.until().isAfter(now)) {
			return cached.route();
		}
		Route route = key().isEmpty() ? null : google(fromLat, fromLng, toLat, toLng);
		if (route == null) {
			route = estimate(fromLat, fromLng, toLat, toLng);
		}
		if (this.cache.size() > 5000) {
			this.cache.clear();
		}
		this.cache.put(cacheKey, new Cached(route, now.plus(CACHE_TIME)));
		return route;
	}

	/** The straight line (haversine) x 1.3, at 60 km/h. */
	static Route estimate(double fromLat, double fromLng, double toLat, double toLng) {
		double km = haversineKm(fromLat, fromLng, toLat, toLng) * ESTIMATE_FACTOR;
		km = Math.round(km * 10) / 10.0;
		return new Route(km, (int) Math.ceil(km / ESTIMATE_KMH * 60), "estimate");
	}

	static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLng = Math.toRadians(lng2 - lng1);
		double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
				* Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
		return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
	}

	private Route google(double fromLat, double fromLng, double toLat, double toLng) {
		String body = String.format(Locale.ROOT, """
				{"origin":{"location":{"latLng":{"latitude":%f,"longitude":%f}}},
				 "destination":{"location":{"latLng":{"latitude":%f,"longitude":%f}}},
				 "travelMode":"DRIVE","routingPreference":"TRAFFIC_UNAWARE"}""", fromLat, fromLng, toLat, toLng);
		try {
			HttpRequest request = HttpRequest.newBuilder(ROUTES)
				.timeout(Duration.ofSeconds(5))
				.header("Content-Type", "application/json")
				.header("X-Goog-Api-Key", key())
				.header("X-Goog-FieldMask", "routes.distanceMeters,routes.duration")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
			HttpResponse<String> response = this.http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200) {
				logger.warn("Google Routes answered {}: using the estimate", response.statusCode());
				return null;
			}
			JsonNode first = this.json.readTree(response.body()).path("routes").path(0);
			if (!first.has("distanceMeters")) {
				return null;
			}
			double km = Math.round(first.get("distanceMeters").asDouble() / 100.0) / 10.0;
			String duration = first.path("duration").asString("0s");
			int seconds = Integer.parseInt(duration.replace("s", "").split("\\.")[0]);
			return new Route(km, (int) Math.ceil(seconds / 60.0), "google");
		}
		catch (Exception ex) {
			logger.warn("Google Routes failed ({}): using the estimate", ex.getClass().getSimpleName());
			if (ex instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return null;
		}
	}

	private record Cached(Route route, Instant until) {
	}

}
