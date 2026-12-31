package ma.atlaswings.backoffice.routing;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Owner, 2026-12-31 (real roads): stored option itineraries with 2 or more stops whose route is "straight" or missing
 * are asked again in the background, at most one per second, and saved when a road service answers. Good routes are
 * never touched. The save only happens while the stops are still the ones that were routed.
 */
@Component
public class ItineraryRepair {

	private static final Logger logger = LoggerFactory.getLogger(ItineraryRepair.class);

	/** At most this many routes per run (one per second). */
	static final int PER_RUN = 20;

	private final JdbcTemplate jdbc;

	private final RoutingService routing;

	private final boolean enabled;

	private final JsonMapper json = JsonMapper.builder().build();

	public ItineraryRepair(JdbcTemplate jdbc, RoutingService routing,
			@Value("${app.routing.repair-enabled:true}") boolean enabled) {
		this.jdbc = jdbc;
		this.routing = routing;
		this.enabled = enabled;
	}

	@Scheduled(initialDelay = 120_000, fixedDelay = 600_000)
	void run() {
		if (this.enabled) {
			repair(PER_RUN, 1000);
		}
	}

	/** One pass; returns how many routes were saved as roads. @param pauseMillis the wait between two routes */
	public int repair(int max, long pauseMillis) {
		int asked = 0;
		int saved = 0;
		List<Object[]> todo = new ArrayList<>();
		this.jdbc.query("SELECT id, options::text AS options FROM products WHERE options IS NOT NULL", (rs) -> {
			JsonNode options = this.json.readTree(rs.getString("options"));
			for (int i = 0; i < options.size(); i++) {
				JsonNode itinerary = options.get(i).path("itinerary");
				JsonNode stops = itinerary.path("stops");
				JsonNode route = itinerary.path("route");
				boolean bad = route.isMissingNode() || route.isNull() || "straight".equals(route.path("source").asString(""));
				if (stops.isArray() && stops.size() >= 2 && bad) {
					todo.add(new Object[] { rs.getObject("id", UUID.class), i, stops });
				}
			}
		});
		for (Object[] item : todo) {
			if (asked >= max) {
				break;
			}
			JsonNode stops = (JsonNode) item[2];
			List<RouteClient.Point> points = new ArrayList<>();
			for (JsonNode stop : stops) {
				if (!stop.path("lat").isNumber() || !stop.path("lng").isNumber()) {
					points = null;
					break;
				}
				points.add(new RouteClient.Point(stop.get("lat").asDouble(), stop.get("lng").asDouble()));
			}
			if (points == null) {
				continue;
			}
			if (asked > 0 && pauseMillis > 0) {
				try {
					Thread.sleep(pauseMillis);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					break;
				}
			}
			asked++;
			ProductRequest.ItineraryRoute road = this.routing.route(points, false);
			if (road == null || "straight".equals(road.source())) {
				continue;
			}
			int index = (Integer) item[1];
			saved += this.jdbc.update("""
					UPDATE products SET options = jsonb_set(options, ?::text[], ?::jsonb)
					WHERE id = ? AND options -> ? -> 'itinerary' -> 'stops' = ?::jsonb""",
					"{" + index + ",itinerary,route}", this.json.writeValueAsString(road), item[0], index,
					stops.toString());
		}
		if (saved > 0) {
			logger.info("Itinerary repair: {} straight route(s) replaced by a road", saved);
		}
		return saved;
	}

}
