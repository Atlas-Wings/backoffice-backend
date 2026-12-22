package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductRequest.OptionPickup;
import ma.atlaswings.backoffice.product.ProductRequest.PickupPlace;
import ma.atlaswings.backoffice.product.ProductRequest.PickupRing;

/**
 * The pickup zones of an option (pickup zones contract): which zone a pickup point is in, and
 * its price. Places: the chosen place. Radius: the first ring (smallest first) whose radius
 * reaches the point, by the haversine distance from the center.
 */
public final class PickupZones {

	public static final String NONE = "none";

	public static final String PLACES = "places";

	public static final String RADIUS = "radius";

	/** The mean Earth radius, in km. */
	static final double EARTH_RADIUS_KM = 6371.0088;

	/** No pickup. */
	public static final OptionPickup NO_PICKUP = new OptionPickup(NONE, null, List.of(), null, List.of());

	private PickupZones() {
	}

	/** The option's pickup; null (an option stored before V31) = mode "none". */
	public static OptionPickup of(OptionPickup pickup) {
		return (pickup == null || pickup.mode() == null) ? NO_PICKUP : pickup;
	}

	/** The option has pickup zones (mode "places" or "radius"). */
	public static boolean offered(OptionPickup pickup) {
		return !NONE.equals(of(pickup).mode());
	}

	/** The great-circle distance between two points, in km (haversine). */
	public static double distanceKm(double lat1, double lng1, double lat2, double lng2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLng = Math.toRadians(lng2 - lng1);
		double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
				* Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
		return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1, Math.sqrt(a)));
	}

	/** A valid latitude and longitude. */
	public static boolean validPoint(Double lat, Double lng) {
		return lat != null && lng != null && Double.isFinite(lat) && Double.isFinite(lng) && lat >= -90
				&& lat <= 90 && lng >= -180 && lng <= 180;
	}

	/**
	 * The zone of a pickup point.
	 * @param placeId for mode "places": the chosen place
	 * @param lat for mode "radius": the point (required); for "places": optional (else the place's)
	 * @return the zone, or null when the point is outside every zone (or the place is unknown)
	 */
	public static Zone match(OptionPickup pickup, UUID placeId, Double lat, Double lng) {
		OptionPickup p = of(pickup);
		if (PLACES.equals(p.mode())) {
			if (placeId == null || p.places() == null) {
				return null;
			}
			for (PickupPlace place : p.places()) {
				if (placeId.equals(place.id())) {
					boolean own = validPoint(lat, lng);
					return new Zone(PLACES, own ? lat : place.lat(), own ? lng : place.lng(), place.id(), place.name(),
							null, price(place.price()));
				}
			}
			return null;
		}
		if (RADIUS.equals(p.mode())) {
			return ring(p.center(), p.rings(), lat, lng, null);
		}
		return null;
	}

	/**
	 * Batch 13: the drop-off zone of an option with drop-off mode radius (the same rings as pickup).
	 * @param address the address the customer gave (kept in the zone), or null
	 * @return the zone, or null when the point is outside every ring (or the mode is not radius)
	 */
	public static Zone dropoff(ProductRequest.OptionDropoff dropoff, Double lat, Double lng, String address) {
		if (dropoff == null || !RADIUS.equals(dropoff.mode())) {
			return null;
		}
		return ring(dropoff.center(), dropoff.rings(), lat, lng, address);
	}

	/** The smallest ring (rings are smallest first) whose radius reaches the point, by haversine from the center. */
	private static Zone ring(ProductRequest.PickupCenter center, List<PickupRing> rings, Double lat, Double lng,
			String zone) {
		if (center == null || rings == null || !validPoint(lat, lng)) {
			return null;
		}
		double km = distanceKm(center.lat(), center.lng(), lat, lng);
		for (PickupRing ring : rings) {
			if (km <= ring.radiusKm().doubleValue()) {
				return new Zone(RADIUS, lat, lng, null, zone, ring.radiusKm(), price(ring.price()));
			}
		}
		return null;
	}

	/** Null = free = 0.00. */
	private static BigDecimal price(BigDecimal value) {
		return (value != null) ? value.setScale(2, java.math.RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
	}

	/**
	 * Where a booking is picked up (a copy, not a link: the zones may change later).
	 * @param mode "places" or "radius"
	 * @param placeId the place (places only)
	 * @param zone the place name (places only)
	 * @param ringKm the ring radius (radius only)
	 * @param price per booking, 0.00 = free
	 */
	public record Zone(String mode, Double lat, Double lng, UUID placeId, String zone, BigDecimal ringKm,
			BigDecimal price) {
	}

}
