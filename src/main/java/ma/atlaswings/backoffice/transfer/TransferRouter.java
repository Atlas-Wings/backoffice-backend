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

	/** An estimate (no road) is kept a very short time, so a road comes back at once (owner, 2026-12-31). */
	static final Duration ESTIMATE_CACHE_TIME = Duration.ofSeconds(30);

	static final Duration STEP_TIMEOUT = Duration.ofSeconds(3);

	static final Duration QUOTA_PAUSE = Duration.ofMinutes(10);

	/** Owner, 2026-12-31: a failure pauses a road service for seconds, not a minute. */
	static final Duration ERROR_PAUSE = Duration.ofSeconds(15);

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

	/**
	 * @param source google, osrm or estimate: where the km and minutes come from
	 * @param geometry owner, 2026-12-31: the road as an encoded polyline (precision 5), ALWAYS from OSRM (OpenStreetMap
	 * roads may be stored and drawn on any map; Google's Routes content may not be shown on a non-Google map or
	 * stored, Maps Service Specific Terms 20.2). Null when OSRM gave none (also with source "google"), and always for
	 * an estimate: never a fake road.
	 */
	public record Route(double km, int minutes, String source, String geometry) {

		public Route(double km, int minutes, String source) {
			this(km, minutes, source, null);
		}

	}

	public Route route(double fromLat, double fromLng, double toLat, double toLng) {
		String cacheKey = String.format(Locale.ROOT, "%.5f,%.5f>%.5f,%.5f", fromLat, fromLng, toLat, toLng);
		List<RouteClient.Point> points = List.of(new RouteClient.Point(fromLat, fromLng),
				new RouteClient.Point(toLat, toLng));
		Instant now = this.clock.instant();
		Cached cached = this.cache.get(cacheKey);
		if (cached != null && cached.until().isAfter(now)) {
			Route r = cached.route();
			// A Google answer is kept 24 h without a shape: the shape has its own cache and is asked again soon.
			return "google".equals(r.source()) ? withShape(r, shape(cacheKey, points, SHAPE_WAIT)) : r;
		}
		// The shape (OSRM) is asked at the same time as Google, so it costs no extra wait.
		Future<RouteClient.Road> osrmCall = osrmUsable(now) ? this.osrmCalls.submit(() -> osrmTwice(points)) : null;
		Route route = (key().isEmpty() || now.isBefore(this.googlePausedUntil)) ? null
				: google(fromLat, fromLng, toLat, toLng);
		if (route != null) {
			RouteClient.Road road = await(osrmCall, SHAPE_WAIT);
			if (road != null && road.geometry() != null) {
				this.shapes.put(cacheKey, new Shape(road.geometry(), now.plus(FALLBACK_CACHE_TIME)));
			}
		}
		else if (osrmCall != null) {
			RouteClient.Road road = await(osrmCall, STEP_TIMEOUT);
			if (road != null && road.meters() > 0) {
				double km = Math.round(road.meters() / 100.0) / 10.0;
				route = new Route(km, (int) Math.ceil(road.seconds() / 60.0), "osrm", road.geometry());
			}
		}
		if (route == null) {
			route = estimate(fromLat, fromLng, toLat, toLng);
		}
		if (this.cache.size() > 5000) {
			this.cache.clear();
			this.shapes.clear();
		}
		Duration keep = "google".equals(route.source()) ? CACHE_TIME
				: "osrm".equals(route.source()) ? FALLBACK_CACHE_TIME : ESTIMATE_CACHE_TIME;
		this.cache.put(cacheKey, new Cached(route, now.plus(keep)));
		return "google".equals(route.source()) ? withShape(route, shapeCached(cacheKey, now)) : route;
	}

	/** After Google answered, the shape is waited for this much longer at most (a quote never waits much more). */
	static final Duration SHAPE_WAIT = Duration.ofMillis(1500);

	/** The OSRM shapes of Google answers, kept 10 minutes (on their own, so a missing one is asked again soon). */
	private final Map<String, Shape> shapes = new ConcurrentHashMap<>();

	private record Shape(String geometry, Instant until) {
	}

	private static Route withShape(Route r, String geometry) {
		return (geometry == null) ? r : new Route(r.km(), r.minutes(), r.source(), geometry);
	}

	private String shapeCached(String key, Instant now) {
		Shape s = this.shapes.get(key);
		return (s != null && s.until().isAfter(now)) ? s.geometry() : null;
	}

	/** The cached shape, else OSRM's (waiting at most {@code wait}); null when OSRM is paused or gives none. */
	private String shape(String key, List<RouteClient.Point> points, Duration wait) {
		Instant now = this.clock.instant();
		String cached = shapeCached(key, now);
		if (cached != null || !osrmUsable(now)) {
			return cached;
		}
		RouteClient.Road road = await(this.osrmCalls.submit(() -> osrmTwice(points)), wait);
		if (road == null || road.geometry() == null) {
			return null;
		}
		this.shapes.put(key, new Shape(road.geometry(), now.plus(FALLBACK_CACHE_TIME)));
		return road.geometry();
	}

	private boolean osrmUsable(Instant now) {
		return this.osrm != null && !now.isBefore(this.osrmPausedUntil);
	}

	/** OSRM, a fast failure tried once more right away (owner, 2026-12-31). */
	private RouteClient.Road osrmTwice(List<RouteClient.Point> points) {
		try {
			return this.osrm.route(points);
		}
		catch (RuntimeException ex) {
			if (Thread.currentThread().isInterrupted()) {
				throw ex;
			}
			return this.osrm.route(points);
		}
	}

	/**
	 * The OSRM answer, waiting at most {@code wait} (its queue allows 1 call per second: a busy moment never makes a
	 * quote wait longer); null when it fails, times out or was not asked (a failure pauses OSRM ERROR_PAUSE).
	 */
	private RouteClient.Road await(Future<RouteClient.Road> call, Duration wait) {
		if (call == null) {
			return null;
		}
		try {
			return call.get(wait.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (Exception ex) {
			call.cancel(true);
			if (ex instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			return osrmFailed(ex);
		}
	}

	/** Tests: forget the cached answers and the pauses. */
	void forget() {
		this.cache.clear();
		this.shapes.clear();
		this.googlePausedUntil = Instant.MIN;
		this.osrmPausedUntil = Instant.MIN;
	}

	private RouteClient.Road osrmFailed(Exception ex) {
		this.osrmPausedUntil = this.clock.instant().plus(ERROR_PAUSE);
		logger.warn("OSRM route failed ({}): the estimate, OSRM paused {} s",
				(ex instanceof java.util.concurrent.TimeoutException) ? "timeout"
						: ((ex.getCause() != null) ? ex.getCause() : ex).getClass().getSimpleName(),
				ERROR_PAUSE.toSeconds());
		return null;
	}

	/** Google is not asked again until the pause ends; one log line per pause (never the key). */
	private void pauseGoogle(Duration pause, String why) {
		this.googlePausedUntil = this.clock.instant().plus(pause);
		logger.warn("Google Routes {}: OpenStreetMap instead, Google paused {} s", why, pause.toSeconds());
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
		RouteClient.Road road = googleRoad(new RouteClient.Point(fromLat, fromLng), new RouteClient.Point(toLat, toLng));
		if (road == null) {
			return null;
		}
		double km = Math.round(road.meters() / 100.0) / 10.0;
		return new Route(km, (int) Math.ceil(road.seconds() / 60.0), "google", null);
	}

	/**
	 * Google's km and minutes between two points (no shape: Google's Routes content may not be stored or drawn on a
	 * non-Google map, Maps Service Specific Terms 20.2); null when it fails. A fast failure is tried once more right
	 * away; a timeout is not.
	 */
	private RouteClient.Road googleRoad(RouteClient.Point from, RouteClient.Point to) {
		String body = "{" + waypoint("origin", from) + "," + waypoint("destination", to)
				+ ",\"travelMode\":\"DRIVE\",\"routingPreference\":\"TRAFFIC_UNAWARE\"}";
		for (int attempt = 1; attempt <= 2; attempt++) {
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
				if (response.statusCode() >= 500 && attempt == 1) {
					continue;
				}
				if (response.statusCode() != 200) {
					pauseGoogle(ERROR_PAUSE, "answered " + response.statusCode());
					return null;
				}
				JsonNode first = this.json.readTree(response.body()).path("routes").path(0);
				if (!first.has("distanceMeters")) {
					return null;
				}
				String duration = first.path("duration").asString("0s");
				double seconds = Double.parseDouble(duration.replace("s", ""));
				return new RouteClient.Road(null, first.get("distanceMeters").asDouble(), seconds);
			}
			catch (java.net.http.HttpTimeoutException ex) {
				pauseGoogle(ERROR_PAUSE, "timed out");
				return null;
			}
			catch (Exception ex) {
				if (ex instanceof InterruptedException) {
					Thread.currentThread().interrupt();
					return null;
				}
				if (attempt == 2) {
					pauseGoogle(ERROR_PAUSE, "failed (" + ex.getClass().getSimpleName() + ")");
					return null;
				}
			}
		}
		return null;
	}

	private static String waypoint(String name, RouteClient.Point p) {
		return "\"" + name + "\":{" + location(p) + "}";
	}

	private static String location(RouteClient.Point p) {
		return String.format(Locale.ROOT, "\"location\":{\"latLng\":{\"latitude\":%f,\"longitude\":%f}}", p.lat(),
				p.lng());
	}


	private record Cached(Route route, Instant until) {
	}

}
