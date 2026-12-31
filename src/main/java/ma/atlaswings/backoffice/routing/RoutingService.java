package ma.atlaswings.backoffice.routing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.PickupZones;
import ma.atlaswings.backoffice.product.ProductRequest.ItineraryRoute;
import ma.atlaswings.backoffice.routing.RouteClient.Point;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.stereotype.Service;

/**
 * Road routes for option itineraries (design/option-itinerary). Owner, 2026-12-31 (real roads): Google first when a
 * server key is set and there are at most 12 points, then OSRM (a failure is tried once more), then straight segments
 * (source "straight"). Road results are cached by the points (preview and save); a straight one never is.
 */
@Service
public class RoutingService {

	private static final Logger logger = LoggerFactory.getLogger(RoutingService.class);

	static final int MAX_POINTS = 25;

	static final int CACHE_SIZE = 500;

	private final RouteClient client;

	/** Google's road (TransferRouter holds the key and its pauses); none in tests without a router. */
	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.transfer.TransferRouter> google;

	/** Road routes only (a straight one is never cached, so a retry tries OSRM again). */
	private final Map<List<Point>, ItineraryRoute> cache = Collections
		.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<List<Point>, ItineraryRoute> eldest) {
				return size() > CACHE_SIZE;
			}
		});

	public RoutingService(RouteClient client,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.transfer.TransferRouter> google) {
		this.client = client;
		this.google = google;
	}

	/**
	 * The route through the points, in order; null with fewer than 2 points.
	 * @param useCache false = ask the router again (retry)
	 */
	public ItineraryRoute route(List<Point> points, boolean useCache) {
		if (points == null || points.size() < 2) {
			return null;
		}
		List<Point> key = List.copyOf(points);
		if (useCache) {
			ItineraryRoute cached = this.cache.get(key);
			if (cached != null) {
				return cached;
			}
		}
		ma.atlaswings.backoffice.transfer.TransferRouter router = this.google.getIfAvailable();
		RouteClient.Road road = (router != null) ? router.googleRoad(key) : null;
		String source = "google";
		if (road == null || road.geometry() == null) {
			road = osrm(key);
			source = "osrm";
		}
		if (road == null) {
			return straight(key);
		}
		ItineraryRoute route = new ItineraryRoute(road.geometry(),
				BigDecimal.valueOf(road.meters() / 1000).setScale(1, RoundingMode.HALF_UP),
				(int) Math.round(road.seconds() / 60), source);
		this.cache.put(key, route);
		return route;
	}

	/** OSRM, tried once more when it fails; null when both tries fail. */
	private RouteClient.Road osrm(List<Point> key) {
		for (int attempt = 1; attempt <= 2; attempt++) {
			try {
				return this.client.route(key);
			}
			catch (RuntimeException ex) {
				if (attempt == 2) {
					logger.warn("Road route unavailable, using straight lines: {}", ex.getMessage());
				}
			}
		}
		return null;
	}

	/** Straight segments between the points (OSRM failed): no duration. */
	static ItineraryRoute straight(List<Point> points) {
		double km = 0;
		for (int i = 1; i < points.size(); i++) {
			km += PickupZones.distanceKm(points.get(i - 1).lat(), points.get(i - 1).lng(), points.get(i).lat(),
					points.get(i).lng());
		}
		return new ItineraryRoute(Polyline.encode(points), BigDecimal.valueOf(km).setScale(1, RoundingMode.HALF_UP),
				null, "straight");
	}

	/**
	 * POST /api/routing/preview: 2 to 25 valid points.
	 * @throws ApiException 400 invalid_points
	 */
	public ItineraryRoute preview(List<Point> points) {
		List<String> reasons = new ArrayList<>();
		if (points == null || points.size() < 2 || points.size() > MAX_POINTS) {
			reasons.add("points: 2 to " + MAX_POINTS + " points");
		}
		else {
			for (int i = 0; i < points.size(); i++) {
				Point p = points.get(i);
				if (p == null || !PickupZones.validPoint(p.lat(), p.lng())) {
					reasons.add("points[" + i + "]: lat -90 to 90 and lng -180 to 180");
				}
			}
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_points", "The points are not valid", reasons);
		}
		return route(points, true);
	}

	public void clearCache() {
		this.cache.clear();
	}

}
