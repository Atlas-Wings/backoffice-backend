package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The zones of a transfer product (design/transfer-product/zones-contract.md, owner 2026-12-25). CITY_TO_CITY and
 * GOLF: rings around one center ("radius"). AIRPORT and IN_CITY: drawn polygons ("drawn"). Price = EUR added to each
 * leg; null = free. GOLF rings only mark where the car picks up: they have no price (the product has one fixed price).
 */
public final class TransferZones {

	public static final String RADIUS = "radius";

	public static final String DRAWN = "drawn";

	static final int RINGS_MAX = 10;

	static final BigDecimal RADIUS_MAX = new BigDecimal("300");

	static final int POLYGONS_MAX = 20;

	static final int POINTS_MIN = 3;

	static final int POINTS_MAX = 100;

	static final int NAME_MAX = 80;

	static final BigDecimal PRICE_MAX = new BigDecimal("100000");

	private TransferZones() {
	}

	/** @param mode radius or drawn; only the fields of the mode are kept */
	public record Zones(String mode, Center center, List<Ring> rings, List<Polygon> polygons) {
	}

	public record Center(Double lat, Double lng, String label) {
	}

	/** @param radiusKm more than 0, 300 at most, one decimal */
	public record Ring(UUID id, BigDecimal radiusKm, BigDecimal price) {
	}

	public record Polygon(UUID id, String name, List<Point> points, BigDecimal price) {
	}

	public record Point(Double lat, Double lng) {
	}

	/** The zone a point is in. name: polygons only; radiusKm: rings only. price 2 decimals, 0.00 = free. */
	public record Match(UUID id, String name, BigDecimal radiusKm, BigDecimal price) {
	}

	/** The mode a kind uses, or null (no kind). */
	static String modeOf(String kind) {
		if ("CITY_TO_CITY".equals(kind) || "GOLF".equals(kind)) {
			return RADIUS;
		}
		if ("AIRPORT".equals(kind) || "IN_CITY".equals(kind)) {
			return DRAWN;
		}
		return null;
	}

	/** Cleans the zones of one product (null = none). Ids are filled in for new rings and polygons. */
	static Zones check(String kind, Zones value, List<String> reasons) {
		if (value == null) {
			return null;
		}
		String expected = modeOf(kind);
		if (expected == null) {
			return null;
		}
		if (!expected.equals(value.mode())) {
			reasons.add("zones.mode: radius for CITY_TO_CITY and GOLF, drawn for AIRPORT and IN_CITY");
			return null;
		}
		if (RADIUS.equals(expected)) {
			return new Zones(RADIUS, center(value.center(), reasons), rings(value.rings(), "GOLF".equals(kind), reasons),
					null);
		}
		return new Zones(DRAWN, null, null, polygons(value.polygons(), reasons));
	}

	private static Center center(Center value, List<String> reasons) {
		if (value == null) {
			reasons.add("zones.center: required");
			return null;
		}
		point(value.lat(), value.lng(), "zones.center", reasons);
		String label = (value.label() != null && !value.label().isBlank()) ? value.label().strip() : null;
		if (label != null && label.length() > NAME_MAX) {
			reasons.add("zones.center.label: " + NAME_MAX + " characters at most");
		}
		return new Center(value.lat(), value.lng(), label);
	}

	private static List<Ring> rings(List<Ring> values, boolean golf, List<String> reasons) {
		List<Ring> out = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > RINGS_MAX) {
			reasons.add("zones.rings: 1 to " + RINGS_MAX + " rings");
			return out;
		}
		Set<UUID> ids = new HashSet<>();
		BigDecimal previous = null;
		for (int i = 0; i < values.size(); i++) {
			Ring ring = values.get(i);
			String at = "zones.rings[" + i + "]";
			if (ring == null) {
				reasons.add(at + ": required");
				continue;
			}
			BigDecimal km = ring.radiusKm();
			if (km == null || km.signum() <= 0 || km.compareTo(RADIUS_MAX) > 0 || km.stripTrailingZeros().scale() > 1) {
				reasons.add(at + ".radiusKm: more than 0 and 300 km at most, 1 decimal at most");
				km = null;
			}
			else {
				km = km.setScale(1, RoundingMode.UNNECESSARY);
				if (previous != null && km.compareTo(previous) <= 0) {
					reasons.add(at + ".radiusKm: must be bigger than the ring before");
				}
				previous = km;
			}
			UUID id = (ring.id() != null) ? ring.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			if (golf && ring.price() != null && ring.price().signum() != 0) {
				reasons.add(at + ".price: golf rings have no price (leave it out)");
			}
			out.add(new Ring(id, km, golf ? null : price(ring.price(), at + ".price", reasons)));
		}
		return out;
	}

	private static List<Polygon> polygons(List<Polygon> values, List<String> reasons) {
		List<Polygon> out = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > POLYGONS_MAX) {
			reasons.add("zones.polygons: 1 to " + POLYGONS_MAX + " zones");
			return out;
		}
		Set<UUID> ids = new HashSet<>();
		Set<String> names = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			Polygon zone = values.get(i);
			String at = "zones.polygons[" + i + "]";
			if (zone == null) {
				reasons.add(at + ": required");
				continue;
			}
			String name = (zone.name() != null) ? zone.name().strip() : "";
			if (name.isEmpty() || name.length() > NAME_MAX) {
				reasons.add(at + ".name: 1 to " + NAME_MAX + " characters");
			}
			else if (name.contains("\n") || name.contains("\r")) {
				reasons.add(at + ".name: one line");
			}
			else if (!names.add(name.toLowerCase(Locale.ROOT))) {
				reasons.add(at + ".name: already used");
			}
			List<Point> points = new ArrayList<>();
			if (zone.points() == null || zone.points().size() < POINTS_MIN || zone.points().size() > POINTS_MAX) {
				reasons.add(at + ".points: " + POINTS_MIN + " to " + POINTS_MAX + " points");
			}
			else {
				for (int j = 0; j < zone.points().size(); j++) {
					Point p = zone.points().get(j);
					String pointAt = at + ".points[" + j + "]";
					if (p == null) {
						reasons.add(pointAt + ": required");
						continue;
					}
					point(p.lat(), p.lng(), pointAt, reasons);
					points.add(new Point(p.lat(), p.lng()));
				}
			}
			UUID id = (zone.id() != null) ? zone.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			out.add(new Polygon(id, name, points, price(zone.price(), at + ".price", reasons)));
		}
		return out;
	}

	private static BigDecimal price(BigDecimal value, String field, List<String> reasons) {
		if (value == null) {
			return null;
		}
		if (value.signum() < 0 || value.compareTo(PRICE_MAX) > 0 || value.stripTrailingZeros().scale() > 2) {
			reasons.add(field + ": 0 to 100000 EUR, 2 decimals at most");
			return null;
		}
		return value.setScale(2, RoundingMode.UNNECESSARY);
	}

	/** Latitude -90 to 90, longitude -180 to 180. */
	static boolean point(Double lat, Double lng, String at, List<String> reasons) {
		boolean ok = true;
		if (lat == null || !Double.isFinite(lat) || lat < -90 || lat > 90) {
			reasons.add(at + ".lat: -90 to 90");
			ok = false;
		}
		if (lng == null || !Double.isFinite(lng) || lng < -180 || lng > 180) {
			reasons.add(at + ".lng: -180 to 180");
			ok = false;
		}
		return ok;
	}

	/**
	 * The zone of a point: the smallest ring that reaches it, or the first polygon (in the owner's order) that holds
	 * it. Null = not served.
	 */
	public static Match find(Zones zones, double lat, double lng) {
		if (zones == null) {
			return null;
		}
		if (RADIUS.equals(zones.mode())) {
			if (zones.center() == null || zones.rings() == null) {
				return null;
			}
			double km = PickupZones.distanceKm(zones.center().lat(), zones.center().lng(), lat, lng);
			for (Ring ring : zones.rings()) {
				if (km <= ring.radiusKm().doubleValue()) {
					return new Match(ring.id(), null, ring.radiusKm(), money(ring.price()));
				}
			}
			return null;
		}
		if (zones.polygons() != null) {
			for (Polygon zone : zones.polygons()) {
				if (contains(zone.points(), lat, lng)) {
					return new Match(zone.id(), zone.name(), null, money(zone.price()));
				}
			}
		}
		return null;
	}

	/** Ray casting (even-odd) with lng as x and lat as y. The shape closes itself. */
	static boolean contains(List<Point> points, double lat, double lng) {
		if (points == null || points.size() < POINTS_MIN) {
			return false;
		}
		boolean inside = false;
		for (int i = 0, j = points.size() - 1; i < points.size(); j = i++) {
			double yi = points.get(i).lat();
			double xi = points.get(i).lng();
			double yj = points.get(j).lat();
			double xj = points.get(j).lng();
			if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) {
				inside = !inside;
			}
		}
		return inside;
	}

	private static BigDecimal money(BigDecimal value) {
		return (value != null) ? value.setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
	}

}
