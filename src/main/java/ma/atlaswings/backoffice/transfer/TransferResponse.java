package ma.atlaswings.backoffice.transfer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The public transfer answers (design/transfer-form/api-contract.md b, c, d). */
public final class TransferResponse {

	private TransferResponse() {
	}

	/**
	 * @param helpWhatsapp the Form settings help number (E.164), the booking form's formSettings.help.whatsappNumber;
	 * null hides the Help button
	 */
	public record Settings(Brand brand, String currency, List<String> types, boolean roundTrip,
			int roundTripDiscountPercent, Window window, List<Place> airports, List<Place> golfCourses,
			List<Area> serviceArea, List<VehicleClass> vehicleClasses, List<Extra> extras, Rules rules, Texts texts,
			Payment payment,
			ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings.Appearance appearance,
			List<String> languages, String helpWhatsapp) {
	}

	/**
	 * Online payment (batch 11): the effective rule ("default" resolved).
	 * @param available the owner's switch + Stripe on the server, and the rule is not none
	 */
	/**
	 * @param publishableKey and mode: Stripe.js for the in-page payment (design/transfer-hold-pay), when available
	 * @param holdMinutes the hold time (Form settings > Payment), as the booking form
	 */
	public record Payment(boolean available, int timeToPayMinutes, String depositType, BigDecimal depositValue,
			boolean allowFullPayment,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String publishableKey,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String mode,
			int holdMinutes) {
	}

	/** POST /api/public/transfer/holds (design/transfer-hold-pay): the hold and the price it keeps. */
	public record HoldCreated(String token, java.time.Instant expiresAt, java.time.Instant serverNow, int holdMinutes,
			Price price) {
	}

	/** GET /api/public/transfer/holds/{token}: ACTIVE, RELEASED, EXPIRED or CONVERTED. */
	public record HoldStatus(String status, java.time.Instant expiresAt, java.time.Instant serverNow) {
	}

	/** @param deposit null when the rule has no deposit; @param full the total */
	public record PayNow(BigDecimal deposit, BigDecimal full) {
	}

	public record Brand(String name, String websiteUrl) {
	}

	public record Window(int minNoticeHours, int maxMonthsAhead, TransferSettings.Hours serviceHours, LocalDate today) {
	}

	/** @param code airports only */
	public record Place(UUID id, String code, String name, double lat, double lng) {
	}

	public record Area(String name, double lat, double lng, int radiusKm) {
	}

	/**
	 * @param maxBags null = no bag limit; @param imageUrl the class cover image, or null
	 * @param minCapacity owner, 2026-12-31: min passengers, null = no rule
	 */
	public record VehicleClass(UUID id, String name, String description, int capacity, Integer maxBags,
			String imageUrl, Integer minCapacity) {
	}

	public record Extra(UUID id, String name, BigDecimal price, int maxQuantity) {
	}

	public record Rules(boolean flightRequiredForAirportPickup, Integer freeCancellationHours) {
	}

	public record Texts(String trustLine, String intro, String infoBox, String thankYou, String termsUrl) {
	}

	/**
	 * @param vehicles the cars under their min passengers are left out (owner, 2026-12-31)
	 * @param minPeopleNeeded no car left that fits, and the minimum alone left some out: the smallest of those
	 * minimums ("This trip is for 8 people or more"); null otherwise
	 */
	public record Quote(String currency, Routes route, List<VehicleQuote> vehicles,
			OffsetDateTime freeCancellationUntil, Integer minPeopleNeeded) {
	}

	/** @param returnLeg roundTrip only (null otherwise) */
	public record Routes(Leg outbound, @com.fasterxml.jackson.annotation.JsonProperty("return") Leg returnLeg) {
	}

	/** @param geometry owner, 2026-12-31: the road (encoded polyline, precision 5); null for an estimate */
	public record Leg(double km, int minutes, String source, String geometry) {

		public Leg(double km, int minutes, String source) {
			this(km, minutes, source, null);
		}

	}

	/** POST /api/public/transfer/route (owner, 2026-12-31): the road between A and B, no price. */
	public record Road(String geometry, double km, int minutes, String source) {
	}

	/** @param tooSmall null, "people" or "bags" */
	public record VehicleQuote(UUID vehicleClassId, String name, int capacity, Integer maxBags, String imageUrl,
			boolean fits, String tooSmall, Price price, Integer minCapacity) {
	}

	public record Price(LegPrice outbound, @com.fasterxml.jackson.annotation.JsonProperty("return") LegPrice returnLeg,
			BigDecimal discount, BigDecimal extras, BigDecimal total, PayNow payNow) {
	}

	/**
	 * @param zone a transfer product's zone extra (0 without a product)
	 * @param zoneName the zone that extra comes from (IN_CITY: the higher of the two ends), null when the extra is 0
	 */
	public record LegPrice(BigDecimal base, BigDecimal night, BigDecimal airportFee, BigDecimal zone, BigDecimal total,
			String zoneName) {
	}

	/**
	 * A published transfer product for the form (zones-contract.md 5). route: ids only (names are in /settings).
	 * fixedPrice: GOLF only (the whole trip). cars: the other kinds, oneWay and roundTrip (computed when not set).
	 * rules: the product's own values, else the settings ones. imageUrl: the cover photo (first image by position), a
	 * same-site path like the booking form's, or null when the product has none or (owner, 2026-12-30) its
	 * showPhotoOnForm is off (the website catalog always gets it).
	 */
	public record Product(String slug, String name, String kind, String type, String shortDescription,
			ma.atlaswings.backoffice.product.TransferProductService.Route route,
			ma.atlaswings.backoffice.product.TransferZones.Zones zones, BigDecimal fixedPrice, List<ProductCar> cars,
			boolean roundTripOn, boolean roundTripOnly, boolean nightExtraOn, ProductRules rules, String infoBox,
			String imageUrl) {
	}

	public record ProductCar(UUID vehicleClassId, String name, String imageUrl, int capacity, Integer maxBags,
			BigDecimal oneWay, BigDecimal roundTrip, Integer minCapacity) {
	}

	public record ProductRules(TransferSettings.Hours serviceHours, int minNoticeHours, Integer freeCancellationHours,
			boolean flightRequired) {
	}

	/** @param returnReference roundTrip only; @param payment null = "Send request" (batch 11) */
	public record Created(String reference, String returnReference,
			ma.atlaswings.backoffice.payment.OnlinePaymentService.Start payment) {

		public Created(String reference, String returnReference) {
			this(reference, returnReference, null);
		}

	}

}
