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
 * @param pickup the pickup point, for an option with pickup zones (left out: none, or unchanged on
 * edit when the option stays the same)
 * @param guide true = add the option's guide (not included: its price per booking); left out = no
 * (create) or unchanged (edit, same option). An included guide is always copied.
 * @param dropoff batch 13: the drop-off point {lat, lng, address?} for an option with drop-off mode radius
 * @param vehicleClassId byVehicle options (batch 6): the vehicle; left out = the cheapest that fits (or the
 * booking's vehicle on edit). Staff may pick a row that is too small (warning vehicle_too_small).
 * @param safety batch 19: the safety items chosen [{kind, quantity}] (left out = none)
 * @param customPrice batch 20 (staff, bookings.edit): a price agreed with the client {total, deposit?}; on an edit
 * left out = kept, {"total": null} = removed
 * @param pickupLater V70: the client will send the pickup place later (form); a pickup address or zone clears it
 * @param guideLanguages local guide (owner, 2026-12-25): ONE of the guide's languages (owner, 2026-12-30); given =
 * the guide is taken (paid: its price once per booking; included: 0); left out = as {@code guide}
 * @param guideId owner, 2026-12-30 (design/multiple-guides): the option's guide to take (an active one); left out
 * with guide true or languages = the default guide
 */
public record BookingInput(UUID productId, UUID optionId, String tripDate, String startTime,
		Map<String, Integer> people, List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer,
		UUID brandId, UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
		UUID vehicleClassId, PickupPoint dropoff, List<SafetyChoice> safety, CustomPrice customPrice,
		Boolean pickupLater, List<String> guideLanguages, UUID guideId) {

	/** Without a guide id (before 2026-12-30): the default guide. */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
			UUID vehicleClassId, PickupPoint dropoff, List<SafetyChoice> safety, CustomPrice customPrice,
			Boolean pickupLater, List<String> guideLanguages) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, vehicleClassId, dropoff, safety, customPrice,
				pickupLater, guideLanguages, null);
	}

	/** Without guide languages. */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
			UUID vehicleClassId, PickupPoint dropoff, List<SafetyChoice> safety, CustomPrice customPrice,
			Boolean pickupLater) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, vehicleClassId, dropoff, safety, customPrice,
				pickupLater, null);
	}

	/** Without "decide later" (V70). */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
			UUID vehicleClassId, PickupPoint dropoff, List<SafetyChoice> safety, CustomPrice customPrice) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, vehicleClassId, dropoff, safety, customPrice, null);
	}

	/** Without a custom price (batch 20). */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
			UUID vehicleClassId, PickupPoint dropoff, List<SafetyChoice> safety) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, vehicleClassId, dropoff, safety, null, null);
	}

	/**
	 * Batch 20: the price agreed with the client.
	 * @param total more than 0 (null on an edit = remove the agreed price)
	 * @param deposit 0..total; null = the booking's deposit rule on the agreed total
	 */
	public record CustomPrice(java.math.BigDecimal total, java.math.BigDecimal deposit) {
	}

	/** Without safety items (batch 19). */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
			UUID vehicleClassId, PickupPoint dropoff) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, vehicleClassId, dropoff, null, null);
	}

	/** Batch 19: a safety item and how many. */
	public record SafetyChoice(String kind, Integer quantity) {
	}

	/** Without a drop-off point (batch 13: options with drop-off mode radius). */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide,
			UUID vehicleClassId) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, vehicleClassId, null);
	}

	/** Without a vehicle. */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup, Boolean guide) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, guide, null);
	}

	/** Without the guide choice. */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote, PickupPoint pickup) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, pickup, null);
	}

	/** Without a pickup point. */
	public BookingInput(UUID productId, UUID optionId, String tripDate, String startTime, Map<String, Integer> people,
			List<ExtraChoice> extras, String pickupAddress, String flight, Customer customer, UUID brandId,
			UUID channelId, String status, String internalNote) {
		this(productId, optionId, tripDate, startTime, people, extras, pickupAddress, flight, customer, brandId,
				channelId, status, internalNote, null, null);
	}

	/**
	 * Where to pick the customer up.
	 * @param placeId mode "places": the chosen place (lat/lng optional)
	 * @param lat mode "radius": required
	 * @param address optional text; used as the pickup address when pickupAddress is empty
	 */
	public record PickupPoint(Double lat, Double lng, UUID placeId, String address) {
	}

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
	/**
	 * @param method batch 16b: how the new money was paid (CARD, GOOGLE_PAY, APPLE_PAY, PAYPAL, CASH); required when the amount paid
	 * goes up, optional when it goes down (a refund)
	 */
	public record PaymentChange(String paymentStatus, java.math.BigDecimal amountPaid, String method) {

		public PaymentChange(String paymentStatus, java.math.BigDecimal amountPaid) {
			this(paymentStatus, amountPaid, null);
		}

	}

	/** @param vehicleClassId optional, an active vehicle class */
	public record Assign(UUID userId, UUID vehicleClassId) {
	}

}
