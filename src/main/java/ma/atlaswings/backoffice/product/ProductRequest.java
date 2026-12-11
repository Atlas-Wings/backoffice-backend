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
 * @param faqs the full ordered FAQ list (replaces it); left out = none (create) or unchanged (edit)
 * @param slug the website URL name (Slugs); left out = made from the name (create) or unchanged (edit)
 * @param labelIds the product's labels (LabelService): left out = none (create) or unchanged (edit);
 * never part of the stored shape (labels have their own table and log entry)
 */
public record ProductRequest(String name, UUID categoryId, String overview, String description,
		List<String> highlights, List<String> included, List<String> notIncluded,
		NeedToKnow needToKnow, List<String> trustSignals, List<PeopleType> peopleTypes, List<Option> options,
		Integer freeCancellationHours, Pickup pickup, Capacity capacity, Payment payment, List<Extra> extras,
		Boolean active, List<Faq> faqs, String slug, List<UUID> labelIds) {

	/** Without the FAQ (the rules and the stored columns; the FAQ is added from its table). */
	public ProductRequest(String name, UUID categoryId, String overview, String description, List<String> highlights,
			List<String> included, List<String> notIncluded, NeedToKnow needToKnow, List<String> trustSignals,
			List<PeopleType> peopleTypes, List<Option> options, Integer freeCancellationHours, Pickup pickup,
			Capacity capacity, Payment payment, List<Extra> extras, Boolean active) {
		this(name, categoryId, overview, description, highlights, included, notIncluded, needToKnow, trustSignals,
				peopleTypes, options, freeCancellationHours, pickup, capacity, payment, extras, active, null, null, null);
	}

	/** The same product with this FAQ list. */
	public ProductRequest withFaqs(List<Faq> list) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active, list,
				this.slug, this.labelIds);
	}

	/** The same product with this product-level capacity. */
	public ProductRequest withCapacity(Capacity value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, value, this.payment, this.extras, this.active, this.faqs,
				this.slug, this.labelIds);
	}

	/** The same product with this slug. */
	public ProductRequest withSlug(String value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active,
				this.faqs, value, this.labelIds);
	}

	/**
	 * One FAQ item. An id sent in it is ignored.
	 * @param question 1 to 200 characters, one line
	 * @param answer 1 to 2000 characters, plain text, line breaks kept
	 */
	public record Faq(String question, String answer) {
	}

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
	 * @param pickup the option's pickup zones; left out = mode "none" (stored options from before V31 too)
	 * @param capacity people per booking and seats per day of this option (V33); left out = a copy of
	 * the product's capacity
	 * @param guide the option's guide (V33); left out = no guide
	 * @param dropoff the option's drop-off (V33); left out = mode "none"
	 */
	public record Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
			List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
			Capacity capacity, OptionGuide guide, OptionDropoff dropoff) {

		/** Without pickup zones, own capacity, guide or drop-off. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, null, null, null,
					null);
		}

		/** Without own capacity, guide or drop-off. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, null, null,
					null);
		}

	}

	/**
	 * The guide of one option (V33). Not provided: everything else null or empty.
	 * @param type driver, local, certified or cookingInstructor
	 * @param languages en, fr, es, it, ar, other; 1 or more when provided (empty only on migrated data)
	 * @param otherLanguage required when languages has "other", 1 to 40 characters
	 * @param included true = in the price (free)
	 * @param price required (0 or more) when not included; per booking, product currency
	 */
	public record OptionGuide(Boolean provided, String type, List<String> languages, String otherLanguage,
			Boolean included, BigDecimal price) {
	}

	/**
	 * The drop-off of one option (V33). Free.
	 * @param mode none, samePickup (only when the option's pickup is on) or other
	 * @param place other: a map pin with a name (or address instead, never both)
	 * @param address other: a typed address, 1 to 200 characters
	 */
	public record OptionDropoff(String mode, DropoffPlace place, String address) {
	}

	/** @param name 1 to 80 characters */
	public record DropoffPlace(String name, Double lat, Double lng) {
	}

	/**
	 * The pickup of one option (pickup zones contract). Mode "none": no pickup; "places": fixed
	 * points; "radius": rings around one center. Price per booking; null or 0 = free.
	 * @param note shown under the pickup field
	 * @param places only for "places", 1 to 30
	 * @param center only for "radius"
	 * @param rings only for "radius", 1 to 10, radius strictly growing
	 */
	public record OptionPickup(String mode, String note, List<PickupPlace> places, PickupCenter center,
			List<PickupRing> rings) {
	}

	/** @param id kept for an existing place; a new one may send none */
	public record PickupPlace(UUID id, String name, Double lat, Double lng, BigDecimal price) {
	}

	/** @param label optional, e.g. the hotel name */
	public record PickupCenter(Double lat, Double lng, String label) {
	}

	/** @param radiusKm more than 0, 300 at most, one decimal */
	public record PickupRing(UUID id, BigDecimal radiusKm, BigDecimal price) {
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
	 * @param type "meal" or "other" (the guide is per option since V33)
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
