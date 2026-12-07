package ma.atlaswings.backoffice.booking;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Create, edit or quote a booking (always the full booking). The rules are the same as the
 * booking form (BKG-11, BKG-27). See {@link BookingService}.
 * @param tripDate YYYY-MM-DD (Africa/Casablanca)
 * @param startTime HH:mm, one of the option's start times
 * @param people people per type code, e.g. {"adult": 2, "child": 1}
 * @param status create only: CONFIRMED (default) or NEW; ignored on edit
 */
public record BookingInput(UUID productId, UUID optionId, String tripDate, String startTime,
		Map<String, Integer> people, List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer,
		UUID brandId, UUID channelId, String status, String internalNote) {

	/** @param quantity perGroup: 1 to 20 (left out = 1); perPerson: 1 */
	public record ExtraChoice(UUID id, Integer quantity) {
	}

	/** @param phone with the country code; stored E.164 */
	public record Customer(String fullName, String phone, String email) {
	}

	/** Cancel a booking. @param reason one of {@link BookingService#CANCEL_REASONS} */
	public record Cancel(String reason, String note) {
	}

	/** @param amountPaid left out: 0, the deposit or the total, from the status */
	public record PaymentChange(String paymentStatus, java.math.BigDecimal amountPaid) {
	}

	/** @param vehicleClassId optional, an active vehicle class */
	public record Assign(UUID userId, UUID vehicleClassId) {
	}

}
