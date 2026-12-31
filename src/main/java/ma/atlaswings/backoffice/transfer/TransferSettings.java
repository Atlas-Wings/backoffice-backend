package ma.atlaswings.backoffice.transfer;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * The transfer form settings (design/transfer-form/api-contract.md, section a): one object, stored as JSON in
 * {@code transfer_settings} (one row). Money in EUR.
 */
public record TransferSettings(int version, General general, Window window, Places places, List<ClassPrice> prices,
		Night night, List<Extra> extras, Rules rules, Texts texts) {

	public static final int CURRENT_VERSION = 1;

	/** The same settings with the form on or off (form-off contract: the Forms table holds the one value). */
	public TransferSettings withActive(boolean active) {
		if (this.general == null || this.general.active() == active) {
			return this;
		}
		General g = this.general;
		return new TransferSettings(this.version, new General(active, g.offMessage(), g.types(), g.roundTrip(),
				g.roundTripDiscountPercent(), g.roundingStep()), this.window, this.places, this.prices, this.night,
				this.extras, this.rules, this.texts);
	}

	/** @param types airport, cityToCity, inCity, golf on/off */
	/**
	 * Owner, 2026-12-31: the 4 transfer types are always on, round trips always allowed and there is no global round
	 * trip discount any more (each transfer product has its own round trip switch and price). Whatever is stored or
	 * sent, {@code types} = all four, {@code roundTrip} = true, {@code roundTripDiscountPercent} = 0 (kept in the shape
	 * for the old forms and hub tabs; old bookings keep their amounts).
	 */
	public record General(boolean active, String offMessage, Types types, boolean roundTrip,
			int roundTripDiscountPercent, BigDecimal roundingStep) {

		public General {
			types = Types.ALL;
			roundTrip = true;
			roundTripDiscountPercent = 0;
		}

	}

	public record Types(boolean airport, boolean cityToCity, boolean inCity, boolean golf) {

		/** All four (owner, 2026-12-31: a type can no longer be turned off). */
		public static final Types ALL = new Types(true, true, true, true);

	}

	public record Window(int minNoticeHours, int maxMonthsAhead, Hours serviceHours) {
	}

	/** @param from HH:mm; @param to HH:mm */
	public record Hours(String from, String to) {
	}

	public record Places(List<Airport> airports, List<GolfCourse> golfCourses, List<Area> serviceArea,
			int inCityMaxKm) {
	}

	/**
	 * @param fee EUR per leg that starts or ends here
	 * @param active owner, 2026-12-24 (nothing is deleted): off = hidden from the form, quotes and transfer-product
	 * choices, kept for history; left out = on
	 */
	public record Airport(UUID id, String code, String name, double lat, double lng, BigDecimal fee, Boolean active) {

		public Airport {
			active = !Boolean.FALSE.equals(active);
		}

		public Airport(UUID id, String code, String name, double lat, double lng, BigDecimal fee) {
			this(id, code, name, lat, lng, fee, true);
		}

	}

	/** @param active as on airports */
	public record GolfCourse(UUID id, String name, double lat, double lng, Boolean active) {

		public GolfCourse {
			active = !Boolean.FALSE.equals(active);
		}

		public GolfCourse(UUID id, String name, double lat, double lng) {
			this(id, name, lat, lng, true);
		}

	}

	/** @param active as on airports */
	public record Area(UUID id, String name, double lat, double lng, int radiusKm, Boolean active) {

		public Area {
			active = !Boolean.FALSE.equals(active);
		}

		public Area(UUID id, String name, double lat, double lng, int radiusKm) {
			this(id, name, lat, lng, radiusKm, true);
		}

	}

	public record ClassPrice(UUID vehicleClassId, BigDecimal baseFare, BigDecimal perKm, BigDecimal minimumFare,
			boolean active) {
	}

	/** @param type percent (of the leg) or fixed (EUR per leg) */
	public record Night(boolean enabled, String from, String to, String type, BigDecimal value) {
	}

	public record Extra(UUID id, String name, BigDecimal price, int maxQuantity, boolean active) {
	}

	/**
	 * @param freeCancellationHours null = none
	 * @param payment the transfer form's OWN deposit rule (owner, 2026-12-31): none, fixed or percent ("default" before;
	 * V84 wrote the rule that applied)
	 * @param onlineEnabled owner, 2026-12-31: the transfer form's OWN online payment switch (null on old data = off)
	 */
	public record Rules(boolean flightRequiredForAirportPickup, Integer freeCancellationHours,
			ma.atlaswings.backoffice.product.ProductRequest.Payment payment, Boolean onlineEnabled) {

		public Rules(boolean flightRequiredForAirportPickup, Integer freeCancellationHours,
				ma.atlaswings.backoffice.product.ProductRequest.Payment payment) {
			this(flightRequiredForAirportPickup, freeCancellationHours, payment, null);
		}

		/** The transfer form's switch is on. */
		public boolean onlineOn() {
			return Boolean.TRUE.equals(this.onlineEnabled);
		}

		public Rules(boolean flightRequiredForAirportPickup, Integer freeCancellationHours) {
			this(flightRequiredForAirportPickup, freeCancellationHours, null);
		}

	}

	/** @param trustLine the step-1 line (SPEC section 6.2), e.g. "Fixed price · Free cancellation" */
	public record Texts(String trustLine, String intro, String infoBox, String thankYou, UUID termsLegalPageId) {
	}

}
