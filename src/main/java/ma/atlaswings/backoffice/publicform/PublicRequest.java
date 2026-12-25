package ma.atlaswings.backoffice.publicform;

import java.util.List;
import java.util.Map;

/**
 * POST /api/public/requests: what the booking form sends. Unknown keys are ignored (the form
 * keeps confirmEmail to itself).
 * @param productRef the product id from the link (aw_product)
 * @param productName the readable name from the link (aw_product_name), kept as given, unverified
 * @param brandId the brand's public id from the link (aw_brand)
 * @param optionId the option; may be left out when the product has one option only
 * @param date YYYY-MM-DD (Africa/Casablanca)
 * @param time HH:mm, one of the option's start times
 * @param tickets people per type code, e.g. {"adult": 2, "child": 1, "infant": 0}
 * @param extras optional
 * @param pickupAddress optional, only kept when the product or the option offers pickup
 * @param pickup required when the option has pickup zones (mode places or radius), else ignored
 * @param guide true = add the option's guide (only when it is not included; its price per booking), or (local guide,
 * owner 2026-12-25) {"languages": [1 or 2 of the option's guide languages]}; null = no guide (an included one is
 * still copied)
 * @param website the honeypot: people never fill it
 * @param startedAt ISO 8601: when the form was ready
 * @param holdToken batch 16: the spot hold of the last step (POST /api/public/holds); its spots are the customer's
 * @param note batch 16: the customer's note (step 3), optional, at most 500 characters; kept in formDetails.note
 * @param promoCode batch 17: optional; checked again by the server, which works out the price
 * @param safety batch 19: [{kind, quantity}] of the option's active safety items (optional)
 * @param leadToken batch 21: the form's unfinished booking, marked CONVERTED once the request is saved (optional)
 */
public record PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
		String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
		String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
		Map<String, Object> browser, String website, String startedAt, Pickup pickup, Object guide,
		String vehicleClassId, String payment, Pickup dropoff, String holdToken, String note, String promoCode,
		List<Safety> safety, String leadToken) {

	/** Without a lead (batch 21). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId, String payment, Pickup dropoff, String holdToken, String note, String promoCode,
			List<Safety> safety) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, payment,
				dropoff, holdToken, note, promoCode, safety, null);
	}

	/** Without safety items (batch 19). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId, String payment, Pickup dropoff, String holdToken, String note, String promoCode) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, payment,
				dropoff, holdToken, note, promoCode, null, null);
	}

	/** Batch 19: a safety item and how many. */
	public record Safety(String kind, Integer quantity) {
	}

	/** Without a promo code (batch 17). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId, String payment, Pickup dropoff, String holdToken, String note) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, payment,
				dropoff, holdToken, note, null);
	}

	/** Without a note (batch 16). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId, String payment, Pickup dropoff, String holdToken) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, payment,
				dropoff, holdToken, null);
	}

	/** Without a spot hold (batch 16). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId, String payment, Pickup dropoff) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, payment,
				dropoff, null);
	}

	/** Without a drop-off point (batch 13: {lat, lng, address?} for an option with drop-off mode radius). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId, String payment) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, payment,
				null);
	}

	/** Without online payment (batch 11: payment = "deposit" | "full"; null = "Send request"). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide,
			String vehicleClassId) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, vehicleClassId, null);
	}

	/** Without a vehicle (options not priced by vehicle). */
	public PublicRequest(String productRef, String productName, String brandId, Map<String, Object> channel,
			String optionId, String date, String time, Map<String, Object> tickets, List<Extra> extras,
			String pickupAddress, String fullName, Phone phone, String email, Messaging messaging, String language,
			Map<String, Object> browser, String website, String startedAt, Pickup pickup, Boolean guide) {
		this(productRef, productName, brandId, channel, optionId, date, time, tickets, extras, pickupAddress, fullName,
				phone, email, messaging, language, browser, website, startedAt, pickup, guide, null);
	}

	/**
	 * The pickup point.
	 * @param placeId mode places: the chosen place id
	 * @param lat mode radius: required (with lng)
	 * @param address optional text, 200 characters at most
	 */
	/** @param mode V70: "later" = the client sends the pickup place later (nothing else is read) */
	public record Pickup(Double lat, Double lng, String placeId, String address, String mode) {

		public Pickup(Double lat, Double lng, String placeId, String address) {
			this(lat, lng, placeId, address, null);
		}

	}

	/** @param e164 the number with its country code, e.g. +212650123456 */
	public record Phone(String country, String e164) {
	}

	/** @param app whatsapp, telegram, signal or other; @param handle required for other */
	public record Messaging(String app, String handle) {
	}

	/** @param quantity per group extras: 1 to 20 (left out = 1); per person: 1 */
	public record Extra(String id, Integer quantity) {
	}

}
