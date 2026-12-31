package ma.atlaswings.backoffice.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import ma.atlaswings.backoffice.FakeRouteClient;
import ma.atlaswings.backoffice.MutableClock;
import ma.atlaswings.backoffice.routing.RouteClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Google first, OpenStreetMap (OSRM) as the fallback, then the estimate (owner, 2026-12-30). Google is a local stub
 * and OSRM a fake: never the real services.
 */
class TransferRouterTests {

	private HttpServer google;

	private final AtomicInteger googleCalls = new AtomicInteger();

	private final AtomicInteger status = new AtomicInteger(200);

	private volatile long googleDelayMillis;

	private final java.util.List<String> fieldMasks = new java.util.concurrent.CopyOnWriteArrayList<>();

	private final java.util.List<String> googleBodies = new java.util.concurrent.CopyOnWriteArrayList<>();

	private final MutableClock clock = new MutableClock();

	private final FakeRouteClient osrm = new FakeRouteClient();

	@BeforeEach
	void start() throws Exception {
		this.google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.google.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
		this.google.createContext("/", (exchange) -> {
			this.googleCalls.incrementAndGet();
			this.fieldMasks.add(exchange.getRequestHeaders().getFirst("X-Goog-FieldMask"));
			this.googleBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			if (this.googleDelayMillis > 0) {
				try {
					Thread.sleep(this.googleDelayMillis);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			byte[] bytes = ("{\"routes\":[{\"distanceMeters\":20460,\"duration\":\"1500s\","
					+ "\"polyline\":{\"encodedPolyline\":\"_p~iF~ps|U_ulLnnqC\"}}]}")
				.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(this.status.get(), bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		this.google.start();
	}

	@AfterEach
	void stop() {
		this.google.stop(0);
	}

	private TransferRouter router(String key, RouteClient osrm) {
		return new TransferRouter(key, this.clock, null, osrm,
				URI.create("http://127.0.0.1:" + this.google.getAddress().getPort() + "/route"));
	}

	@Test
	void googleFirstCached24Hours() {
		TransferRouter router = router("test-key", this.osrm);
		// (POST /route waits for the shape; the quote takes it only when ready.)
		TransferRouter.Route route = router.route(31.60, -8.03, 31.63, -7.99, Duration.ofSeconds(2));
		// Km and minutes from Google; the road's SHAPE from OSRM, asked at the same time (Google's Routes content may
		// not be stored or drawn on a non-Google map, Maps Service Specific Terms 20.2). Google gives no shape.
		assertThat(route.source()).isEqualTo("google");
		assertThat(route.km()).isEqualTo(20.5);
		assertThat(route.minutes()).isEqualTo(25);
		assertThat(route.geometry()).isNotBlank().isNotEqualTo("_p~iF~ps|U_ulLnnqC");
		assertThat(this.fieldMasks.get(0)).isEqualTo("routes.distanceMeters,routes.duration");
		assertThat(this.osrm.calls).hasSize(1);
		// Within 10 minutes: both from the caches.
		this.clock.advance(Duration.ofMinutes(9));
		assertThat(router.route(31.60, -8.03, 31.63, -7.99).geometry()).isEqualTo(route.geometry());
		assertThat(this.googleCalls.get()).isEqualTo(1);
		assertThat(this.osrm.calls).hasSize(1);
		// The Google answer is kept 24 h; the shape on its own 10 minutes, then asked again.
		this.clock.advance(Duration.ofHours(14));
		assertThat(router.route(31.60, -8.03, 31.63, -7.99, Duration.ofSeconds(2)).geometry())
			.isEqualTo(route.geometry());
		assertThat(this.googleCalls.get()).isEqualTo(1);
		assertThat(this.osrm.calls).hasSize(2);
		// OSRM down: the km still from Google, no shape (null, never a fake road).
		this.osrm.down = true;
		this.clock.advance(Duration.ofHours(11));
		TransferRouter.Route noShape = router.route(31.60, -8.03, 31.63, -7.99, Duration.ofSeconds(2));
		assertThat(noShape.source()).isEqualTo("google");
		assertThat(noShape.geometry()).isNull();
		assertThat(this.googleCalls.get()).isEqualTo(2);
	}

	@Test
	void noKeyGivesTheOpenStreetMapRoadCachedTenMinutes() {
		TransferRouter router = router("", this.osrm);
		TransferRouter.Route route = router.route(31.60, -8.03, 31.63, -7.99);
		TransferRouter.Route estimate = TransferRouter.estimate(31.60, -8.03, 31.63, -7.99);
		// The fake road: 1.3 x the straight line, 1 minute per straight km.
		assertThat(route.source()).isEqualTo("osrm");
		assertThat(route.km()).isCloseTo(estimate.km(), org.assertj.core.data.Offset.offset(0.2));
		// OSRM's road shape is kept; an estimate never has one (never a fake road).
		assertThat(route.geometry()).isNotBlank();
		assertThat(estimate.geometry()).isNull();
		assertThat(this.googleCalls.get()).isZero();
		this.clock.advance(Duration.ofMinutes(9));
		router.route(31.60, -8.03, 31.63, -7.99);
		assertThat(this.osrm.calls).hasSize(1);
		this.clock.advance(Duration.ofMinutes(2));
		router.route(31.60, -8.03, 31.63, -7.99);
		assertThat(this.osrm.calls).hasSize(2);
		assertThat(this.osrm.calls.get(0))
			.isEqualTo(List.of(new RouteClient.Point(31.60, -8.03), new RouteClient.Point(31.63, -7.99)));
	}

	@Test
	void osrmDownGivesTheEstimateAndPausesOsrmSeconds() {
		this.osrm.down = true;
		TransferRouter router = router("", this.osrm);
		assertThat(router.route(31.60, -8.03, 31.63, -7.99))
			.isEqualTo(TransferRouter.estimate(31.60, -8.03, 31.63, -7.99));
		// A fast failure is tried once more right away (owner, 2026-12-31): 2 calls.
		assertThat(this.osrm.calls).hasSize(2);
		// Paused 15 seconds: another trip does not ask OSRM.
		router.route(31.50, -8.00, 31.70, -7.90);
		assertThat(this.osrm.calls).hasSize(2);
		// An estimate is never cached: once the pause is over, OSRM is asked again for the same trip.
		this.clock.advance(Duration.ofSeconds(16));
		this.osrm.down = false;
		assertThat(router.route(31.40, -8.00, 31.70, -7.90).source()).isEqualTo("osrm");
		assertThat(router.route(31.60, -8.03, 31.63, -7.99).source()).isEqualTo("osrm");
		// No OSRM at all (old constructor): the estimate, as before.
		assertThat(new TransferRouter("", this.clock).route(31.60, -8.03, 31.63, -7.99).source())
			.isEqualTo("estimate");
	}

	@Test
	void googleQuotaOrDeniedIsPausedTenMinutes() {
		for (int code : new int[] { 429, 403 }) {
			this.googleCalls.set(0);
			this.osrm.reset();
			this.status.set(code);
			TransferRouter router = router("test-key", this.osrm);
			assertThat(router.route(31.60, -8.03, 31.63, -7.99).source()).as("" + code).isEqualTo("osrm");
			// Paused: other trips go straight to OSRM.
			assertThat(router.route(31.50, -8.00, 31.70, -7.90).source()).isEqualTo("osrm");
			assertThat(this.googleCalls.get()).as("" + code).isEqualTo(1);
			// The fallback answer is kept 10 minutes only, and the pause ends: Google again.
			this.status.set(200);
			this.clock.advance(Duration.ofMinutes(11));
			assertThat(router.route(31.60, -8.03, 31.63, -7.99).source()).isEqualTo("google");
			assertThat(this.googleCalls.get()).isEqualTo(2);
		}
	}

	@Test
	void googleRetriesOnceAndItinerariesUseOsrmOnly() {
		// A Google 500: tried once more right away, then the road.
		java.util.concurrent.atomic.AtomicInteger fails = new java.util.concurrent.atomic.AtomicInteger(1);
		this.google.removeContext("/");
		this.google.createContext("/", (exchange) -> {
			this.googleCalls.incrementAndGet();
			this.googleBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			byte[] bytes = ("{\"routes\":[{\"distanceMeters\":20460,\"duration\":\"1500s\","
					+ "\"polyline\":{\"encodedPolyline\":\"_p~iF~ps|U_ulLnnqC\"}}]}").getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders((fails.getAndDecrement() > 0) ? 500 : 200, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		TransferRouter router = router("test-key", this.osrm);
		assertThat(router.route(31.60, -8.03, 31.63, -7.99).source()).isEqualTo("google");
		assertThat(this.googleCalls.get()).isEqualTo(2);
		// Option itineraries: OSRM only (never Google); a failure is tried once more, then straight lines.
		ma.atlaswings.backoffice.routing.RoutingService routing = new ma.atlaswings.backoffice.routing.RoutingService(
				this.osrm);
		List<RouteClient.Point> three = List.of(new RouteClient.Point(31.60, -8.03), new RouteClient.Point(31.62, -8.00),
				new RouteClient.Point(31.63, -7.99));
		int before = this.googleCalls.get();
		assertThat(routing.route(three, false).source()).isEqualTo("osrm");
		assertThat(this.googleCalls.get()).isEqualTo(before);
		this.osrm.reset();
		this.osrm.down = true;
		assertThat(routing.route(three, false).source()).isEqualTo("straight");
		assertThat(this.osrm.calls).hasSize(2);
	}

	@Test
	void slowRoutersNeverMakeTheQuoteWaitLong() {
		this.googleDelayMillis = 10_000;
		RouteClient slow = (points) -> {
			try {
				Thread.sleep(10_000);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			return new RouteClient.Road("", 1000, 60);
		};
		TransferRouter router = router("test-key", slow);
		long start = System.nanoTime();
		TransferRouter.Route route = router.route(31.60, -8.03, 31.63, -7.99);
		long millis = (System.nanoTime() - start) / 1_000_000;
		assertThat(route.source()).isEqualTo("estimate");
		assertThat(millis).isLessThan(7_500);
		// Google paused after its timeout; OSRM is only late (not a failure: not paused), so the next trip waits for
		// it once more at most STEP_TIMEOUT, never longer.
		start = System.nanoTime();
		assertThat(router.route(31.50, -8.00, 31.70, -7.90).source()).isEqualTo("estimate");
		assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(3_700);
	}

	@Test
	void theSecondAskGetsTheLateRoadNeverACachedEstimate() throws Exception {
		// No Google, OSRM slower than the 3 s the first ask waits (a cold connection, our 1-per-second queue).
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		RouteClient slow = (points) -> {
			calls.incrementAndGet();
			try {
				Thread.sleep(4_500);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			return this.osrm.route(points);
		};
		TransferRouter router = router("", slow);
		// The first ask (POST /route, 4 s): too late, the estimate (no road).
		TransferRouter.Route first = router.route(31.60, -8.03, 31.63, -7.99, Duration.ofSeconds(4));
		assertThat(first.source()).isEqualTo("estimate");
		assertThat(first.geometry()).isNull();
		// The second ask: no cached estimate; it waits for the SAME call in flight and takes its road and km.
		long start = System.nanoTime();
		TransferRouter.Route second = router.route(31.60, -8.03, 31.63, -7.99, Duration.ofSeconds(4));
		assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(2_000);
		assertThat(second.source()).isEqualTo("osrm");
		assertThat(second.geometry()).isNotBlank();
		assertThat(calls.get()).isEqualTo(1);
		// The quote after it: the same source and km as the drawn road, at once, and no new call.
		start = System.nanoTime();
		TransferRouter.Route quote = router.route(31.60, -8.03, 31.63, -7.99);
		assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(200);
		assertThat(quote).isEqualTo(second);
		assertThat(calls.get()).isEqualTo(1);
	}

	@Test
	void aBookingWaitsLongerForTheRoadThanAQuote() {
		// No Google, OSRM slower than a quote's 3 s (a cold connection): the booking still gets the road.
		RouteClient slow = (points) -> {
			try {
				Thread.sleep(4_500);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			return this.osrm.route(points);
		};
		TransferRouter router = router("", slow);
		long start = System.nanoTime();
		TransferRouter.Route booked = router.routeToBook(31.60, -8.03, 31.63, -7.99);
		assertThat((System.nanoTime() - start) / 1_000_000).isBetween(4_000L, 7_000L);
		assertThat(booked.source()).isEqualTo("osrm");
		assertThat(router.cachedShape(31.60, -8.03, 31.63, -7.99)).isNotBlank();
		// A quote for other points does not wait that long: the estimate after 3 s.
		assertThat(router.route(31.50, -8.00, 31.70, -7.90).source()).isEqualTo("estimate");
	}

	@Test
	void aLateShapeIsKeptNotPausedAndAskedOnce() throws Exception {
		// A slow OSRM (our 1-per-second queue, a busy moment): 1.2 s a call.
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		RouteClient slow = (points) -> {
			calls.incrementAndGet();
			try {
				Thread.sleep(1_200);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			return this.osrm.route(points);
		};
		TransferRouter router = router("test-key", slow);
		// The quote: Google's km at once, no shape yet (the quote never waits for it).
		long start = System.nanoTime();
		TransferRouter.Route quote = router.route(31.60, -8.03, 31.63, -7.99);
		assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(1_000);
		assertThat(quote.source()).isEqualTo("google");
		assertThat(quote.geometry()).isNull();
		// The late shape was not cancelled: it lands in the cache (the booking takes it from there).
		Thread.sleep(1_600);
		assertThat(router.cachedShape(31.60, -8.03, 31.63, -7.99)).isNotBlank();
		assertThat(router.route(31.60, -8.03, 31.63, -7.99).geometry()).isNotBlank();
		assertThat(calls.get()).isEqualTo(1);
		// Being late paused nothing: POST /route (waits up to 4 s) gets another trip's shape.
		TransferRouter.Route road = router.route(31.50, -8.00, 31.70, -7.90, Duration.ofSeconds(4));
		assertThat(road.geometry()).isNotBlank();
		// The same points asked twice at once: one OSRM call.
		int before = calls.get();
		java.util.concurrent.ExecutorService two = java.util.concurrent.Executors.newFixedThreadPool(2);
		java.util.concurrent.Future<TransferRouter.Route> a = two
			.submit(() -> router.route(31.40, -8.00, 31.70, -7.90, Duration.ofSeconds(4)));
		java.util.concurrent.Future<TransferRouter.Route> b = two
			.submit(() -> router.route(31.40, -8.00, 31.70, -7.90, Duration.ofSeconds(4)));
		assertThat(a.get().geometry()).isNotBlank().isEqualTo(b.get().geometry());
		assertThat(calls.get()).isEqualTo(before + 1);
		two.shutdown();
	}

}
