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
 * @param accessibility accessibility and fitness (V39): left out = all unanswered (create) or unchanged (edit)
 * @param additionalInfo rich text (V43): left out = none (create) or unchanged (edit); content null or an
 * empty document clears it
 * @param destinationIds the product's destinations (DestinationService), like labelIds
 */
public record ProductRequest(String name, UUID categoryId, String overview, String description,
		List<String> highlights, List<String> included, List<String> notIncluded,
		NeedToKnow needToKnow, List<String> trustSignals, List<PeopleType> peopleTypes, List<Option> options,
		Integer freeCancellationHours, Pickup pickup, Capacity capacity, Payment payment, List<Extra> extras,
		Boolean active, List<Faq> faqs, String slug, List<UUID> labelIds, Accessibility accessibility,
		AdditionalInfo additionalInfo, List<UUID> destinationIds) {

	/** Without the FAQ (the rules and the stored columns; the FAQ is added from its table). */
	public ProductRequest(String name, UUID categoryId, String overview, String description, List<String> highlights,
			List<String> included, List<String> notIncluded, NeedToKnow needToKnow, List<String> trustSignals,
			List<PeopleType> peopleTypes, List<Option> options, Integer freeCancellationHours, Pickup pickup,
			Capacity capacity, Payment payment, List<Extra> extras, Boolean active) {
		this(name, categoryId, overview, description, highlights, included, notIncluded, needToKnow, trustSignals,
				peopleTypes, options, freeCancellationHours, pickup, capacity, payment, extras, active, null, null, null,
				null, null, null);
	}

	/** The same product with this FAQ list. */
	public ProductRequest withFaqs(List<Faq> list) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active, list,
				this.slug, this.labelIds, this.accessibility, this.additionalInfo, this.destinationIds);
	}

	/** The same product with this product-level capacity. */
	public ProductRequest withCapacity(Capacity value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, value, this.payment, this.extras, this.active, this.faqs,
				this.slug, this.labelIds, this.accessibility, this.additionalInfo, this.destinationIds);
	}

	/** The same product with this slug. */
	public ProductRequest withSlug(String value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active,
				this.faqs, value, this.labelIds, this.accessibility, this.additionalInfo, this.destinationIds);
	}

	/** The same product with these options. */
	public ProductRequest withOptions(List<Option> value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, value,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active,
				this.faqs, this.slug, this.labelIds, this.accessibility, this.additionalInfo, this.destinationIds);
	}

	/** The same product with this accessibility block. */
	public ProductRequest withAccessibility(Accessibility value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active,
				this.faqs, this.slug, this.labelIds, value, this.additionalInfo, this.destinationIds);
	}

	/** The same product with this additional information. */
	public ProductRequest withAdditionalInfo(AdditionalInfo value) {
		return new ProductRequest(this.name, this.categoryId, this.overview, this.description, this.highlights,
				this.included, this.notIncluded, this.needToKnow, this.trustSignals, this.peopleTypes, this.options,
				this.freeCancellationHours, this.pickup, this.capacity, this.payment, this.extras, this.active,
				this.faqs, this.slug, this.labelIds, this.accessibility, value, this.destinationIds);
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
	 * @param privacy private, shared or both; required on save (null only on migrated options, V38)
	 * @param itinerary ordered stops; the road route is made by the server (V40)
	 * @param schedule weekdays and start times (V41); startTimes = the times it makes (kept by the server)
	 * @param people travelers (one price) or byType (V42); left out = byType with the product's enabled types
	 * @param active batch 17: off = not on the booking form (bookings already made stay); left out = on
	 * @param safety batch 19: the option's safety items (booster, child seat), in order; null = none
	 * @param tier design t6e: null (no tier) or STARTER, CLASSIC, MOST_POPULAR, PREMIUM, ULTIMATE; options of one
	 * product may share a tier (owner, 2026-12-25: no longer in the UI; kept as it is)
	 * @param ribbon owner, 2026-12-25: an optional strip on the option card, e.g. "Most popular"; trimmed, empty =
	 * null, one line, 24 characters at most
	 * @param ribbonColor owner, 2026-12-30: null = today's ribbon colour, else "#rrggbb" (lower case); kept when the
	 * ribbon is off
	 * @param ribbonFont owner, 2026-12-30: null = the form's font, else one of the form fonts; kept when the ribbon is
	 * off
	 * @param guides owner, 2026-12-30 (design/multiple-guides): the option's guides, in order, at most 10; the client
	 * picks one. Null (stored before) = made from {@code guide} (see OptionDefaults.guides). {@code guide} is then the
	 * default guide (OptionDefaults.defaultGuide), kept for the readers of before.
	 * @param minNoticeHours owner, 2026-12-30: the option's own minimum notice, 0 to 720 hours (0 = none); null = the
	 * Form settings one (dates.minNoticeHours, read live)
	 * @param ribbonTextColor owner, 2026-12-31: null = automatic (the form picks dark or white by contrast), else
	 * "#rrggbb" (lower case), no contrast rule; kept when the ribbon is off
	 */
	public record Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
			List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
			Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
			OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active, List<SafetyItem> safety,
			String tier, String ribbon, String ribbonColor, String ribbonFont, List<Guide> guides,
			Integer minNoticeHours, String ribbonTextColor) {

		public Option {
			active = !Boolean.FALSE.equals(active);
		}

		/** Without a ribbon text colour (before 2026-12-31): automatic. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active,
				List<SafetyItem> safety, String tier, String ribbon, String ribbonColor, String ribbonFont,
				List<Guide> guides, Integer minNoticeHours) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, safety, tier, ribbon,
					ribbonColor, ribbonFont, guides, minNoticeHours, null);
		}

		/** Without its own minimum notice (before 2026-12-30): the Form settings one. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active,
				List<SafetyItem> safety, String tier, String ribbon, String ribbonColor, String ribbonFont,
				List<Guide> guides) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, safety, tier, ribbon,
					ribbonColor, ribbonFont, guides, null);
		}

		/** Without guides (before 2026-12-30): made from {@code guide}. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active,
				List<SafetyItem> safety, String tier, String ribbon, String ribbonColor, String ribbonFont) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, safety, tier, ribbon,
					ribbonColor, ribbonFont, null);
		}

		/** Without a ribbon style (before 2026-12-30). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active,
				List<SafetyItem> safety, String tier, String ribbon) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, safety, tier, ribbon, null,
					null);
		}

		/** The same option with this ribbon style. */
		public Option withRibbonStyle(String color, String font) {
			return new Option(this.id, this.name, this.description, this.durationMinutes, this.startTimes,
					this.included, this.notIncluded, this.prices, this.pickup, this.capacity, this.guide, this.dropoff,
					this.privacy, this.itinerary, this.schedule, this.people, this.perkIds, this.active, this.safety,
					this.tier, this.ribbon, color, font, this.guides, this.minNoticeHours, this.ribbonTextColor);
		}

		/** Without a ribbon. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active,
				List<SafetyItem> safety, String tier) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, safety, tier, null);
		}

		/** Without a tier (design t6e). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active,
				List<SafetyItem> safety) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, safety, null);
		}

		/** Without safety items (batch 19). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds, Boolean active) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, active, null);
		}

		/** Batch 19: the active safety items, in order (the form offers these). */
		public List<SafetyItem> activeSafety() {
			return (this.safety == null) ? List.of()
					: this.safety.stream().filter((s) -> Boolean.TRUE.equals(s.active())).toList();
		}

		/** Without on/off (batch 17): on. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people, List<UUID> perkIds) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, perkIds, true, null);
		}

		/** On the booking form. */
		public boolean isActive() {
			return !Boolean.FALSE.equals(this.active);
		}

		/** Without perks (batch 6): null = every product perk. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary,
				OptionSchedule schedule, OptionPeople people) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, schedule, people, null);
		}

		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff, String privacy, OptionItinerary itinerary) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, null, null);
		}

		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup,
				Capacity capacity, OptionGuide guide, OptionDropoff dropoff) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, null, null);
		}

		/** The same option with this itinerary. */
		public Option withItinerary(OptionItinerary value) {
			return new Option(this.id, this.name, this.description, this.durationMinutes, this.startTimes,
					this.included, this.notIncluded, this.prices, this.pickup, this.capacity, this.guide, this.dropoff,
					this.privacy, value, this.schedule, this.people, this.perkIds, this.active, this.safety, this.tier,
					this.ribbon, this.ribbonColor, this.ribbonFont, this.guides, this.minNoticeHours, this.ribbonTextColor);
		}

		/** The same option with these perks. */
		public Option withPerkIds(List<UUID> value) {
			return new Option(this.id, this.name, this.description, this.durationMinutes, this.startTimes,
					this.included, this.notIncluded, this.prices, this.pickup, this.capacity, this.guide, this.dropoff,
					this.privacy, this.itinerary, this.schedule, this.people, value, this.active, this.safety, this.tier,
					this.ribbon, this.ribbonColor, this.ribbonFont, this.guides, this.minNoticeHours, this.ribbonTextColor);
		}

		/** The same option with these people and prices. */
		public Option withPeople(OptionPeople value, List<OptionPrice> pricesValue) {
			return new Option(this.id, this.name, this.description, this.durationMinutes, this.startTimes,
					this.included, this.notIncluded, pricesValue, this.pickup, this.capacity, this.guide, this.dropoff,
					this.privacy, this.itinerary, this.schedule, value, this.perkIds, this.active, this.safety, this.tier,
					this.ribbon, this.ribbonColor, this.ribbonFont, this.guides, this.minNoticeHours, this.ribbonTextColor);
		}

		/** Without pickup zones, own capacity, guide or drop-off. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, null, null, null,
					null, null, null);
		}

		/** Without own capacity, guide or drop-off. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<OptionPrice> prices, OptionPickup pickup) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, null, null,
					null, null, null);
		}

	}

	/**
	 * A safety item of one option (batch 19).
	 * @param kind booster or child_seat (see SafetyKinds)
	 * @param active offered on the form
	 * @param price per unit, EUR, 0 = free
	 * @param maxQuantity per booking, 1..20; null = up to 20
	 * @param position the order on the form (renumbered 0..n-1 on save)
	 */
	public record SafetyItem(String kind, Boolean active, BigDecimal price, Integer maxQuantity, Integer position) {
	}

	/**
	 * One guide of an option (owner, 2026-12-30, design/multiple-guides). The client picks one per booking.
	 * @param id kept on save; left out = a new one (the server gives it)
	 * @param active off = not on the form (bookings made keep their copy); left out = on
	 * @param name null (= the type's name, in the client's language) or 1 to 60 characters
	 * @param type driver, local, certified or cookingInstructor
	 * @param languages 1 or more of en, fr, es, it, ar, other
	 * @param otherLanguage required with "other", 1 to 40 characters
	 * @param included true = in the price (free)
	 * @param price required (0 or more) when not included; per booking; null when included
	 * @param extra null or at most 80 characters, text only ("Teaches you how to cook"): its cost is in the price
	 */
	public record Guide(UUID id, Boolean active, String name, String type, List<String> languages,
			String otherLanguage, Boolean included, BigDecimal price, String extra) {

		public boolean isActive() {
			return !Boolean.FALSE.equals(this.active);
		}

		public boolean isIncluded() {
			return Boolean.TRUE.equals(this.included);
		}

		/** The old single-guide view of this guide ({@code provided} = active). */
		public OptionGuide view() {
			return new OptionGuide(isActive(), this.type, this.languages, this.otherLanguage, this.included, this.price);
		}

		public Guide withActive(boolean value) {
			return new Guide(this.id, value, this.name, this.type, this.languages, this.otherLanguage, this.included,
					this.price, this.extra);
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
	 * The drop-off of one option (V33). Free, except mode radius (batch 13: a price per ring).
	 * @param mode none, samePickup (only when the option's pickup is on), other or radius
	 * @param place other: a map pin with a name (or address instead, never both)
	 * @param address other: a typed address, 1 to 200 characters; on a booking's radius copy: the address given
	 * @param center radius only: like a pickup radius center
	 * @param rings radius only: 1 to 10, like pickup rings (price per booking)
	 */
	public record OptionDropoff(String mode, DropoffPlace place, String address,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			PickupCenter center,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<PickupRing> rings) {

		public OptionDropoff(String mode, DropoffPlace place, String address) {
			this(mode, place, address, null, null);
		}

	}

	/** @param name 1 to 80 characters */
	public record DropoffPlace(String name, Double lat, Double lng) {
	}

	/**
	 * When an option runs (V41). The same times on every ticked weekday.
	 * @param weekdays mon..sun, 1 to 7; unticked days are closed for this option
	 * @param mode fixed (times), repeating (windows stepped by everyMinutes) or open (batch 6: windows, no
	 * start times; the customer comes any time in a window)
	 * @param times fixed: 1 to 48, HH:mm, unique, sorted
	 * @param windows repeating and open: 1 to 6, from before to, no overlap
	 * @param everyMinutes repeating: 15, 30, 45 or 60
	 */
	public record OptionSchedule(List<String> weekdays, String mode, List<String> times, List<TimeWindow> windows,
			Integer everyMinutes) {
	}

	/** @param from HH:mm; @param to HH:mm, after from (included in the times it makes) */
	public record TimeWindow(String from, String to) {
	}

	/**
	 * Who the option prices (V42).
	 * @param mode travelers (one price, peopleType "traveler"), byType, byVehicle (batch 6: a price per whole
	 * vehicle) or bySeat (batch 13: seat price ranges per vehicle)
	 * @param types byType: 1 to 5 of adult, senior, youth, child, infant (adult required), ages 0..99, no overlap
	 * @param vehicles byVehicle / bySeat: 1 to 10 rows, one per vehicle class
	 * @param vehicleCharge input only, before batch 13: "VEHICLE" is ignored, "SEAT" is refused (now bySeat); never
	 * saved or returned
	 * @param priceRanges travelers only (batch 15, optional): ticket ranges {from, to, price, oldPrice}; the range
	 * holding the total ticket count prices every ticket. Null = the single price in prices.
	 * @param seatRule bySeat only: ALL_SEATS (the range of the total count prices every seat; batch 15: the only
	 * rule, STEPPED was removed by V61); null otherwise
	 */
	public record OptionPeople(String mode, List<OptionPeopleType> types, List<VehicleRow> vehicles,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			String vehicleCharge,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			String seatRule,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<SeatRange> priceRanges) {

		public static final String SEAT = "SEAT";

		public static final String ALL_SEATS = "ALL_SEATS";

		public static final String STEPPED = "STEPPED";

		public OptionPeople {
			vehicles = (vehicles != null) ? vehicles : List.of();
			if (!"bySeat".equals(mode)) {
				seatRule = null;
			}
			if (!"travelers".equals(mode) || (priceRanges != null && priceRanges.isEmpty())) {
				priceRanges = null;
			}
		}

		/** Without travelers price ranges (batch 15). */
		public OptionPeople(String mode, List<OptionPeopleType> types, List<VehicleRow> vehicles, String vehicleCharge,
				String seatRule) {
			this(mode, types, vehicles, vehicleCharge, seatRule, null);
		}

		public OptionPeople(String mode, List<OptionPeopleType> types, List<VehicleRow> vehicles,
				String vehicleCharge) {
			this(mode, types, vehicles, vehicleCharge, null, null);
		}

		public OptionPeople(String mode, List<OptionPeopleType> types, List<VehicleRow> vehicles) {
			this(mode, types, vehicles, null, null, null);
		}

		public OptionPeople(String mode, List<OptionPeopleType> types) {
			this(mode, types, null, null, null, null);
		}

		/** travelers (batch 15): the range holding this many tickets, or null (no ranges, or past the last). */
		public SeatRange priceRange(int tickets) {
			if (this.priceRanges == null) {
				return null;
			}
			return this.priceRanges.stream()
				.filter((r) -> r.from() != null && r.to() != null && tickets >= r.from() && tickets <= r.to())
				.findFirst()
				.orElse(null);
		}

		/** travelers with ranges: the last range's to (the most tickets priced), else null. */
		public Integer lastPricedTicket() {
			return (this.priceRanges == null || this.priceRanges.isEmpty()) ? null
					: this.priceRanges.get(this.priceRanges.size() - 1).to();
		}

		/** byVehicle or bySeat: the booking picks a vehicle row. */
		public boolean withVehicles() {
			return "byVehicle".equals(this.mode) || "bySeat".equals(this.mode);
		}

	}

	/**
	 * One vehicle of a byVehicle option.
	 * @param maxPeople the class capacity (read-only, set by the server)
	 * @param price the cheapest range (set by the server, for "from" prices); before batch 18 the whole vehicle
	 * @param seatRanges bySeat only (before batch 18; V67 turned them into priceRanges): never saved any more
	 * @param priceRanges batch 18: people from..to → one price for the WHOLE vehicle; 1 to 60 ranges, no gaps or
	 * overlaps between the first and the last, the last within maxPeople; a group size without a range = the
	 * vehicle is not offered for it
	 * @param minCapacity owner, 2026-12-31: the class's min passengers, read live (read-only, never saved; left out
	 * when the class has none): under it the vehicle is not offered
	 */
	public record VehicleRow(UUID vehicleClassId, Integer maxPeople, BigDecimal price,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<SeatRange> seatRanges,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<SeatRange> priceRanges,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			Integer minCapacity) {

		public VehicleRow(UUID vehicleClassId, Integer maxPeople, BigDecimal price, List<SeatRange> seatRanges,
				List<SeatRange> priceRanges) {
			this(vehicleClassId, maxPeople, price, seatRanges, priceRanges, null);
		}

		/** Owner, 2026-12-31: fewer people than the class's min passengers (no minimum = never). */
		public boolean underMinimum(int people) {
			return this.minCapacity != null && people < this.minCapacity;
		}

		public VehicleRow(UUID vehicleClassId, Integer maxPeople, BigDecimal price) {
			this(vehicleClassId, maxPeople, price, null, null);
		}

		public VehicleRow(UUID vehicleClassId, Integer maxPeople, BigDecimal price, List<SeatRange> seatRanges) {
			this(vehicleClassId, maxPeople, price, seatRanges, null);
		}

		/**
		 * Batch 18: the whole vehicle's price for this many people (the range holding them), or null when the
		 * vehicle is not offered for them. A row saved before batch 18 without ranges: its price up to maxPeople.
		 */
		public BigDecimal priceFor(int people) {
			if (this.priceRanges == null || this.priceRanges.isEmpty()) {
				return (this.maxPeople != null && people <= this.maxPeople) ? this.price : null;
			}
			// The class capacity is followed live: a smaller vehicle now can't take more than it holds.
			if (this.maxPeople != null && people > this.maxPeople) {
				return null;
			}
			return this.priceRanges.stream()
				.filter((r) -> r.from() != null && r.to() != null && people >= r.from() && people <= r.to())
				.map(SeatRange::price)
				.findFirst()
				.orElse(null);
		}

		/** bySeat: the most seats the ranges price (the last "to"); null without ranges. */
		public Integer lastSeat() {
			return (this.seatRanges == null || this.seatRanges.isEmpty()) ? null
					: this.seatRanges.get(this.seatRanges.size() - 1).to();
		}

	}

	/**
	 * A bySeat price range (batch 13): seats from..to (whole numbers) at price per seat.
	 * @param oldPrice null, or higher than price (shown crossed out)
	 */
	public record SeatRange(Integer from, Integer to, BigDecimal price, BigDecimal oldPrice) {
	}

	public record OptionPeopleType(String code, Integer minAge, Integer maxAge) {
	}

	/**
	 * Additional information (V43): rich text. The server cleans content (reduced Legal allow-list) and makes html.
	 * @param html made by the server; a value sent is ignored
	 */
	public record AdditionalInfo(tools.jackson.databind.JsonNode content, String html) {
	}

	/**
	 * The itinerary of one option (design/option-itinerary).
	 * @param stops 0 to 25, in order
	 * @param route made by the server from the stops (null with 0 or 1 stop); a route sent is ignored
	 */
	public record OptionItinerary(List<ItineraryStop> stops, ItineraryRoute route) {
	}

	/**
	 * @param id kept for an existing stop; a new one may send none
	 * @param name 1 to 80 characters
	 * @param activity what you'll do, 0 to 1000 characters (300 before batch 12)
	 * @param durationMinutes time there, 0 to 1440, optional
	 * @param admission included, free, notIncluded or null
	 */
	public record ItineraryStop(UUID id, String name, Double lat, Double lng, String activity, Integer durationMinutes,
			String admission) {
	}

	/**
	 * @param geometry encoded polyline (precision 5)
	 * @param durationMinutes null for a straight-line route
	 * @param source osrm (roads) or straight (OSRM failed: straight segments)
	 */
	public record ItineraryRoute(String geometry, BigDecimal distanceKm, Integer durationMinutes, String source) {
	}

	/**
	 * Accessibility and fitness (design/product-accessibility). null = not answered.
	 * @param allSurfacesAccessible only when wheelchair is true (else null)
	 * @param difficulty easy, moderate, challenging or null
	 */
	public record Accessibility(Boolean wheelchair, Boolean allSurfacesAccessible, Boolean stroller,
			Boolean serviceAnimals, NotSuitableFor notSuitableFor, String difficulty) {
	}

	/** @param babiesUnderAge null (not checked) or 0 to 17 */
	public record NotSuitableFor(Integer babiesUnderAge, Boolean backProblems, Boolean pregnant,
			Boolean heartProblems) {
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
	 * A perk (design/perks).
	 * @param name the catalog label (set by the server), or the free name for type "other"
	 * @param type a perk type code (ProductCatalog.PERK_TYPES)
	 * @param item the item code of that type; null for "other"
	 * @param pricing "included" (free, never adds), "perPerson" (price x people) or "perGroup" (counted once)
	 * @param price null when included
	 * @param peopleTypePrices no longer used (old meals only)
	 * @param required always added to a public booking (batch 12); perPerson / perGroup only, false for included;
	 * left out = false
	 */
	public record Extra(UUID id, String name, String type, String item, String pricing, BigDecimal price,
			List<PeopleTypePrice> peopleTypePrices, Boolean required) {

		/** Left out or null = false, so it is always true or false in the answers. */
		public Extra {
			required = Boolean.TRUE.equals(required);
		}

		/** Before batch 12 (not required). */
		public Extra(UUID id, String name, String type, String item, String pricing, BigDecimal price,
				List<PeopleTypePrice> peopleTypePrices) {
			this(id, name, type, item, pricing, price, peopleTypePrices, false);
		}

		/** Without an item (old shape). */
		public Extra(UUID id, String name, String type, String pricing, BigDecimal price,
				List<PeopleTypePrice> peopleTypePrices) {
			this(id, name, type, null, pricing, price, peopleTypePrices, false);
		}


	}

	public record PeopleTypePrice(String peopleType, BigDecimal price) {
	}

}
