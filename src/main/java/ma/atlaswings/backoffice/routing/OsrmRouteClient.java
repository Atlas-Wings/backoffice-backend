package ma.atlaswings.backoffice.routing;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The free OSRM demo router (router.project-osrm.org): driving, overview=full, polyline. 5 s
 * timeout, a User-Agent naming the app (no personal data), at most 1 request per second (calls
 * wait their turn). Low volume by design: only when an itinerary is saved or previewed.
 */
@Component
public class OsrmRouteClient implements RouteClient {

	static final Duration TIMEOUT = Duration.ofSeconds(5);

	static final String USER_AGENT = "AtlasWingsBackoffice/1.0 (+https://atlaswings.ma)";

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	private final JsonMapper json = JsonMapper.builder().build();

	private final String baseUrl;

	private long lastCall;

	public OsrmRouteClient(@Value("${app.routing.osrm-url:https://router.project-osrm.org}") String baseUrl) {
		this.baseUrl = baseUrl.replaceAll("/+$", "");
	}

	@Override
	public Road route(List<Point> points) {
		String coordinates = points.stream()
			.map((p) -> String.format(Locale.ROOT, "%.6f,%.6f", p.lng(), p.lat()))
			.collect(Collectors.joining(";"));
		URI uri = URI.create(this.baseUrl + "/route/v1/driving/" + coordinates
				+ "?overview=full&geometries=polyline&steps=false");
		waitTurn();
		try {
			HttpResponse<String> response = this.http.send(HttpRequest.newBuilder(uri)
				.timeout(TIMEOUT)
				.header("User-Agent", USER_AGENT)
				.header("Accept", "application/json")
				.GET()
				.build(), HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200) {
				throw new IllegalStateException("OSRM answered " + response.statusCode());
			}
			JsonNode body = this.json.readTree(response.body());
			JsonNode route = body.path("routes").path(0);
			if (!body.path("code").isString() || !"Ok".equals(body.path("code").asString()) || route.isMissingNode()) {
				throw new IllegalStateException("OSRM found no route");
			}
			return new Road(route.path("geometry").asString(), route.path("distance").asDouble(),
					route.path("duration").asDouble());
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted", ex);
		}
		catch (java.io.IOException ex) {
			throw new IllegalStateException("OSRM unreachable", ex);
		}
	}

	/** At most one call per second, for every caller of this app. */
	private synchronized void waitTurn() {
		long wait = this.lastCall + 1000 - System.currentTimeMillis();
		if (wait > 0) {
			try {
				Thread.sleep(wait);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
		this.lastCall = System.currentTimeMillis();
	}

}
