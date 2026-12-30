package ma.atlaswings.backoffice.transfer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import ma.atlaswings.backoffice.routing.RouteClient;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Road km and minutes of a transfer leg (owner: Google Maps first, OpenStreetMap as the fallback, 2026-12-30).
 * 1) Google Routes API with the SERVER key (Settings › Integrations, else GOOGLE_MAPS_SERVER_KEY; never in git,
 * never logged). 2) No key, Google paused or failing: the OSRM road route (OpenStreetMap roads, source "osrm").
 * 3) OSRM failing too: the straight-line km x 1.3 at 60 km/h (source "estimate"). Each step waits at most 3 s, so a
 * leg never waits more than about 6 s. A Google answer is cached 24 h per (from, to), a fallback one 10 minutes (so
 * Google comes back soon). Google answering 429 or 403 (quota, denied) is paused 10 minutes; a timeout or an error
 * 1 minute; OSRM failing 1 minute. One log line per pause.
 */
@Component
public class TransferRouter {

	private static final Logger logger = LoggerFactory.getLogger(TransferRouter.class);

	static final double ESTIMATE_FACTOR = 1.3;

	static final double ESTIMATE_KMH = 60;

	private static final Duration CACHE_TIME = Duration.ofHours(24);

	static final Duration FALLBACK_CACHE_TIME = Duration.ofMinutes(10);

	static final Duration STEP_TIMEOUT = Duration.ofSeconds(3);

	static final Duration QUOTA_PAUSE = Duration.ofMinutes(10);

	static final Duration ERROR_PAUSE = Duration.ofMinutes(1);

	private static final URI ROUTES = URI.create("https://routes.googleapis.com/directions/v2:computeRoutes");

	private final String key;

	private final Clock clock;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

	private final URI routes;

	private final RouteClient osrm;

	/** OSRM calls wait their turn (1 per second): the leg waits at most STEP_TIMEOUT for its answer. */
	private final ExecutorService osrmCalls = Executors.newVirtualThreadPerTaskExecutor();

	private volatile Instant googlePausedUntil = Instant.MIN;

	private volatile Instant osrmPausedUntil = Instant.MIN;

	private final JsonMapper json = JsonMapper.builder().build();

	private final Map<String, Cached> cache = new ConcurrentHashMap<>();

	private final ma.atlaswings.backoffice.integration.IntegrationKeys keys;

	public TransferRouter(String key, Clock clock) {
		this(key, clock, null, null, ROUTES);
	}

	/** The active Maps server key of Settings › Integrations (batch 15) first; the env value when none is on. */
	@org.springframework.beans.factory.annotation.Autowired
	public TransferRouter(@Value("${app.transfer.google-server-key:}") String key, Clock clock,
			ma.atlaswings.backoffice.integration.IntegrationKeys keys, RouteClient osrm) {
		this(key, clock, keys, osrm, ROUTES);
	}

	/** Tests: another Google address. */
	TransferRouter(String key, Clock clock, ma.atlaswings.backoffice.integration.IntegrationKeys keys,
			RouteClient osrm, URI routes) {
		this.key = (key != null) ? key.strip() : "";
		this.clock = clock;
		this.keys = keys;
		this.osrm = osrm;
		this.routes = routes;
	}

	private String key() {
		String key = (this.keys != null) ? this.keys.activeOr("maps", "server_key", this.key) : this.key;
		return (key != null) ? key : "";
	}

	/** @param source google, osrm or estimate */
	public record Route(double km, int minutes, String source) {
	}

	public Route route(double fromLat, double fromLng, double toLat, double toLng) {
		String cacheKey = String.format(Locale.ROOT, "%.5f,%.5f>%.5f,%.5f", fromLat, fromLng, toLat, toLng);
		Instant now = this.clock.instant();
		Cached cached = this.cache.get(cacheKey);
		if (cached != null && cached.until().isAfter(now)) {
			return cached.route();
		}
		Route route = (key().isEmpty() || now.isBefore(this.googlePausedUntil)) ? null
				: google(fromLat, fromLng, toLat, toLng);
		if (route == null && this.osrm != null && !now.isBefore(this.osrmPausedUntil)) {
			route = osrm(fromLat, fromLng, toLat, toLng);
		}
		if (route == null) {
			route = estimate(fromLat, fromLng, toLat, toLng);
		}
		if (this.cache.size() > 5000) {
			this.cache.clear();
		}
		this.cache.put(cacheKey,
				new Cached(route, now.plus("google".equals(route.source()) ? CACHE_TIME : FALLBACK_CACHE_TIME)));
		return route;
	}

	/** Tests: forget the cached answers and the pauses. */
	void forget() {
		this.cache.clear();
		this.googlePausedUntil = Instant.MIN;
		this.osrmPausedUntil = Instant.MIN;
	}

	/** The OpenStreetMap road (OSRM), at most STEP_TIMEOUT; null when it fails (paused ERROR_PAUSE). */
	private Route osrm(double fromLat, double fromLng, double toLat, double toLng) {
		Future<RouteClient.Road> call = this.osrmCalls.submit(() -> this.osrm
			.route(List.of(new RouteClient.Point(fromLat, fromLng), new RouteClient.Point(toLat, toLng))));
		try {
			RouteClient.Road road = call.get(STEP_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
			if (road == null || road.meters() <= 0) {
				return null;
			}
			double km = Math.round(road.meters() / 100.0) / 10.0;
			return new Route(km, (int) Math.ceil(road.seconds() / 60.0), "osrm");
		}
		catch (Exception ex) {
			call.cancel(true);
			if (ex instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			this.osrmPausedUntil = this.clock.instant().plus(ERROR_PAUSE);
			logger.warn("OSRM route failed ({}): the estimate, OSRM paused {} minute(s)",
					(ex instanceof java.util.concurrent.TimeoutException) ? "timeout"
							: ((ex.getCause() != null) ? ex.getCause() : ex).getClass().getSimpleName(),
					ERROR_PAUSE.toMinutes());
			return null;
		}
	}

	/** Google is not asked again until the pause ends; one log line per pause (never the key). */
	private void pauseGoogle(Duration pause, String why) {
		this.googlePausedUntil = this.clock.instant().plus(pause);
		logger.warn("Google Routes {}: OpenStreetMap instead, Google paused {} minute(s)", why, pause.toMinutes());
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
			HttpRequest request = HttpRequest.newBuilder(this.routes)
				.timeout(STEP_TIMEOUT)
				.header("Content-Type", "application/json")
				.header("X-Goog-Api-Key", key())
				.header("X-Goog-FieldMask", "routes.distanceMeters,routes.duration")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
			HttpResponse<String> response = this.http.send(request, HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() == 429 || response.statusCode() == 403) {
				pauseGoogle(QUOTA_PAUSE, "answered " + response.statusCode());
				return null;
			}
			if (response.statusCode() != 200) {
				pauseGoogle(ERROR_PAUSE, "answered " + response.statusCode());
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
			pauseGoogle(ERROR_PAUSE, "failed (" + ex.getClass().getSimpleName() + ")");
			if (ex instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return null;
		}
	}

	private record Cached(Route route, Instant until) {
	}

}
