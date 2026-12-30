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

	private final MutableClock clock = new MutableClock();

	private final FakeRouteClient osrm = new FakeRouteClient();

	@BeforeEach
	void start() throws Exception {
		this.google = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.google.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
		this.google.createContext("/", (exchange) -> {
			this.googleCalls.incrementAndGet();
			if (this.googleDelayMillis > 0) {
				try {
					Thread.sleep(this.googleDelayMillis);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			byte[] bytes = "{\"routes\":[{\"distanceMeters\":20460,\"duration\":\"1500s\"}]}"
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
		TransferRouter.Route route = router.route(31.60, -8.03, 31.63, -7.99);
		assertThat(route).isEqualTo(new TransferRouter.Route(20.5, 25, "google"));
		this.clock.advance(Duration.ofHours(23));
		router.route(31.60, -8.03, 31.63, -7.99);
		assertThat(this.googleCalls.get()).isEqualTo(1);
		assertThat(this.osrm.calls).isEmpty();
		this.clock.advance(Duration.ofHours(2));
		router.route(31.60, -8.03, 31.63, -7.99);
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
	void osrmDownGivesTheEstimateAndPausesOsrmOneMinute() {
		this.osrm.down = true;
		TransferRouter router = router("", this.osrm);
		assertThat(router.route(31.60, -8.03, 31.63, -7.99))
			.isEqualTo(TransferRouter.estimate(31.60, -8.03, 31.63, -7.99));
		// Paused: another trip does not ask OSRM.
		router.route(31.50, -8.00, 31.70, -7.90);
		assertThat(this.osrm.calls).hasSize(1);
		this.clock.advance(Duration.ofSeconds(61));
		this.osrm.down = false;
		assertThat(router.route(31.40, -8.00, 31.70, -7.90).source()).isEqualTo("osrm");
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
		// Both paused 1 minute after a timeout: the next trip answers at once.
		start = System.nanoTime();
		assertThat(router.route(31.50, -8.00, 31.70, -7.90).source()).isEqualTo("estimate");
		assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(500);
	}

}
