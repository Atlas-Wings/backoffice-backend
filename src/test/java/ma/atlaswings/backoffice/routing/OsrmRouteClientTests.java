package ma.atlaswings.backoffice.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;
import ma.atlaswings.backoffice.routing.RouteClient.Point;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The OSRM client against a local stub (never the real service): URL, User-Agent, parsing, errors, pace. */
class OsrmRouteClientTests {

	private HttpServer server;

	private final List<String> paths = new CopyOnWriteArrayList<>();

	private final List<String> agents = new CopyOnWriteArrayList<>();

	private final List<Long> times = new CopyOnWriteArrayList<>();

	private final AtomicInteger status = new AtomicInteger(200);

	private volatile String body = "{\"code\":\"Ok\",\"routes\":[{\"geometry\":\"_p~iF~ps|U_ulLnnqC\","
			+ "\"distance\":63412.5,\"duration\":4310.2}]}";

	@BeforeEach
	void start() throws Exception {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/", (exchange) -> {
			this.paths.add(exchange.getRequestURI().toString());
			this.agents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
			this.times.add(System.currentTimeMillis());
			byte[] bytes = this.body.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(this.status.get(), bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		this.server.start();
	}

	@AfterEach
	void stop() {
		this.server.stop(0);
	}

	@Test
	void callsDrivingRouteWithTheAppUserAgentAndReadsTheRoute() {
		OsrmRouteClient client = client();
		RouteClient.Road road = client.route(List.of(new Point(31.6295, -7.9811), new Point(31.33, -7.78)));
		assertThat(this.paths.get(0)).isEqualTo(
				"/route/v1/driving/-7.981100,31.629500;-7.780000,31.330000?overview=full&geometries=polyline&steps=false");
		assertThat(this.agents.get(0)).isEqualTo("AtlasWingsBackoffice/1.0 (+https://atlaswings.ma)");
		assertThat(road.geometry()).isEqualTo("_p~iF~ps|U_ulLnnqC");
		assertThat(road.meters()).isEqualTo(63412.5);
		assertThat(road.seconds()).isEqualTo(4310.2);
	}

	@Test
	void errorsThrowSoTheServiceFallsBackToStraightLines() {
		OsrmRouteClient client = client();
		List<Point> points = List.of(new Point(31.6, -7.9), new Point(31.3, -7.7));
		this.status.set(503);
		assertThatThrownBy(() -> client.route(points)).hasMessageContaining("503");
		this.status.set(200);
		this.body = "{\"code\":\"NoRoute\",\"routes\":[]}";
		assertThatThrownBy(() -> client.route(points)).hasMessageContaining("no route");
		OsrmRouteClient nowhere = new OsrmRouteClient("http://127.0.0.1:1");
		assertThatThrownBy(() -> nowhere.route(points)).isInstanceOf(IllegalStateException.class);
		RoutingService routing = new RoutingService(nowhere,
				new org.springframework.beans.factory.support.StaticListableBeanFactory()
					.getBeanProvider(ma.atlaswings.backoffice.transfer.TransferRouter.class));
		assertThat(routing.route(points, true).source()).isEqualTo("straight");
	}

	@Test
	void atMostOneCallPerSecond() {
		OsrmRouteClient client = client();
		List<Point> points = List.of(new Point(31.6, -7.9), new Point(31.3, -7.7));
		// The client waits 1 s between the STARTS of its calls. Timed on the client side: the fake server's receive
		// times can come closer when the first call is slow to connect (seen under load in a full run).
		long start = System.currentTimeMillis();
		client.route(points);
		client.route(points);
		assertThat(System.currentTimeMillis() - start).isGreaterThanOrEqualTo(990);
		assertThat(this.times).hasSize(2);
	}

	@Test
	void polylineRoundTrip() {
		List<Point> points = List.of(new Point(38.5, -120.2), new Point(40.7, -120.95), new Point(43.252, -126.453));
		// Google's documented example.
		assertThat(Polyline.encode(points)).isEqualTo("_p~iF~ps|U_ulLnnqC_mqNvxq`@");
		assertThat(Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@")).isEqualTo(points);
	}

	private OsrmRouteClient client() {
		return new OsrmRouteClient("http://127.0.0.1:" + this.server.getAddress().getPort() + "/");
	}

}
