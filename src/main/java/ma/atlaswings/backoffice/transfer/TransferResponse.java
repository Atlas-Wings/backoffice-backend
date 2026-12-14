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

	public record Settings(Brand brand, String currency, List<String> types, boolean roundTrip,
			int roundTripDiscountPercent, Window window, List<Place> airports, List<Place> golfCourses,
			List<Area> serviceArea, List<VehicleClass> vehicleClasses, List<Extra> extras, Rules rules, Texts texts) {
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

	/** @param maxBags null = no bag limit; @param imageUrl the class cover image, or null */
	public record VehicleClass(UUID id, String name, String description, int capacity, Integer maxBags,
			String imageUrl) {
	}

	public record Extra(UUID id, String name, BigDecimal price, int maxQuantity) {
	}

	public record Rules(boolean flightRequiredForAirportPickup, Integer freeCancellationHours) {
	}

	public record Texts(String trustLine, String intro, String infoBox, String thankYou, String termsUrl) {
	}

	public record Quote(String currency, Routes route, List<VehicleQuote> vehicles,
			OffsetDateTime freeCancellationUntil) {
	}

	/** @param returnLeg roundTrip only (null otherwise) */
	public record Routes(Leg outbound, @com.fasterxml.jackson.annotation.JsonProperty("return") Leg returnLeg) {
	}

	public record Leg(double km, int minutes, String source) {
	}

	/** @param tooSmall null, "people" or "bags" */
	public record VehicleQuote(UUID vehicleClassId, String name, int capacity, Integer maxBags, String imageUrl,
			boolean fits, String tooSmall, Price price) {
	}

	public record Price(LegPrice outbound, @com.fasterxml.jackson.annotation.JsonProperty("return") LegPrice returnLeg,
			BigDecimal discount, BigDecimal extras, BigDecimal total) {
	}

	public record LegPrice(BigDecimal base, BigDecimal night, BigDecimal airportFee, BigDecimal total) {
	}

	/** @param returnReference roundTrip only */
	public record Created(String reference, String returnReference) {
	}

}
