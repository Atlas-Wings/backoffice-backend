package ma.atlaswings.backoffice;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import ma.atlaswings.backoffice.routing.Polyline;
import ma.atlaswings.backoffice.routing.RouteClient;

/**
 * OSRM without the network. A "road" route: the points with a midpoint added between each pair,
 * {@link #factor} (1.3) x the straight distance, 1 minute per km. {@link #down} = OSRM fails (timeout).
 */
public class FakeRouteClient implements RouteClient {

	public final List<List<Point>> calls = new CopyOnWriteArrayList<>();

	public volatile boolean down;

	/** Road km = this x the straight line (1.3 by default). */
	public volatile double factor = 1.3;

	@Override
	public Road route(List<Point> points) {
		this.calls.add(points);
		if (this.down) {
			throw new IllegalStateException("request timed out");
		}
		List<Point> line = new ArrayList<>();
		double km = 0;
		for (int i = 0; i < points.size(); i++) {
			if (i > 0) {
				Point a = points.get(i - 1);
				Point b = points.get(i);
				line.add(new Point((a.lat() + b.lat()) / 2 + 0.01, (a.lng() + b.lng()) / 2));
				km += ma.atlaswings.backoffice.product.PickupZones.distanceKm(a.lat(), a.lng(), b.lat(), b.lng());
			}
			line.add(points.get(i));
		}
		return new Road(Polyline.encode(line), km * this.factor * 1000, km * 60);
	}

	public void reset() {
		this.calls.clear();
		this.down = false;
		this.factor = 1.3;
	}

}
