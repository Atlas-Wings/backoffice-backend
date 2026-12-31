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
	/** @param payment online payment (batch 11): available (the owner's switch + Stripe set) and the time to pay */
	/** @param guideFlagOnReceipt owner, 2026-12-31: show the language flag on the receipt's guide line */
	public record Settings(FormSettings.Dates dates, FormSettings.Tickets tickets, FormSettings.Contact contact,
			FormSettings.Help help, List<String> messagingApps, OnlinePayment payment,
			FormSettings.Appearance appearance, boolean guideFlagOnReceipt) {

		public Settings(FormSettings.Dates dates, FormSettings.Tickets tickets, FormSettings.Contact contact,
				FormSettings.Help help, List<String> messagingApps, OnlinePayment payment,
				FormSettings.Appearance appearance) {
			this(dates, tickets, contact, help, messagingApps, payment, appearance, true);
		}

		public Settings(FormSettings.Dates dates, FormSettings.Tickets tickets, FormSettings.Contact contact,
				FormSettings.Help help, List<String> messagingApps, OnlinePayment payment) {
			this(dates, tickets, contact, help, messagingApps, payment, FormSettings.Appearance.DEFAULT);
		}

	}

	/** @param holdMinutes batch 16: the spot hold on the last step, which is also the time to pay */
	public record OnlinePayment(boolean available, int timeToPayMinutes,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String publishableKey,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String mode,
			int holdMinutes) {

		/** Without the card fields' key (batch 14 adds publishableKey and mode when available). */
		public OnlinePayment(boolean available, int timeToPayMinutes) {
			this(available, timeToPayMinutes, null, null, 15);
		}

		public OnlinePayment(boolean available, int timeToPayMinutes, String publishableKey, String mode) {
			this(available, timeToPayMinutes, publishableKey, mode, 15);
		}

	}

	/**
	 * @param ref the product id: aw_product in the link, productRef in the request
	 * @param verified always true: the product comes from the back office
	 * @param priceFrom the Adult price of the cheapest option (the product price, without day changes)
	 * @param imageUrl the main image (same-site path, public), or null when the product has no image
	 * @param faqs the product's questions and answers, in order (no ids)
	 * @param slug the product's website URL name (e.g. valet-eureka)
	 * @param trustSignals the product's trust signals that are on, in display order, with label and description
	 * @param accessibility accessibility and fitness, as is (null = not answered)
	 * @param additionalInfo {html} or null (V43)
	 * @param perkTypes the perk catalog (labels of types and items, design/perks)
	 * @param destinations the product's destinations that are on, A to Z (batch 5)
	 * @param bookingForm the booking form of its category (the deepest one with a form), or null (batch 5)
	 */
	public record Product(String ref, String name, boolean verified, Ref category, Ref subCategory, String overview,
			String currency, BigDecimal priceFrom, List<Option> options, List<PeopleType> peopleTypes,
			Capacity capacity, List<ProductRequest.Extra> extras, ProductRequest.Payment payment, Pickup pickup,
			Integer freeCancellationHours, String imageUrl, List<ProductRequest.Faq> faqs, String slug,
			List<ma.atlaswings.backoffice.product.ProductCatalog.TrustSignalDef> trustSignals,
			ProductRequest.Accessibility accessibility, AdditionalInfo additionalInfo,
			List<ma.atlaswings.backoffice.product.ProductCatalog.PerkTypeDef> perkTypes,
			List<Destination> destinations, BookingForm bookingForm) {
	}

	/**
	 * @param key booking, transfer or a form made later; @param name and @param description as set in Forms
	 * @param url the site that serves this form (batch 9)
	 */
	public record BookingForm(String key, String name, String description, String url) {
	}

	/** @param colour a named colour or "#rrggbb" */
	public record Destination(String name, String colour) {
	}

	public record Ref(UUID id, String name) {
	}

	/**
	 * One guide the client may pick (owner, 2026-12-30). name null = the type's name in the client's language; extra =
	 * text only (its cost is in the price); price per booking, null when included.
	 */
	public record Guide(UUID id, String name, String type, List<String> languages, String otherLanguage,
			boolean included, java.math.BigDecimal price, String extra) {

		static Guide of(ProductRequest.Guide g) {
			return new Guide(g.id(), g.name(), g.type(), g.languages(), g.otherLanguage(), g.isIncluded(), g.price(),
					g.extra());
		}

	}

	/**
	 * @param prices the product prices; the day price is in GET /api/public/availability
	 * @param pickup the option's pickup zones (mode "none" when it has none); the booking sends
	 * the place id (places) or the point (radius)
	 * @param capacity the option's people per booking (V33)
	 * @param guide the option's guide: included, or "Add a guide" for its price per booking (request guide: true)
	 * @param dropoff the option's drop-off (free)
	 * @param privacy private, shared or both (null on migrated options until the next save)
	 * @param itinerary the stops and the STORED road route (the form never calls the router)
	 * @param weekdays the days this option runs (mon..sun); availability already closes the others
	 * @param people travelers, by type (V42) or by vehicle (batch 6)
	 * @param scheduleMode fixed, repeating or open (batch 6: no start times, shows the windows)
	 * @param windows open: the opening windows {from, to}; else empty
	 * @param perkIds the product perks (extras) this option offers (batch 6)
	 * @param tier null or STARTER, CLASSIC, MOST_POPULAR, PREMIUM, ULTIMATE (design t6e)
	 * @param ribbon null or the option card's ribbon text, e.g. "Most popular" (owner, 2026-12-25)
	 * @param guides owner, 2026-12-30 (design/multiple-guides): the ACTIVE guides, in order; the client picks one
	 * (request guide: {id, languages: [one]}). {@code guide} = the default one, for the form of before.
	 * @param minNoticeHours owner, 2026-12-30: the option's EFFECTIVE minimum notice in hours (its own, else the Form
	 * settings one); never null
	 * @param ribbonTextColor owner, 2026-12-31: the ribbon's text colour "#rrggbb"; null = automatic (dark or white by
	 * contrast with the ribbon colour)
	 */
	public record Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
			List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
			ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
			ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
			List<String> weekdays, OptionPeople people, String scheduleMode, List<ProductRequest.TimeWindow> windows,
			List<UUID> perkIds, List<Safety> safety, String tier, String ribbon, String ribbonColor,
			String ribbonFont, List<String> nextDayTimes, List<Guide> guides, Integer minNoticeHours,
			String ribbonTextColor) {

		/** Without a ribbon text colour (before 2026-12-31): automatic. */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety, String tier,
				String ribbon, String ribbonColor, String ribbonFont, List<String> nextDayTimes, List<Guide> guides,
				Integer minNoticeHours) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, tier,
					ribbon, ribbonColor, ribbonFont, nextDayTimes, guides, minNoticeHours, null);
		}

		/** Without the minimum notice (before 2026-12-30). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety, String tier,
				String ribbon, String ribbonColor, String ribbonFont, List<String> nextDayTimes, List<Guide> guides) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, tier,
					ribbon, ribbonColor, ribbonFont, nextDayTimes, guides, null);
		}

		/** Without guides (before 2026-12-30). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety, String tier,
				String ribbon, String ribbonColor, String ribbonFont, List<String> nextDayTimes) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, tier,
					ribbon, ribbonColor, ribbonFont, nextDayTimes, List.of(), null);
		}

		/** Without next-day times (owner, 2026-12-30: nextDayTimes = the starts after midnight, "01:00 (next day)"). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety, String tier,
				String ribbon, String ribbonColor, String ribbonFont) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, tier,
					ribbon, ribbonColor, ribbonFont, List.of());
		}

		/** Without a ribbon style (owner, 2026-12-30: ribbonColor "#rrggbb" or null, ribbonFont a form font or null). */
		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety, String tier,
				String ribbon) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, tier,
					ribbon, null, null, List.of());
		}

		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety, String tier) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, tier,
					null);
		}

		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds, List<Safety> safety) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, safety, null);
		}

		public Option(UUID id, String name, String description, Integer durationMinutes, List<String> startTimes,
				List<String> included, List<String> notIncluded, List<ProductRequest.OptionPrice> prices,
				ProductRequest.OptionPickup pickup, Capacity capacity, ProductRequest.OptionGuide guide,
				ProductRequest.OptionDropoff dropoff, String privacy, ProductRequest.OptionItinerary itinerary,
				List<String> weekdays, OptionPeople people, String scheduleMode,
				List<ProductRequest.TimeWindow> windows, List<UUID> perkIds) {
			this(id, name, description, durationMinutes, startTimes, included, notIncluded, prices, pickup, capacity,
					guide, dropoff, privacy, itinerary, weekdays, people, scheduleMode, windows, perkIds, List.of());
		}

	}

	/**
	 * Batch 19: a safety item the option offers (active ones, in the owner's order).
	 * @param maxQuantity per booking; null = up to 20
	 */
	public record Safety(String kind, String name, java.math.BigDecimal price, Integer maxQuantity) {
	}

	/**
	 * Who the option prices (V42). travelers: the form asks "Travelers: N" (tickets {"traveler": N});
	 * byType: a count per type (tickets {"adult": 2, ...}); byVehicle (batch 6): "Travelers: N"
	 * (tickets {"traveler": N}) then one vehicle whose maxPeople fits (request vehicleClassId).
	 * bySeat (batch 13): "Seats: N" (tickets {"traveler": N}) then one vehicle card whose ranges reach N.
	 * @param vehicles byVehicle / bySeat: cheapest first; else empty
	 * @param seatRule bySeat only: ALL_SEATS (batch 15: the only rule); null otherwise
	 * @param priceRanges travelers with ranges only (batch 15): {from, to, price, oldPrice}; the range holding the
	 * ticket count prices every ticket (day prices in availability, keyed "traveler:from"); null otherwise
	 */
	public record OptionPeople(String mode, List<OptionPeopleType> types, List<Vehicle> vehicles,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			String seatRule,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> priceRanges) {

		public OptionPeople(String mode, List<OptionPeopleType> types, List<Vehicle> vehicles, String seatRule) {
			this(mode, types, vehicles, seatRule, null);
		}

	}

	/**
	 * @param price byVehicle: the whole vehicle; bySeat: its cheapest seat price (the product price; the day price
	 * is in availability, keyed by vehicleClassId, and "vehicleClassId:from" for each bySeat range)
	 * @param seatRanges bySeat only: {from, to, price, oldPrice}; null otherwise
	 * @param imageUrl the class cover image (public, like the transfer form's cars), or null
	 */
	public record Vehicle(UUID vehicleClassId, String name, Integer maxPeople, java.math.BigDecimal price,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> seatRanges,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
			List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> priceRanges, String imageUrl,
			Integer minCapacity) {

		/** Without the min passengers (none). */
		public Vehicle(UUID vehicleClassId, String name, Integer maxPeople, java.math.BigDecimal price,
				List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> seatRanges,
				List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> priceRanges, String imageUrl) {
			this(vehicleClassId, name, maxPeople, price, seatRanges, priceRanges, imageUrl, null);
		}

		public Vehicle(UUID vehicleClassId, String name, Integer maxPeople, java.math.BigDecimal price,
				List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> seatRanges,
				List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> priceRanges) {
			this(vehicleClassId, name, maxPeople, price, seatRanges, priceRanges, null);
		}

		/** @param priceRanges batch 18: people from..to → the whole vehicle's price (the form shows the one for N) */
		public Vehicle(UUID vehicleClassId, String name, Integer maxPeople, java.math.BigDecimal price,
				List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> seatRanges) {
			this(vehicleClassId, name, maxPeople, price, seatRanges, null);
		}

	}

	/** @param countsInSeats false for infants when the form settings say infants don't count */
	public record OptionPeopleType(String code, String label, Integer minAge, Integer maxAge, boolean countsInSeats) {
	}

	/** @param html made by the server (reduced allow-list) */
	public record AdditionalInfo(String html) {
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

	/** @param status open, closed or full; @param seatsLeft 0 unless open; null = open and unlimited */
	public record OptionDay(String status, Integer seatsLeft) {
	}

	/** POST /api/public/requests → 201 */
	/** @param payment null = "Send request"; else the Stripe page to open (batch 11) */
	public record Created(String reference,
			ma.atlaswings.backoffice.payment.OnlinePaymentService.Start payment) {

		public Created(String reference) {
			this(reference, null);
		}

	}

}
