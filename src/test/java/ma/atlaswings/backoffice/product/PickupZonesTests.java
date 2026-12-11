package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductRequest.OptionPickup;
import ma.atlaswings.backoffice.product.ProductRequest.PickupCenter;
import ma.atlaswings.backoffice.product.ProductRequest.PickupPlace;
import ma.atlaswings.backoffice.product.ProductRequest.PickupRing;
import org.junit.jupiter.api.Test;

/** The haversine distance, the zone match and the pickup rules. */
class PickupZonesTests {

	private static final OptionPickup RINGS = new OptionPickup("radius", null, List.of(),
			new PickupCenter(31.63, -8.0, "Hotel X"), List.of(new PickupRing(UUID.randomUUID(), new BigDecimal("5.0"), null),
					new PickupRing(UUID.randomUUID(), new BigDecimal("8.0"), new BigDecimal("100.00"))));

	@Test
	void distanceIsTheHaversineDistance() {
		// Marrakech → Casablanca: about 216 km in a straight line.
		assertThat(PickupZones.distanceKm(31.6295, -7.9811, 33.5731, -7.5898)).isCloseTo(219, within(5.0));
		// 0.1° of latitude ≈ 11.12 km.
		assertThat(PickupZones.distanceKm(31.63, -8.0, 31.73, -8.0)).isCloseTo(11.12, within(0.01));
		assertThat(PickupZones.distanceKm(31.63, -8.0, 31.63, -8.0)).isZero();
	}

	@Test
	void theFirstRingThatReachesThePointGivesThePrice() {
		// 3.3 km → ring 1 (free = 0.00).
		PickupZones.Zone near = PickupZones.match(RINGS, null, 31.66, -8.0);
		assertThat(near.ringKm()).isEqualByComparingTo("5");
		assertThat(near.price()).isEqualByComparingTo("0");
		// 6.7 km → ring 2 (100).
		PickupZones.Zone middle = PickupZones.match(RINGS, null, 31.69, -8.0);
		assertThat(middle.ringKm()).isEqualByComparingTo("8");
		assertThat(middle.price()).isEqualByComparingTo("100");
		// 11 km → outside.
		assertThat(PickupZones.match(RINGS, null, 31.73, -8.0)).isNull();
		assertThat(PickupZones.match(RINGS, null, null, null)).isNull();
	}

	@Test
	void placesMatchByIdAndNoneMatchesNothing() {
		UUID id = UUID.randomUUID();
		OptionPickup places = new OptionPickup("places", null,
				List.of(new PickupPlace(id, "Medina", 31.6258, -7.9892, new BigDecimal("50"))), null, List.of());
		PickupZones.Zone zone = PickupZones.match(places, id, null, null);
		assertThat(zone.zone()).isEqualTo("Medina");
		assertThat(zone.lat()).isEqualTo(31.6258);
		assertThat(zone.price()).isEqualByComparingTo("50.00");
		assertThat(PickupZones.match(places, UUID.randomUUID(), null, null)).isNull();
		assertThat(PickupZones.match(null, id, 31.0, -8.0)).isNull();
		assertThat(PickupZones.offered(null)).isFalse();
		assertThat(PickupZones.offered(places)).isTrue();
	}

	@Test
	void rulesGiveOneReasonPerProblemWithItsPath() {
		List<String> reasons = new ArrayList<>();
		ProductRules.optionPickup(new OptionPickup("radius", null, null, new PickupCenter(91.0, -8.0, null),
				List.of(new PickupRing(null, new BigDecimal("8"), null), new PickupRing(null, new BigDecimal("5"), null),
						new PickupRing(null, new BigDecimal("301"), null),
						new PickupRing(null, new BigDecimal("9.25"), new BigDecimal("-1")))),
				"options[0].pickup", reasons);
		assertThat(reasons).containsExactly("options[0].pickup.center.lat: -90 to 90",
				"options[0].pickup.rings[1].radiusKm: must be bigger than the ring before",
				"options[0].pickup.rings[2].radiusKm: more than 0 and 300 km at most, 1 decimal at most",
				"options[0].pickup.rings[3].radiusKm: more than 0 and 300 km at most, 1 decimal at most",
				"options[0].pickup.rings[3].price: 0 to 1000000 EUR, 2 decimals at most");

		reasons.clear();
		ProductRules.optionPickup(new OptionPickup("places", null,
				List.of(new PickupPlace(null, "Medina", 31.6, -8.0, null),
						new PickupPlace(null, " medina ", 31.6, -181.0, null)),
				null, null), "options[1].pickup", reasons);
		assertThat(reasons).containsExactly("options[1].pickup.places[1].name: already used",
				"options[1].pickup.places[1].lng: -180 to 180");

		reasons.clear();
		ProductRules.optionPickup(new OptionPickup("places", null, List.of(), null, null), "p", reasons);
		ProductRules.optionPickup(new OptionPickup("radius", null, null, null, List.of()), "q", reasons);
		ProductRules.optionPickup(new OptionPickup("polygon", null, null, null, null), "r", reasons);
		assertThat(reasons).containsExactly("p.places: 1 to 30 places", "q.center: required", "q.rings: 1 to 10 rings",
				"r.mode: none, places or radius");
	}

	@Test
	void modeNoneDropsTheZonesAndNewIdsAreFilledIn() {
		List<String> reasons = new ArrayList<>();
		OptionPickup none = ProductRules.optionPickup(new OptionPickup("none", " Meet at the hotel ",
				List.of(new PickupPlace(null, "X", 0.0, 0.0, null)), new PickupCenter(1.0, 1.0, null), null), "p",
				reasons);
		assertThat(none).isEqualTo(new OptionPickup("none", "Meet at the hotel", List.of(), null, List.of()));
		assertThat(ProductRules.optionPickup(null, "p", reasons)).isEqualTo(PickupZones.NO_PICKUP);
		OptionPickup rings = ProductRules.optionPickup(new OptionPickup("radius", null, null,
				new PickupCenter(31.63, -8.0, null), List.of(new PickupRing(null, new BigDecimal("5"), new BigDecimal("0")))),
				"p", reasons);
		assertThat(reasons).isEmpty();
		assertThat(rings.rings().get(0).id()).isNotNull();
		assertThat(rings.rings().get(0).radiusKm().toPlainString()).isEqualTo("5.0");
		assertThat(rings.rings().get(0).price().toPlainString()).isEqualTo("0.00");
	}

}
