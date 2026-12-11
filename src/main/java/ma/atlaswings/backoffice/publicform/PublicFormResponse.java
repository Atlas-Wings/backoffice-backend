package ma.atlaswings.backoffice.publicform;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings;
import ma.atlaswings.backoffice.product.ProductRequest;

/**
 * The public booking form answers. Only what a visitor may see: no seats counts, no bookings, no
 * users, no internal notes.
 */
public final class PublicFormResponse {

	private PublicFormResponse() {
	}

	/** GET /api/public/form */
	public record Form(Brand brand, Settings formSettings, Product product) {
	}

	/**
	 * @param id the brand's public id (aw_brand)
	 * @param logoUrl same-site path; 404 = no logo (show initials)
	 */
	public record Brand(String id, String name, String logoUrl, String websiteUrl) {
	}

	/** The form settings, plus the fixed list of messaging apps. */
	public record Settings(FormSettings.Dates dates, FormSettings.Tickets tickets, FormSettings.Contact contact,
			FormSettings.Help help, List<String> messagingApps) {
	}

	/**
	 * @param ref the product id: aw_product in the link, productRef in the request
	 * @param verified always true: the product comes from the back office
	 * @param priceFrom the Adult price of the cheapest option (the product price, without day changes)
	 * @param imageUrl the main image (same-site path, public), or null when the product has no image
	 * @param faqs the product's questions and answers, in order (no ids)
	 * @param slug the product's website URL name (e.g. valet-eureka)
	 */
	public record Product(String ref, String name, boolean verified, Ref category, Ref subCategory, String overview,
			String currency, BigDecimal priceFrom, List<Option> options, List<PeopleType> peopleTypes,
			Capacity capacity, List<ProductRequest.Extra> extras, ProductRequest.Payment payment, Pickup pickup,
			Integer freeCancellationHours, String imageUrl, List<ProductRequest.Faq> faqs, String slug) {
	}

	public record Ref(UUID id, String name) {
	}

	/**
	 * @param prices the product prices; the day price is in GET /api/public/availability
	 * @param pickup the option's pickup zones (mode "none" when it has none); the booking sends
	 * the place id (places) or the point (radius)
	 * @param capacity the option's people per booking (V33)
	 * @param guide the option's guide: included, or "Add a guide" for its price per booking (request guide: true)
	 * @param dropoff the option's drop-off (free)
	 */
	public record Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
			List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
			ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
			ProductRequest.OptionDropoff dropoff) {
	}

	/** @param countsInSeats false for infants when the form settings say infants don't count */
	public record PeopleType(String code, String label, Integer minAge, Integer maxAge, Integer minCount,
			Integer maxCount, boolean countsInSeats) {
	}

	/** People per booking (all types that count in seats). */
	public record Capacity(int minPeople, int maxPeople) {
	}

	public record Pickup(boolean available, String note) {
	}

	/** GET /api/public/availability */
	public record Availability(String product, String month, LocalDate today, String currency, List<Day> days) {
	}

	/**
	 * @param status open (at least one option is open), full (none open, one full) or closed
	 * @param priceFrom the day price of priceFrom (null unless open)
	 * @param prices the day prices of the open options: option id → people type → price (null unless open)
	 * @param options per option (seats are per option since V34): its status and seats left
	 */
	public record Day(LocalDate date, String status, BigDecimal priceFrom, Map<UUID, Map<String, BigDecimal>> prices,
			Map<UUID, OptionDay> options) {
	}

	/** @param status open, closed or full; @param seatsLeft 0 unless open */
	public record OptionDay(String status, int seatsLeft) {
	}

	/** POST /api/public/requests → 201 */
	public record Created(String reference) {
	}

}
