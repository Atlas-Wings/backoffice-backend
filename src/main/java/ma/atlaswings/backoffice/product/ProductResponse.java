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
		UserResponse.Inviter updatedBy) {

	public record CategoryRef(UUID id, String name) {
	}

	public record PeopleTypeResponse(String code, String label, boolean infant, boolean enabled, Integer minAge,
			Integer maxAge, Integer minCount, Integer maxCount) {
	}

	public record OptionResponse(UUID id, String name, String description, Integer durationMinutes,
			List<String> startTimes, List<String> included, List<String> notIncluded, List<PriceResponse> prices) {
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
	 * @param seatsPerDay the seats limit per day
	 * @param pickupAvailable the product offers a pickup
	 * @param requestsPerMonth 12 numbers, January to December of the year asked for (the Requests chart)
	 */
	public record Row(UUID id, String name, String overview, UUID categoryId, List<String> categoryPath,
			String mainImageUrl, int optionCount, BigDecimal priceFrom, BigDecimal priceFromOldPrice, String currency,
			int seatsPerDay, boolean pickupAvailable, long requestCount, List<Long> requestsPerMonth, boolean active, Instant updatedAt) {
	}

}
