package ma.atlaswings.backoffice.routing;

import java.util.List;

/** A road router (OSRM today). Tests use a fake: they never call the real service. */
public interface RouteClient {

	/**
	 * The road route through these points, in order.
	 * @throws RuntimeException when the router fails, times out or finds no route
	 */
	Road route(List<Point> points);

	record Point(double lat, double lng) {
	}

	/** @param geometry encoded polyline (precision 5); @param meters and @param seconds from the router */
	record Road(String geometry, double meters, double seconds) {
	}

}
