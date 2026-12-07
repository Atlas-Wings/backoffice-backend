package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Create or edit a product (model v2): always the full product (a list left out = empty). The
 * rules are in {@link ProductRules}. Also the shape that is stored (then every value is checked
 * and filled in). Money: EUR.
 * @param categoryId one category, any level of the tree (PRD-04)
 * @param overview one or two lines, 160 characters at most
 * @param trustSignals the codes that are ON ({@link ProductCatalog#TRUST_SIGNALS})
 * @param peopleTypes one entry per known type ({@link ProductCatalog#PEOPLE_TYPES}); left out = off
 * @param options at least one: each with its start times and prices
 * @param freeCancellationHours null = no free cancellation, else 24, 48 or 72
 * @param payment stored only for now (the form shows "Coming soon"); left out = full payment only
 * @param active left out: true (create) or unchanged (edit)
 */
public record ProductRequest(String name, UUID categoryId, String overview, String description,
		List<String> highlights, List<String> included, List<String> notIncluded,
		NeedToKnow needToKnow, List<String> trustSignals, List<PeopleType> peopleTypes, List<Option> options,
		Integer freeCancellationHours, Pickup pickup, Capacity capacity, Payment payment, List<Extra> extras,
		Boolean active) {

	/** Four short lists; an empty one is hidden on the form. */
	public record NeedToKnow(List<String> whatToBring, List<String> notAllowed, List<String> accessibility,
			List<String> additionalInfo) {
	}

	/**
	 * @param code a known people type ("adult", "child", "infant")
	 * @param minCount people of this type per booking at least (null = 0)
	 * @param maxCount at most; null = no limit
	 */
	public record PeopleType(String code, Boolean enabled, Integer minAge, Integer maxAge, Integer minCount,
			Integer maxCount) {
	}

	/**
	 * @param id keep it for an existing option; a new one may send its own random UUID or none
	 * @param durationMinutes null = not set (the duration is per option only, owner decision)
	 * @param included shown on top of the product's Included list (the form merges them)
	 * @param prices one per enabled people type
	 */
	public record Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
			List<String> included, List<String> notIncluded, List<OptionPrice> prices) {
	}

	/** @param oldPrice null, or higher than the price (the form shows the discount) */
	public record OptionPrice(String peopleType, BigDecimal price, BigDecimal oldPrice) {
	}

	/** @param note shown under the pickup address field; kept only when available */
	public record Pickup(Boolean available, String note) {
	}

	/** People per booking (all types together) and seats per day (PRD-14, 15, 17). */
	public record Capacity(Integer minPeople, Integer maxPeople, Integer seatsPerDay) {
	}

	/**
	 * @param depositType "none" (full payment only), "fixed" (an amount in EUR) or "percent"
	 * @param depositValue the amount or the percentage; null for "none"
	 * @param allowFullPayment the customer may pay everything now instead of the deposit
	 */
	public record Payment(String depositType, BigDecimal depositValue, Boolean allowFullPayment) {
	}

	/**
	 * @param type "guide" (always per group), "meal" or "other"
	 * @param pricing "perPerson" (price x people) or "perGroup" (counted once)
	 * @param price for every case except a meal per person
	 * @param peopleTypePrices only for a meal per person: one price for every enabled people type
	 */
	public record Extra(UUID id, String name, String type, String pricing, BigDecimal price,
			List<PeopleTypePrice> peopleTypePrices) {
	}

	public record PeopleTypePrice(String peopleType, BigDecimal price) {
	}

}
