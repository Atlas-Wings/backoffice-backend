package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.NeedToKnow;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.Pickup;
import ma.atlaswings.backoffice.user.UserResponse;

/**
 * A product (model v2), with everything the edit page needs. Money: EUR.
 * @param categoryPath from the top-level category down to the product's own category
 * @param peopleTypes every known type, in display order, with its label and the infant flag
 * @param images in order; the first one is the main image
 * @param priceFrom the lowest adult price of all options (if adult is off: of any type)
 * @param requestCount booking requests for this product (0 until Module 4)
 * @param canDelete true only when it has no requests (PRD-09); otherwise turn it off
 */
public record ProductResponse(UUID id, String name, UUID categoryId, List<CategoryRef> categoryPath, String overview,
		String description, List<String> highlights, List<String> included,
		List<String> notIncluded, NeedToKnow needToKnow, List<String> trustSignals, List<PeopleTypeResponse> peopleTypes,
		List<OptionResponse> options, Integer freeCancellationHours, Pickup pickup, Capacity capacity, Payment payment,
		List<Extra> extras, boolean active, List<ImageResponse> images, int optionCount, BigDecimal priceFrom,
		String currency, long requestCount, boolean canDelete, Instant createdAt, Instant updatedAt,
		UserResponse.Inviter updatedBy, List<FaqResponse> faqs, String slug, List<LabelService.LabelRef> labels,
		ProductRequest.Accessibility accessibility, ProductRequest.AdditionalInfo additionalInfo,
		List<DestinationService.DestinationRef> destinations) {

	/** One FAQ item, in order. */
	public record FaqResponse(UUID id, String question, String answer) {
	}

	public record CategoryRef(UUID id, String name) {
	}

	public record PeopleTypeResponse(String code, String label, boolean infant, boolean enabled, Integer minAge,
			Integer maxAge, Integer minCount, Integer maxCount) {
	}

	/**
	 * @param pickup the option's pickup zones (mode "none" when it has none)
	 * @param capacity the option's people per booking and seats per day
	 * @param guide the option's guide ({provided:false} when none)
	 * @param dropoff the option's drop-off ({mode:"none"} when none)
	 * @param privacy private, shared or both (null on migrated options until the next save)
	 * @param itinerary stops and the stored road route ({stops:[], route:null} when none)
	 * @param schedule weekdays and start times (startTimes = the times it makes)
	 * @param people travelers or byType with the types and ages
	 * @param tier null or STARTER, CLASSIC, MOST_POPULAR, PREMIUM, ULTIMATE (design t6e)
	 * @param ribbon null or the option card's ribbon text, e.g. "Most popular"
	 * @param guide the default guide (owner, 2026-12-30: the first active included one, else the first active one,
	 * else the first), provided = it is active; kept for the hub of before
	 * @param guides every guide of the option, in order (design/multiple-guides)
	 * @param minNoticeHours the option's own minimum notice (0 to 720); null = the Form settings one (owner,
	 * 2026-12-30)
	 * @param ribbonTextColor the ribbon's text colour "#rrggbb"; null = automatic (owner, 2026-12-31)
	 */
	public record OptionResponse(UUID id, String name, String description, Integer durationMinutes,
			List<String> startTimes, List<String> included, List<String> notIncluded, List<PriceResponse> prices,
			ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
			ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
			ProductRequest.OptionSchedule schedule, ProductRequest.OptionPeople people, List<UUID> perkIds,
			boolean active, List<ProductRequest.SafetyItem> safety, String tier, String ribbon, String ribbonColor,
			String ribbonFont, List<ProductRequest.Guide> guides, Integer minNoticeHours, String ribbonTextColor) {
	}

	/** @param discountPercent null, or round((1 - price / oldPrice) x 100) */
	public record PriceResponse(String peopleType, BigDecimal price, BigDecimal oldPrice, Integer discountPercent) {
	}

	/**
	 * @param url the image itself (needs the session cookie)
	 * @param position 1 = first = the main image
	 */
	public record ImageResponse(UUID id, String url, String contentType, int sizeBytes, int position,
			boolean main) {
	}

	/**
	 * One row of the products list.
	 * @param priceFromOldPrice the old price of the same option and people type as priceFrom (null =
	 * no discount)
	 * @param seatsPerDay the seats per day of all the options together; null = unlimited (an option is unlimited)
	 * @param pickupAvailable the product offers a pickup
	 * @param requestsPerMonth 12 numbers, January to December of the year asked for (the Requests chart)
	 * @param destinations the product's destinations, A to Z (batch 7)
	 * @param type DAY_TRIP or TRANSFER (batch 25)
	 */
	public record Row(UUID id, String name, String overview, UUID categoryId, List<String> categoryPath,
			String mainImageUrl, int optionCount, BigDecimal priceFrom, BigDecimal priceFromOldPrice, String currency,
			Integer seatsPerDay, boolean pickupAvailable, long requestCount, List<Long> requestsPerMonth, boolean active, Instant updatedAt,
			String slug, List<LabelService.LabelRef> labels, List<DestinationService.DestinationRef> destinations,
			String type) {
	}

}
