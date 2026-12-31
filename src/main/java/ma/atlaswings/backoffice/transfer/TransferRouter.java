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

	/*
	 * An estimate (no road) is never cached (owner, 2026-12-31): the next ask takes the road that has arrived since,
	 * or waits for the call in flight. It costs nothing to compute again.
	 */

	static final Duration STEP_TIMEOUT = Duration.ofSeconds(3);

	/**
	 * A hold or a request (owner, 2026-12-31): with no Google answer it waits longer for the OSRM road, so a booking
	 * is not saved with the estimate's km because one call was slow (a cold connection, our 1-per-second queue).
	 */
	static final Duration BOOKING_KM_WAIT = Duration.ofSeconds(8);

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

	/** The quote's route: the shape only if it is cached or ready when the km are (a quote never waits for it). */
	public Route route(double fromLat, double fromLng, double toLat, double toLng) {
		return route(fromLat, fromLng, toLat, toLng, Duration.ZERO);
	}

	/**
	 * The route; the shape (always OSRM) is waited for at most {@code shapeWait} once the km are known (POST /route
	 * waits a few seconds, the quote not at all). A shape that is late is never cancelled: it finishes in the
	 * background into the shape cache. Only a real OSRM failure pauses OSRM.
	 */
	public Route route(double fromLat, double fromLng, double toLat, double toLng, Duration shapeWait) {
		return route(fromLat, fromLng, toLat, toLng, shapeWait,
				(shapeWait.compareTo(STEP_TIMEOUT) > 0) ? shapeWait : STEP_TIMEOUT);
	}

	/** A hold or a request: no shape wait, but up to BOOKING_KM_WAIT for the OSRM road when Google gives none. */
	public Route routeToBook(double fromLat, double fromLng, double toLat, double toLng) {
		return route(fromLat, fromLng, toLat, toLng, Duration.ZERO, BOOKING_KM_WAIT);
	}

	private Route route(double fromLat, double fromLng, double toLat, double toLng, Duration shapeWait,
			Duration kmWait) {
		String cacheKey = key(fromLat, fromLng, toLat, toLng);
		List<RouteClient.Point> points = List.of(new RouteClient.Point(fromLat, fromLng),
				new RouteClient.Point(toLat, toLng));
		Instant now = this.clock.instant();
		Cached cached = this.cache.get(cacheKey);
		if (cached != null && cached.until().isAfter(now)) {
			Route r = cached.route();
			// A Google answer is kept 24 h without a shape: the shape has its own cache and is asked again soon.
			return "google".equals(r.source()) ? withShape(r, shape(cacheKey, points, shapeWait)) : r;
		}
		// The OSRM road (its shape, and its km when there is no Google) is asked at the same time as Google.
		java.util.concurrent.CompletableFuture<RouteClient.Road> osrmCall = osrmFetch(cacheKey, points);
		Route route = (key().isEmpty() || now.isBefore(this.googlePausedUntil)) ? null
				: google(fromLat, fromLng, toLat, toLng);
		if (route == null && osrmCall != null) {
			// No Google: the km AND the shape come from the same OSRM road, waited for STEP_TIMEOUT (POST /route: its
			// longer wait). Late = the estimate now; the road finishes in the background, and the next ask takes it
			// (from the shape cache, or by waiting for the same call in flight).
			RouteClient.Road road = ready(osrmCall, kmWait);
			if (road != null && road.meters() > 0) {
				double km = Math.round(road.meters() / 100.0) / 10.0;
				route = new Route(km, (int) Math.ceil(road.seconds() / 60.0), "osrm", road.geometry());
			}
		}
		if (route == null) {
			return estimate(fromLat, fromLng, toLat, toLng);
		}
		if (this.cache.size() > 5000) {
			this.cache.clear();
			this.shapes.clear();
		}
		Duration keep = "google".equals(route.source()) ? CACHE_TIME : FALLBACK_CACHE_TIME;
		this.cache.put(cacheKey, new Cached(route, now.plus(keep)));
		if ("google".equals(route.source())) {
			RouteClient.Road road = ready(osrmCall, shapeWait);
			return withShape(route, (road != null) ? road.geometry() : shapeCached(cacheKey, now));
		}
		return route;
	}

	/** The cached OSRM shape between two points (the booking takes it when its quote had none); null = none yet. */
	public String cachedShape(double fromLat, double fromLng, double toLat, double toLng) {
		return shapeCached(key(fromLat, fromLng, toLat, toLng), this.clock.instant());
	}

	private static String key(double fromLat, double fromLng, double toLat, double toLng) {
		return String.format(Locale.ROOT, "%.5f,%.5f>%.5f,%.5f", fromLat, fromLng, toLat, toLng);
	}

	/** The OSRM roads (shape, km, minutes), kept 10 minutes on their own. */
	private final Map<String, Shape> shapes = new ConcurrentHashMap<>();

	/** OSRM calls in flight: the same points asked twice at once = one call. */
	private final Map<String, java.util.concurrent.CompletableFuture<RouteClient.Road>> inFlight =
			new ConcurrentHashMap<>();

	private record Shape(RouteClient.Road road, Instant until) {
	}

	private static Route withShape(Route r, String geometry) {
		return (geometry == null) ? r : new Route(r.km(), r.minutes(), r.source(), geometry);
	}

	private String shapeCached(String key, Instant now) {
		Shape s = this.shapes.get(key);
		return (s != null && s.until().isAfter(now)) ? s.road().geometry() : null;
	}

	/** The cached shape, else OSRM's (waiting at most {@code wait}; late = null now, cached when it arrives). */
	private String shape(String key, List<RouteClient.Point> points, Duration wait) {
		String cached = shapeCached(key, this.clock.instant());
		if (cached != null) {
			return cached;
		}
		RouteClient.Road road = ready(osrmFetch(key, points), wait);
		return (road != null) ? road.geometry() : null;
	}

	/**
	 * The OSRM road between the points: from the cache (as a done future), from a call in flight, or a new call (one
	 * at a time per points); null when OSRM is paused or missing. A success goes in the cache; a real failure (an
	 * error, or OSRM's own HTTP timeout) pauses OSRM ERROR_PAUSE. Never cancelled for being late.
	 */
	private java.util.concurrent.CompletableFuture<RouteClient.Road> osrmFetch(String key,
			List<RouteClient.Point> points) {
		Instant now = this.clock.instant();
		Shape cached = this.shapes.get(key);
		if (cached != null && cached.until().isAfter(now)) {
			return java.util.concurrent.CompletableFuture.completedFuture(cached.road());
		}
		if (this.osrm == null || now.isBefore(this.osrmPausedUntil)) {
			return null;
		}
		java.util.concurrent.CompletableFuture<RouteClient.Road> mine = new java.util.concurrent.CompletableFuture<>();
		java.util.concurrent.CompletableFuture<RouteClient.Road> running = this.inFlight.putIfAbsent(key, mine);
		if (running != null) {
			return running;
		}
		java.util.concurrent.CompletableFuture.supplyAsync(() -> osrmTwice(points), this.osrmCalls)
			.whenComplete((road, failure) -> {
				if (failure == null && road != null && road.meters() > 0) {
					this.shapes.put(key, new Shape(road, this.clock.instant().plus(FALLBACK_CACHE_TIME)));
				}
				this.inFlight.remove(key, mine);
				if (failure != null) {
					osrmFailed(failure);
					mine.completeExceptionally(failure);
				}
				else {
					mine.complete(road);
				}
			});
		return mine;
	}

	/** OSRM, a fast failure tried once more right away (owner, 2026-12-31). */
	private RouteClient.Road osrmTwice(List<RouteClient.Point> points) {
		try {
			return this.osrm.route(points);
		}
		catch (RuntimeException ex) {
			return this.osrm.route(points);
		}
	}

	/** The road if it arrives within {@code wait} (zero = only if done now); null otherwise. Never cancels the call. */
	private static RouteClient.Road ready(java.util.concurrent.CompletableFuture<RouteClient.Road> call, Duration wait) {
		if (call == null) {
			return null;
		}
		if (wait.isZero() || call.isDone()) {
			return call.isDone() && !call.isCompletedExceptionally() ? call.getNow(null) : null;
		}
		try {
			return call.get(wait.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return null;
		}
		catch (Exception ex) {
			return null;
		}
	}

	/** Tests: forget the cached answers and the pauses. */
	void forget() {
		this.cache.clear();
		this.shapes.clear();
		this.inFlight.clear();
		this.googlePausedUntil = Instant.MIN;
		this.osrmPausedUntil = Instant.MIN;
	}

	private RouteClient.Road osrmFailed(Throwable failure) {
		Throwable ex = (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null)
				? failure.getCause() : failure;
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
