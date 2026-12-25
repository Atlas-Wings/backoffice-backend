package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Ray casting for drawn transfer zones (design/transfer-product/zones-contract.md 2b). */
class TransferZonesTests {

	private static TransferZones.Point p(double lat, double lng) {
		return new TransferZones.Point(lat, lng);
	}

	@Test
	void aConcaveShapeHoldsOnlyItsOwnPoints() {
		// An L: the top-right corner is outside.
		List<TransferZones.Point> l = List.of(p(0, 0), p(2, 0), p(2, 1), p(1, 1), p(1, 2), p(0, 2));
		assertThat(TransferZones.contains(l, 0.5, 0.5)).isTrue();
		assertThat(TransferZones.contains(l, 1.5, 0.5)).isTrue();
		assertThat(TransferZones.contains(l, 0.5, 1.5)).isTrue();
		assertThat(TransferZones.contains(l, 1.5, 1.5)).isFalse();
		assertThat(TransferZones.contains(l, -0.1, 0.5)).isFalse();
		assertThat(TransferZones.contains(l, 0.5, 3)).isFalse();
		// A triangle, and too few points.
		List<TransferZones.Point> t = List.of(p(31.60, -8.02), p(31.66, -7.99), p(31.60, -7.96));
		assertThat(TransferZones.contains(t, 31.61, -7.99)).isTrue();
		assertThat(TransferZones.contains(t, 31.65, -8.01)).isFalse();
		assertThat(TransferZones.contains(List.of(p(0, 0), p(1, 1)), 0.5, 0.5)).isFalse();
	}

	@Test
	void theModeFollowsTheKind() {
		assertThat(TransferZones.modeOf("GOLF")).isEqualTo("radius");
		assertThat(TransferZones.modeOf("CITY_TO_CITY")).isEqualTo("radius");
		assertThat(TransferZones.modeOf("AIRPORT")).isEqualTo("drawn");
		assertThat(TransferZones.modeOf("IN_CITY")).isEqualTo("drawn");
		assertThat(TransferZones.find(null, 1, 1)).isNull();
	}

}
