package ma.atlaswings.backoffice.transfer;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The body of POST /api/public/transfer/quote and /requests (design/transfer-form/api-contract.md c, d). The quote
 * reads the trip part only.
 * @param type airport, cityToCity, inCity or golf
 * @param tripType oneWay or roundTrip
 * @param returnTrip roundTrip only ("return" in JSON): the pickup at {@code to}, back to {@code from}
 * @param payment batch 11: "deposit" | "full" = pay online now; null = "Send request"
 * @param productSlug optional (design/transfer-product/zones-contract.md 6): price with this published transfer product
 * @param holdToken requests (design/transfer-hold-pay): the hold of this quote; the held price is used, and the payment
 * is on the form's page (PaymentIntent); left out = as before (Stripe Checkout)
 * @param replaceToken holds: the previous hold, released first
 */
public record TransferRequest(String type, String tripType, End from, End to, When pickup,
		@JsonProperty("return") When returnTrip, Integer adults, Integer children, Integer bags, Integer golfBags,
		List<ExtraChoice> extras, String vehicleClassId, String flight, String returnFlight, String fullName,
		Phone phone, String email, Messaging messaging, String language, String note, String website, String startedAt,
		Map<String, Object> channel, Map<String, Object> browser, String payment, String promoCode,
		String productSlug, String holdToken, String replaceToken) {

	/** Without a hold. */
	public TransferRequest(String type, String tripType, End from, End to, When pickup, When returnTrip, Integer adults,
			Integer children, Integer bags, Integer golfBags, List<ExtraChoice> extras, String vehicleClassId,
			String flight, String returnFlight, String fullName, Phone phone, String email, Messaging messaging,
			String language, String note, String website, String startedAt, Map<String, Object> channel,
			Map<String, Object> browser, String payment, String promoCode, String productSlug) {
		this(type, tripType, from, to, pickup, returnTrip, adults, children, bags, golfBags, extras, vehicleClassId,
				flight, returnFlight, fullName, phone, email, messaging, language, note, website, startedAt, channel,
				browser, payment, promoCode, productSlug, null, null);
	}

	/** Without a product. */
	public TransferRequest(String type, String tripType, End from, End to, When pickup, When returnTrip, Integer adults,
			Integer children, Integer bags, Integer golfBags, List<ExtraChoice> extras, String vehicleClassId,
			String flight, String returnFlight, String fullName, Phone phone, String email, Messaging messaging,
			String language, String note, String website, String startedAt, Map<String, Object> channel,
			Map<String, Object> browser, String payment, String promoCode) {
		this(type, tripType, from, to, pickup, returnTrip, adults, children, bags, golfBags, extras, vehicleClassId,
				flight, returnFlight, fullName, phone, email, messaging, language, note, website, startedAt, channel,
				browser, payment, promoCode, null, null, null);
	}

	/** Without a promo code (batch 17: optional, checked again by the server). */
	public TransferRequest(String type, String tripType, End from, End to, When pickup, When returnTrip, Integer adults,
			Integer children, Integer bags, Integer golfBags, List<ExtraChoice> extras, String vehicleClassId,
			String flight, String returnFlight, String fullName, Phone phone, String email, Messaging messaging,
			String language, String note, String website, String startedAt, Map<String, Object> channel,
			Map<String, Object> browser, String payment) {
		this(type, tripType, from, to, pickup, returnTrip, adults, children, bags, golfBags, extras, vehicleClassId,
				flight, returnFlight, fullName, phone, email, messaging, language, note, website, startedAt, channel,
				browser, payment, null);
	}

	/** @param kind airport (airportId), golf (golfCourseId) or address (label, lat, lng, placeId) */
	public record End(String kind, String airportId, String golfCourseId, String label, Double lat, Double lng,
			String placeId) {
	}

	/** @param date YYYY-MM-DD; @param time HH:mm (Africa/Casablanca) */
	public record When(String date, String time) {
	}

	public record ExtraChoice(String id, Integer quantity) {
	}

	public record Phone(String country, String e164) {
	}

	public record Messaging(String app, String handle) {
	}

}
