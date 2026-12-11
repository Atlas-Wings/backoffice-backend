package ma.atlaswings.backoffice.routing;

import java.util.ArrayList;
import java.util.List;

import ma.atlaswings.backoffice.routing.RouteClient.Point;

/** Google's encoded polyline format, precision 5 (what OSRM sends and Leaflet plugins read). */
public final class Polyline {

	private Polyline() {
	}

	public static String encode(List<Point> points) {
		StringBuilder out = new StringBuilder();
		long lastLat = 0;
		long lastLng = 0;
		for (Point p : points) {
			long lat = Math.round(p.lat() * 1e5);
			long lng = Math.round(p.lng() * 1e5);
			value(lat - lastLat, out);
			value(lng - lastLng, out);
			lastLat = lat;
			lastLng = lng;
		}
		return out.toString();
	}

	public static List<Point> decode(String encoded) {
		List<Point> points = new ArrayList<>();
		int[] index = { 0 };
		long lat = 0;
		long lng = 0;
		while (index[0] < encoded.length()) {
			lat += next(encoded, index);
			lng += next(encoded, index);
			points.add(new Point(lat / 1e5, lng / 1e5));
		}
		return points;
	}

	private static void value(long value, StringBuilder out) {
		long v = (value < 0) ? ~(value << 1) : (value << 1);
		while (v >= 0x20) {
			out.append((char) ((0x20 | (v & 0x1f)) + 63));
			v >>= 5;
		}
		out.append((char) (v + 63));
	}

	private static long next(String encoded, int[] index) {
		long result = 0;
		int shift = 0;
		int b;
		do {
			b = encoded.charAt(index[0]++) - 63;
			result |= (long) (b & 0x1f) << shift;
			shift += 5;
		}
		while (b >= 0x20);
		return ((result & 1) != 0) ? ~(result >> 1) : (result >> 1);
	}

}
