package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.ProductCatalog.PeopleTypeDef;
import ma.atlaswings.backoffice.product.ProductRequest.Accessibility;
import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.ItineraryStop;
import ma.atlaswings.backoffice.product.ProductRequest.NotSuitableFor;
import ma.atlaswings.backoffice.product.ProductRequest.OptionItinerary;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.NeedToKnow;
import ma.atlaswings.backoffice.product.ProductRequest.DropoffPlace;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionDropoff;
import ma.atlaswings.backoffice.product.ProductRequest.OptionGuide;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPickup;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleType;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleTypePrice;
import ma.atlaswings.backoffice.product.ProductRequest.Pickup;
import ma.atlaswings.backoffice.product.ProductRequest.PickupCenter;
import ma.atlaswings.backoffice.product.ProductRequest.PickupPlace;
import ma.atlaswings.backoffice.product.ProductRequest.PickupRing;

/**
 * Checks a product (model v2) and gives back the clean version: trimmed, ids filled in, times
 * sorted, every known people type listed, prices with 2 decimals. Every problem is collected; one
 * reason per problem, starting with the field path ("options[0].prices[1].oldPrice: ...") so the
 * page can mark the right section.
 */
final class ProductRules {

	static final int NAME_MIN = 2;

	static final int NAME_MAX = 120;

	static final int OVERVIEW_MAX = 160;

	static final int DESCRIPTION_MAX = 5000;

	static final int DURATION_MIN = 5;

	static final int DURATION_MAX = 7 * 24 * 60;

	static final int ITEM_MAX = 120;

	static final int HIGHLIGHTS_MAX = 10;

	static final int LIST_MAX = 30;

	static final int NEED_TO_KNOW_MAX = 20;

	static final int AGE_MAX = 120;

	static final int PEOPLE_MAX = 500;

	static final int SEATS_MAX = 10000;

	static final int OPTIONS_MAX = 20;

	static final int OPTION_NAME_MAX = 80;

	static final int OPTION_DESCRIPTION_MAX = 160;

	static final int START_TIMES_MAX = 48;

	static final int PICKUP_NOTE_MAX = 200;

	static final int PICKUP_PLACES_MAX = 30;

	static final int PICKUP_RINGS_MAX = 10;

	static final int PICKUP_NAME_MAX = 80;

	static final BigDecimal PICKUP_RADIUS_MAX = new BigDecimal("300");

	static final int OPTION_PEOPLE_MAX = 999;

	static final List<String> PRIVACY = List.of("private", "shared", "both");

	static final List<String> WEEKDAYS = List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun");

	static final int WINDOWS_MAX = 6;

	/** byVehicle rows per option (batch 6). */
	static final int VEHICLE_ROWS_MAX = 10;

	/** bySeat price ranges per vehicle (batch 13). */
	static final int SEAT_RANGES_MAX = 10;

	/** A vehicle class capacity, and a row's maxPeople (batch 6). */
	public static final int VEHICLE_CAPACITY_MAX = 60;

	static final List<Integer> EVERY_MINUTES = List.of(15, 30, 45, 60);

	static final int TIMES_PER_DAY_MAX = 96;

	static final int AGE_MAX_OPTION = 99;

	static final int INFO_MAX_BYTES = 100 * 1024;

	/** additionalInfo sent with no content: cleared. */
	static final ProductRequest.AdditionalInfo CLEAR_INFO = new ProductRequest.AdditionalInfo(null, null);

	static final int STOPS_MAX = 25;

	static final int STOP_ACTIVITY_MAX = 1000;

	static final int STOP_MINUTES_MAX = 1440;

	static final List<String> ADMISSIONS = List.of("included", "free", "notIncluded");

	static final List<String> DIFFICULTIES = List.of("easy", "moderate", "challenging");

	/** Not answered yet (create without the block, and products from before V39). */
	public static final Accessibility NO_ACCESSIBILITY = new Accessibility(null, null, null, null,
			new NotSuitableFor(null, false, false, false), null);

	static final List<String> GUIDE_TYPES = List.of("driver", "local", "certified", "cookingInstructor");

	static final List<String> GUIDE_LANGUAGES = List.of("en", "fr", "es", "it", "ar", "other");

	static final int GUIDE_OTHER_LANGUAGE_MAX = 40;

	static final int DROPOFF_ADDRESS_MAX = 200;

	static final OptionGuide NO_GUIDE = new OptionGuide(false, null, List.of(), null, null, null);

	static final OptionDropoff NO_DROPOFF = new OptionDropoff("none", null, null);

	static final int EXTRAS_MAX = 20;

	static final int EXTRA_NAME_MAX = 80;

	static final BigDecimal PRICE_MAX = new BigDecimal("1000000");

	static final BigDecimal HUNDRED = new BigDecimal("100");

	static final List<String> DEPOSIT_TYPES = List.of("none", "fixed", "percent");

	/** Full payment only: what a product gets when payment is left out. */
	static final Payment NO_DEPOSIT = new Payment("none", null, true);

	static final Pickup NO_PICKUP = new Pickup(false, null);

	private static final Pattern HH_MM = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

	static final int FAQ_MAX = 20;

	static final int FAQ_QUESTION_MAX = 200;

	static final int FAQ_ANSWER_MAX = 2000;

	private ProductRules() {
	}

	/**
	 * @param category the reason the category can't be used (unknown, turned off), or null when
	 * it is fine
	 * @param active the value when the body leaves it out
	 * @throws ApiException 400 invalid_product with every reason
	 */
	static ProductRequest check(ProductRequest body, Function<UUID, String> category, boolean active) {
		return check(body, category, active, List.of());
	}

	/** @param more other reasons found before (e.g. the labels), given back with these */
	static ProductRequest check(ProductRequest body, Function<UUID, String> category, boolean active,
			List<String> more) {
		if (body == null) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		List<String> reasons = new ArrayList<>(more);
		String name = text(body.name(), "name", NAME_MIN, NAME_MAX, true, reasons);
		if (body.categoryId() == null) {
			reasons.add("categoryId: required");
		}
		else {
			String problem = category.apply(body.categoryId());
			if (problem != null) {
				reasons.add("categoryId: " + problem);
			}
		}
		String overview = text(body.overview(), "overview", 0, OVERVIEW_MAX, false, reasons);
		String description = text(body.description(), "description", 0, DESCRIPTION_MAX, false, reasons);
		List<String> highlights = items(body.highlights(), "highlights", HIGHLIGHTS_MAX, reasons);
		List<String> included = items(body.included(), "included", LIST_MAX, reasons);
		List<String> notIncluded = items(body.notIncluded(), "notIncluded", LIST_MAX, reasons);
		NeedToKnow needToKnow = needToKnow(body.needToKnow(), reasons);
		List<String> trustSignals = trustSignals(body.trustSignals(), reasons);
		List<PeopleType> peopleTypes = peopleTypes(body.peopleTypes(), reasons);
		List<String> enabled = peopleTypes.stream()
			.filter((type) -> Boolean.TRUE.equals(type.enabled()))
			.map(PeopleType::code)
			.toList();
		// Capacity per option (V33): an option without its own takes a copy of the product's.
		Capacity productCapacity = (body.capacity() != null) ? capacity(body.capacity(), reasons) : null;
		List<Option> options = options(body.options(), peopleTypes, productCapacity, reasons);
		Integer cancellation = body.freeCancellationHours();
		if (cancellation != null && !ProductCatalog.FREE_CANCELLATION_HOURS.contains(cancellation)) {
			reasons.add("freeCancellationHours: null (none), 24, 48 or 72");
		}
		Pickup pickup = pickup(body.pickup(), reasons);
		// The product-level capacity is passed through (no longer used); left out = the first option's.
		Capacity capacity = (productCapacity != null) ? productCapacity
				: options.stream().map(Option::capacity).filter(java.util.Objects::nonNull).findFirst().orElse(null);
		Payment payment = payment(body.payment(), reasons);
		List<Extra> extras = extras(body.extras(), enabled, reasons);
		options = optionPerks(options, extras);
		List<ProductRequest.Faq> faqs = faqs(body.faqs(), reasons);
		String slug = slug(body.slug(), reasons);
		// Left out: null here (the service keeps it on edit, or sets "not answered" on create).
		Accessibility accessibility = (body.accessibility() != null) ? accessibility(body.accessibility(), reasons)
				: null;
		ProductRequest.AdditionalInfo additionalInfo = additionalInfo(body.additionalInfo(), reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return new ProductRequest(name, body.categoryId(), overview, description, highlights, included,
				notIncluded, needToKnow, trustSignals, peopleTypes, options, cancellation, pickup, capacity, payment,
				extras, (body.active() != null) ? body.active() : active, faqs, slug, null, accessibility,
				additionalInfo, null);
	}

	/** Cleaned and checked (format, reserved); null or empty = null (made or kept by the service). */
	static String slug(String given, List<String> reasons) {
		if (given == null || given.isBlank()) {
			return null;
		}
		String slug = Slugs.normalize(given);
		if (!Slugs.isValid(slug)) {
			reasons.add("slug: invalid (a-z, 0-9 and single hyphens, " + Slugs.MIN + " to " + Slugs.MAX
					+ " characters)");
			return null;
		}
		if (Slugs.isReserved(slug)) {
			reasons.add("slug: reserved word");
			return null;
		}
		return slug;
	}

	/** At most 20; question 1-200 (one line), answer 1-2000 (line breaks kept). Null stays null. */
	static List<ProductRequest.Faq> faqs(List<ProductRequest.Faq> given, List<String> reasons) {
		if (given == null) {
			return null;
		}
		if (given.size() > FAQ_MAX) {
			reasons.add("faqs: at most " + FAQ_MAX + " questions");
			return List.of();
		}
		List<ProductRequest.Faq> clean = new ArrayList<>();
		for (int i = 0; i < given.size(); i++) {
			ProductRequest.Faq item = given.get(i);
			String question = (item != null && item.question() != null)
					? item.question().strip().replaceAll("\\s*[\\r\\n]+\\s*", " ") : "";
			String answer = (item != null && item.answer() != null) ? item.answer().replace("\r\n", "\n").strip()
					: "";
			if (question.isEmpty() || question.length() > FAQ_QUESTION_MAX) {
				reasons.add("faqs[" + i + "].question: required, 1 to " + FAQ_QUESTION_MAX + " characters");
			}
			if (answer.isEmpty() || answer.length() > FAQ_ANSWER_MAX) {
				reasons.add("faqs[" + i + "].answer: required, 1 to " + FAQ_ANSWER_MAX + " characters");
			}
			clean.add(new ProductRequest.Faq(question, answer));
		}
		return clean;
	}

	private static String text(String value, String field, int min, int max, boolean required, List<String> reasons) {
		String trimmed = (value != null) ? value.strip() : "";
		if (trimmed.isEmpty() && !required) {
			return null;
		}
		if (trimmed.length() < Math.max(min, 1) || trimmed.length() > max) {
			reasons.add(field + ": " + (required ? Math.max(min, 1) + " to " + max + " characters"
					: max + " characters at most"));
			return null;
		}
		return trimmed;
	}

	private static Integer duration(Integer value, String field, List<String> reasons) {
		if (value != null && (value < DURATION_MIN || value > DURATION_MAX)) {
			reasons.add(field + ": empty, or " + DURATION_MIN + " to " + DURATION_MAX + " minutes");
			return null;
		}
		return value;
	}

	private static List<String> items(List<String> values, String field, int maxItems, List<String> reasons) {
		List<String> clean = new ArrayList<>();
		if (values == null) {
			return clean;
		}
		if (values.size() > maxItems) {
			reasons.add(field + ": " + maxItems + " items at most");
			return clean;
		}
		Set<String> seen = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			String item = text(values.get(i), field + "[" + i + "]", 1, ITEM_MAX, true, reasons);
			if (item != null && !seen.add(item.toLowerCase(Locale.ROOT))) {
				reasons.add(field + "[" + i + "]: already in the list");
			}
			clean.add(item);
		}
		return clean;
	}

	private static NeedToKnow needToKnow(NeedToKnow value, List<String> reasons) {
		NeedToKnow v = (value != null) ? value : new NeedToKnow(null, null, null, null);
		return new NeedToKnow(items(v.whatToBring(), "needToKnow.whatToBring", NEED_TO_KNOW_MAX, reasons),
				items(v.notAllowed(), "needToKnow.notAllowed", NEED_TO_KNOW_MAX, reasons),
				items(v.accessibility(), "needToKnow.accessibility", NEED_TO_KNOW_MAX, reasons),
				items(v.additionalInfo(), "needToKnow.additionalInfo", NEED_TO_KNOW_MAX, reasons));
	}

	private static List<String> trustSignals(List<String> values, List<String> reasons) {
		Set<String> clean = new LinkedHashSet<>();
		if (values != null) {
			for (int i = 0; i < values.size(); i++) {
				String code = values.get(i);
				if (ProductCatalog.trustSignalIndex(code) < 0) {
					reasons.add("trustSignals[" + i + "]: unknown trust signal");
				}
				else if (!clean.add(code)) {
					reasons.add("trustSignals[" + i + "]: already in the list");
				}
			}
		}
		List<String> sorted = new ArrayList<>(clean);
		sorted.sort(Comparator.comparingInt(ProductCatalog::trustSignalIndex));
		return sorted;
	}

	/** Every known type, in display order; a type left out is off, with its default ages. */
	private static List<PeopleType> peopleTypes(List<PeopleType> values, List<String> reasons) {
		Map<String, PeopleType> given = new HashMap<>();
		if (values != null) {
			for (int i = 0; i < values.size(); i++) {
				PeopleType type = values.get(i);
				if (type == null || ProductCatalog.peopleType(type.code()).isEmpty()) {
					reasons.add("peopleTypes[" + i + "].code: unknown people type");
				}
				else if (given.putIfAbsent(type.code(), type) != null) {
					reasons.add("peopleTypes[" + i + "].code: only once");
				}
			}
		}
		List<PeopleType> clean = new ArrayList<>();
		boolean agesOk = true;
		for (PeopleTypeDef def : ProductCatalog.PEOPLE_TYPES) {
			PeopleType type = given.get(def.code());
			if (type == null) {
				clean.add(new PeopleType(def.code(), false, def.minAge(), def.maxAge(), 0, null));
				continue;
			}
			boolean on = Boolean.TRUE.equals(type.enabled());
			Integer minAge = (type.minAge() != null) ? type.minAge() : def.minAge();
			Integer maxAge = (type.maxAge() != null) ? type.maxAge() : def.maxAge();
			Integer minCount = (type.minCount() != null) ? type.minCount() : 0;
			Integer maxCount = type.maxCount();
			if (on) {
				String at = "peopleTypes[" + def.code() + "]";
				if (minAge < 0 || minAge > AGE_MAX) {
					reasons.add(at + ".minAge: 0 to " + AGE_MAX);
					agesOk = false;
				}
				if (maxAge < 0 || maxAge > AGE_MAX) {
					reasons.add(at + ".maxAge: 0 to " + AGE_MAX);
					agesOk = false;
				}
				else if (minAge <= AGE_MAX && maxAge < minAge) {
					reasons.add(at + ".maxAge: at least minAge");
					agesOk = false;
				}
				if (minCount < 0 || minCount > PEOPLE_MAX) {
					reasons.add(at + ".minCount: 0 to " + PEOPLE_MAX);
				}
				if (maxCount != null && (maxCount < 1 || maxCount > PEOPLE_MAX || maxCount < minCount)) {
					reasons.add(at + ".maxCount: empty (no limit), or at least minCount and 1, " + PEOPLE_MAX
							+ " at most");
				}
			}
			clean.add(new PeopleType(def.code(), on, minAge, maxAge, minCount, maxCount));
		}
		List<PeopleType> on = clean.stream().filter((type) -> type.enabled()).toList();
		if (on.isEmpty()) {
			reasons.add("peopleTypes: turn on at least one type");
		}
		else if (agesOk) {
			List<PeopleType> byAge = new ArrayList<>(on);
			byAge.sort(Comparator.comparing(PeopleType::minAge));
			for (int i = 1; i < byAge.size(); i++) {
				if (byAge.get(i).minAge() <= byAge.get(i - 1).maxAge()) {
					reasons.add("peopleTypes: the ages of " + label(byAge.get(i - 1).code()) + " and "
							+ label(byAge.get(i).code()) + " overlap");
				}
			}
		}
		return clean;
	}

	private static String label(String code) {
		return ProductCatalog.anyPeopleType(code).map(PeopleTypeDef::label).orElse(code);
	}

	private static List<Option> options(List<Option> values, List<PeopleType> productTypes, Capacity productCapacity,
			List<String> reasons) {
		List<Option> clean = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > OPTIONS_MAX) {
			reasons.add("options: 1 to " + OPTIONS_MAX + " options");
			return clean;
		}
		Set<String> names = new HashSet<>();
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			Option option = values.get(i);
			String at = "options[" + i + "]";
			if (option == null) {
				reasons.add(at + ": required");
				continue;
			}
			String name = text(option.name(), at + ".name", 1, OPTION_NAME_MAX, true, reasons);
			if (name != null && !names.add(name.toLowerCase(Locale.ROOT))) {
				reasons.add(at + ".name: already used");
			}
			UUID id = (option.id() != null) ? option.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			OptionPickup pickup = optionPickup(option.pickup(), at + ".pickup", reasons);
			ProductRequest.OptionSchedule schedule = schedule(option.schedule(), option.startTimes(), at, reasons);
			ProductRequest.OptionPeople people = people(option.people(), productTypes, at + ".people", reasons);
			Capacity capacity = optionCapacity(option.capacity(), productCapacity, at + ".capacity", reasons);
			Integer lastTicket = people.lastPricedTicket();
			Integer maxPeople = (capacity != null) ? capacity.maxPeople() : null;
			if (lastTicket != null && maxPeople != null && lastTicket > maxPeople) {
				reasons.add(at + ".people.priceRanges: the last range ends after the option's " + maxPeople
						+ " max people");
			}
			List<ProductRequest.Guide> guides = guides(option, id, at, reasons);
			ProductRequest.Guide defaultGuide = OptionDefaults.defaultGuide(guides);
			clean.add(new Option(id, name,
					text(option.description(), at + ".description", 0, OPTION_DESCRIPTION_MAX, false, reasons),
					duration(option.durationMinutes(), at + ".durationMinutes", reasons), startTimes(schedule),
					items(option.included(), at + ".included", LIST_MAX, reasons),
					items(option.notIncluded(), at + ".notIncluded", LIST_MAX, reasons),
					people.withVehicles() ? vehiclePrices(people)
							: (people.priceRanges() != null) ? rangePrices(people.priceRanges())
									: prices(option.prices(), at + ".prices", priceCodes(people), reasons),
					pickup, capacity,
					// The old single guide = the default guide (readers of before), else none.
					(defaultGuide != null) ? defaultGuide.view() : NO_GUIDE,
					dropoff(option.dropoff(), pickup, at + ".dropoff", reasons),
					privacy(option.privacy(), at + ".privacy", reasons),
					itinerary(option.itinerary(), at + ".itinerary", reasons), schedule, people, option.perkIds(),
					option.active(), safety(option.safety(), at + ".safety", reasons),
					tier(option.tier(), at + ".tier", reasons), ribbon(option.ribbon(), at + ".ribbon", reasons),
					ribbonColor(option.ribbonColor(), at + ".ribbonColor", reasons),
					ribbonFont(option.ribbonFont(), at + ".ribbonFont", reasons), guides,
					minNotice(option.minNoticeHours(), at + ".minNoticeHours", reasons),
					ribbonColor(option.ribbonTextColor(), at + ".ribbonTextColor", "#ffffff", reasons)));
		}
		return clean;
	}

	static final int MIN_NOTICE_MAX = 720;

	/** Owner, 2026-12-30: the option's own minimum notice, 0 to 720 hours; null = the Form settings one. */
	private static Integer minNotice(Integer value, String at, List<String> reasons) {
		if (value != null && (value < 0 || value > MIN_NOTICE_MAX)) {
			reasons.add(at + ": 0 to " + MIN_NOTICE_MAX);
			return null;
		}
		return value;
	}

	static final int GUIDES_MAX = 10;

	static final int GUIDE_NAME_MAX = 60;

	static final int GUIDE_EXTRA_MAX = 80;

	/**
	 * The option's guides (owner, 2026-12-30, design/multiple-guides): at most 10, in order, each checked as the one
	 * guide was, plus name (optional, 60) and extra (optional, 80). Left out: made from the old single {@code guide}
	 * (its fixed id). Several may be included.
	 */
	static List<ProductRequest.Guide> guides(Option option, UUID optionId, String at, List<String> reasons) {
		if (option.guides() == null) {
			OptionGuide old = guide(option.guide(), at + ".guide", reasons);
			return OptionDefaults.fromOldGuide(optionId, old);
		}
		List<ProductRequest.Guide> clean = new ArrayList<>();
		if (option.guides().size() > GUIDES_MAX) {
			reasons.add(at + ".guides: at most " + GUIDES_MAX);
			return clean;
		}
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < option.guides().size(); i++) {
			ProductRequest.Guide g = option.guides().get(i);
			String gat = at + ".guides[" + i + "]";
			if (g == null) {
				reasons.add(gat + ": required");
				continue;
			}
			UUID id = (g.id() != null) ? g.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(gat + ".id: used twice");
			}
			String name = text(g.name(), gat + ".name", 1, GUIDE_NAME_MAX, false, reasons);
			String extra = text(g.extra(), gat + ".extra", 1, GUIDE_EXTRA_MAX, false, reasons);
			OptionGuide checked = guide(new OptionGuide(true, g.type(), g.languages(), g.otherLanguage(), g.included(),
					g.price()), gat, reasons);
			clean.add(new ProductRequest.Guide(id, g.isActive(), name, checked.type(), checked.languages(),
					checked.otherLanguage(), checked.included(), checked.price(), extra));
		}
		return clean;
	}

	/**
	 * The perks of each option (batch 6): ids of the product's perks, in the order sent (owner, 2026-12-23: each
	 * option has its own add-on order). Left out = every perk in the product's order (options saved before batch 6,
	 * old clients); ids that are not a perk of the product are dropped (a perk removed from the product leaves every
	 * option), and an id sent twice is kept once.
	 */
	static List<Option> optionPerks(List<Option> options, List<Extra> extras) {
		List<UUID> all = extras.stream().map(Extra::id).toList();
		Set<UUID> known = new HashSet<>(all);
		return options.stream().map((option) -> {
			if (option.perkIds() == null) {
				return option.withPerkIds(all);
			}
			return option.withPerkIds(option.perkIds().stream().filter(known::contains).distinct().toList());
		}).toList();
	}

	/** byVehicle (batch 6): the prices are the rows, peopleType = the vehicle class id, cheapest first. */
	static List<OptionPrice> vehiclePrices(ProductRequest.OptionPeople people) {
		List<OptionPrice> prices = new ArrayList<>();
		for (ProductRequest.VehicleRow row : (people.vehicles() != null) ? people.vehicles()
				: List.<ProductRequest.VehicleRow>of()) {
			if (row.vehicleClassId() != null && row.price() != null) {
				prices.add(new OptionPrice(row.vehicleClassId().toString(), row.price(), null));
			}
		}
		prices.sort(Comparator.comparing(OptionPrice::price));
		return prices;
	}

	// ---------------------------------------------------------------- schedule (V41)

	/**
	 * The option's schedule. Left out: made from startTimes (every day, fixed), checked as before
	 * ("options[i].startTimes: ..."). Fixed times are sorted; repeating windows make the times.
	 */
	static ProductRequest.OptionSchedule schedule(ProductRequest.OptionSchedule value, List<String> startTimes,
			String at, List<String> reasons) {
		if (value == null) {
			return new ProductRequest.OptionSchedule(WEEKDAYS, "fixed", startTimes(startTimes, at + ".startTimes", reasons),
					List.of(), null);
		}
		String path = at + ".schedule";
		List<String> days = new ArrayList<>();
		if (value.weekdays() == null || value.weekdays().isEmpty()) {
			reasons.add(path + ".weekdays: 1 to 7 days");
		}
		else {
			for (String day : value.weekdays()) {
				if (day == null || !WEEKDAYS.contains(day)) {
					reasons.add(path + ".weekdays: each one of " + String.join(", ", WEEKDAYS));
					break;
				}
				if (!days.contains(day)) {
					days.add(day);
				}
			}
			days.sort(Comparator.comparingInt(WEEKDAYS::indexOf));
		}
		if ("fixed".equals(value.mode())) {
			return new ProductRequest.OptionSchedule(days, "fixed", startTimes(value.times(), path + ".times", reasons),
					List.of(), null);
		}
		// Owner, 2026-12-30 (option-times A): "No time" = a date only; the weekdays are the open days.
		if ("none".equals(value.mode())) {
			return new ProductRequest.OptionSchedule(days, "none", List.of(), List.of(), null);
		}
		boolean open = "open".equals(value.mode());
		if (!"repeating".equals(value.mode()) && !open) {
			reasons.add(path + ".mode: fixed, repeating, open or none");
			return new ProductRequest.OptionSchedule(days, "fixed", List.of(), List.of(), null);
		}
		List<ProductRequest.TimeWindow> windows = new ArrayList<>();
		if (value.windows() == null || value.windows().isEmpty() || value.windows().size() > WINDOWS_MAX) {
			reasons.add(path + ".windows: 1 to " + WINDOWS_MAX + " windows");
		}
		else {
			for (int i = 0; i < value.windows().size(); i++) {
				ProductRequest.TimeWindow window = value.windows().get(i);
				String w = path + ".windows[" + i + "]";
				String from = (window != null && window.from() != null) ? window.from().strip() : "";
				String to = (window != null && window.to() != null) ? window.to().strip() : "";
				if (!HH_MM.matcher(from).matches() || !HH_MM.matcher(to).matches()) {
					reasons.add(w + ": from and to \"HH:mm\"");
				}
				else if (from.equals(to)) {
					reasons.add(w + ": use two different times");
				}
				// Owner, 2026-12-30 (option-times B): a window may end the next day (18:00–03:00, 18:00–00:00), in
				// open and repeating mode; repeating starts after midnight belong to the evening's day.
				else {
					windows.add(new ProductRequest.TimeWindow(from, to));
				}
			}
			windows.sort(Comparator.comparing(ProductRequest.TimeWindow::from));
			if (overlap(windows)) {
				reasons.add(path + ".windows: they overlap");
			}
		}
		if (open) {
			// Open hours (batch 6): the windows only, no start times.
			return new ProductRequest.OptionSchedule(days, "open", List.of(), windows, null);
		}
		Integer every = value.everyMinutes();
		if (every == null || !EVERY_MINUTES.contains(every)) {
			reasons.add(path + ".everyMinutes: 15, 30, 45 or 60");
			every = null;
		}
		ProductRequest.OptionSchedule clean = new ProductRequest.OptionSchedule(days, "repeating", List.of(), windows,
				every);
		if (every != null && generated(clean).size() > TIMES_PER_DAY_MAX) {
			reasons.add(path + ": " + TIMES_PER_DAY_MAX + " start times a day at most");
		}
		return clean;
	}

	/**
	 * The start times a schedule makes: fixed = its times; repeating = from, from + every, ... up to to;
	 * open = none (the customer comes any time in a window).
	 */
	static List<String> generated(ProductRequest.OptionSchedule schedule) {
		if (schedule == null || "open".equals(schedule.mode()) || "none".equals(schedule.mode())) {
			return List.of();
		}
		if (!"repeating".equals(schedule.mode())) {
			return (schedule.times() != null) ? schedule.times() : List.of();
		}
		// In the order of the day: the starts after midnight (next day) come last.
		java.util.TreeMap<Integer, String> times = new java.util.TreeMap<>();
		if (schedule.everyMinutes() == null || schedule.windows() == null) {
			return List.of();
		}
		for (ProductRequest.TimeWindow window : schedule.windows()) {
			int[] span = span(window);
			for (int m = span[0]; m <= span[1] && times.size() <= TIMES_PER_DAY_MAX; m += schedule.everyMinutes()) {
				int clock = m % 1440;
				times.put(m, String.format("%02d:%02d", clock / 60, clock % 60));
			}
		}
		return List.copyOf(new java.util.LinkedHashSet<>(times.values()));
	}

	/**
	 * A repeating start on the NEXT calendar day: it falls after midnight inside a window that started the evening
	 * before (09:00–12:00 and 18:00–03:00: 01:00 = next day, 09:30 = same day). The window that holds it decides.
	 */
	public static boolean nextDay(ProductRequest.OptionSchedule schedule, String time) {
		if (schedule == null || !"repeating".equals(schedule.mode()) || schedule.windows() == null || time == null
				|| !HH_MM.matcher(time).matches()) {
			return false;
		}
		int t = minutes(time);
		for (ProductRequest.TimeWindow window : schedule.windows()) {
			int[] span = span(window);
			if (t >= span[0] && t <= span[1]) {
				return false;
			}
			if (t + 1440 >= span[0] && t + 1440 <= span[1]) {
				return true;
			}
		}
		return false;
	}

	private static List<String> startTimes(ProductRequest.OptionSchedule schedule) {
		return generated(schedule);
	}

	/**
	 * Windows that touch or overlap, around the clock: one that ends the next day (to before from) runs on past
	 * midnight, and the same windows come back every open day (18:00–03:00 overlaps 01:00–05:00 and 02:00–04:00).
	 */
	static boolean overlap(List<ProductRequest.TimeWindow> windows) {
		for (int i = 0; i < windows.size(); i++) {
			for (int j = i + 1; j < windows.size(); j++) {
				int[] a = span(windows.get(i));
				int[] b = span(windows.get(j));
				for (int shift = -1440; shift <= 1440; shift += 1440) {
					if (a[0] <= b[1] + shift && b[0] + shift <= a[1]) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** A window in minutes from its day's start; one that ends the next day ends after 1440. */
	static int[] span(ProductRequest.TimeWindow w) {
		int from = minutes(w.from());
		int to = minutes(w.to());
		return new int[] { from, (to <= from) ? to + 1440 : to };
	}

	private static int minutes(String hhmm) {
		return Integer.parseInt(hhmm.substring(0, 2)) * 60 + Integer.parseInt(hhmm.substring(3, 5));
	}

	// ---------------------------------------------------------------- people (V42)

	/**
	 * The option's people. Left out: byType with the product's enabled types (their ages). byType:
	 * 1 to 5 of adult, senior, youth, child, infant, adult required, ages 0..99, no overlap.
	 */
	static ProductRequest.OptionPeople people(ProductRequest.OptionPeople value, List<PeopleType> productTypes,
			String path, List<String> reasons) {
		if (value == null) {
			List<ProductRequest.OptionPeopleType> types = new ArrayList<>();
			for (PeopleType type : productTypes) {
				if (Boolean.TRUE.equals(type.enabled())) {
					PeopleTypeDef def = ProductCatalog.anyPeopleType(type.code()).orElse(null);
					types.add(new ProductRequest.OptionPeopleType(type.code(),
							(type.minAge() != null) ? type.minAge() : (def != null) ? def.minAge() : 0,
							(type.maxAge() != null) ? type.maxAge() : (def != null) ? def.maxAge() : 99));
				}
			}
			return new ProductRequest.OptionPeople("byType", types);
		}
		if ("travelers".equals(value.mode())) {
			// Batch 15: optional ticket ranges (the range of the total prices every ticket).
			List<ProductRequest.SeatRange> ranges = (value.priceRanges() == null || value.priceRanges().isEmpty())
					? null : seatRanges(value.priceRanges(), path + ".priceRanges", OPTION_PEOPLE_MAX, reasons);
			return new ProductRequest.OptionPeople("travelers", List.of(), List.of(), null, null, ranges);
		}
		if ("byVehicle".equals(value.mode())) {
			// Batch 13: whole vehicle only; the old per-seat charge is the bySeat mode now.
			if (ProductRequest.OptionPeople.SEAT.equals(value.vehicleCharge())) {
				reasons.add(path + ".vehicleCharge: SEAT is now the bySeat mode");
			}
			ProductRequest.OptionPeople rows = byVehicle(value.vehicles(), path, reasons);
			return new ProductRequest.OptionPeople("byVehicle", List.of(), rows.vehicles());
		}
		if ("bySeat".equals(value.mode())) {
			// Batch 18: one "By vehicle" with people ranges replaces it.
			reasons.add(path + ".mode: bySeat was removed (byVehicle with people ranges)");
			return new ProductRequest.OptionPeople("byVehicle", List.of(), List.of());
		}
		if (!"byType".equals(value.mode())) {
			reasons.add(path + ".mode: travelers, byType, byVehicle or bySeat");
			return new ProductRequest.OptionPeople("travelers", List.of());
		}
		List<ProductRequest.OptionPeopleType> types = new ArrayList<>();
		if (value.types() == null || value.types().isEmpty() || value.types().size() > ProductCatalog.OPTION_PEOPLE_TYPES.size()) {
			reasons.add(path + ".types: 1 to " + ProductCatalog.OPTION_PEOPLE_TYPES.size() + " types");
			return new ProductRequest.OptionPeople("byType", types);
		}
		Set<String> seen = new HashSet<>();
		for (int i = 0; i < value.types().size(); i++) {
			ProductRequest.OptionPeopleType type = value.types().get(i);
			String at = path + ".types[" + i + "]";
			PeopleTypeDef def = (type != null) ? ProductCatalog.optionPeopleType(type.code()).orElse(null) : null;
			if (def == null) {
				reasons.add(at + ".code: one of adult, senior, youth, child, infant");
				continue;
			}
			if (!seen.add(def.code())) {
				reasons.add(at + ".code: already in the list");
				continue;
			}
			int min = (type.minAge() != null) ? type.minAge() : def.minAge();
			int max = (type.maxAge() != null) ? type.maxAge() : def.maxAge();
			if (min < 0 || max > AGE_MAX_OPTION || min > max) {
				reasons.add(at + ": ages 0 to " + AGE_MAX_OPTION + ", minAge at most maxAge");
				continue;
			}
			types.add(new ProductRequest.OptionPeopleType(def.code(), min, max));
		}
		if (!seen.contains(ProductCatalog.ADULT)) {
			reasons.add(path + ".types: Adult is required");
		}
		types.sort(Comparator.comparingInt((ProductRequest.OptionPeopleType t) -> t.minAge()));
		for (int i = 1; i < types.size(); i++) {
			if (types.get(i).minAge() <= types.get(i - 1).maxAge()) {
				reasons.add(path + ".types: the ages of " + label(types.get(i - 1).code()) + " and "
						+ label(types.get(i).code()) + " overlap");
			}
		}
		types.sort(Comparator.comparingInt((ProductRequest.OptionPeopleType t) -> ProductCatalog.peopleIndex(t.code())));
		return new ProductRequest.OptionPeople("byType", types);
	}

	/**
	 * byVehicle rows (batch 6): 1 to 10, one per vehicle class, a price. maxPeople is not the option's
	 * (owner, 2026-12-14): it is always the class capacity, filled by ProductService (a sent value is ignored).
	 */
	static ProductRequest.OptionPeople byVehicle(List<ProductRequest.VehicleRow> values, String path,
			List<String> reasons) {
		List<ProductRequest.VehicleRow> rows = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > VEHICLE_ROWS_MAX) {
			reasons.add(path + ".vehicles: 1 to " + VEHICLE_ROWS_MAX + " vehicles");
			return new ProductRequest.OptionPeople("byVehicle", List.of(), rows);
		}
		Set<UUID> seen = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			ProductRequest.VehicleRow row = values.get(i);
			String at = path + ".vehicles[" + i + "]";
			if (row == null || row.vehicleClassId() == null) {
				reasons.add(at + ".vehicleClassId: required");
				continue;
			}
			if (!seen.add(row.vehicleClassId())) {
				reasons.add(at + ".vehicleClassId: already in the list");
				continue;
			}
			// Batch 18: people ranges, each a price for the whole vehicle. A row with only a price (before batch 18,
			// an older page) becomes one range 1..capacity (ProductService knows the capacity).
			if (row.priceRanges() != null && !row.priceRanges().isEmpty()) {
				List<ProductRequest.SeatRange> ranges = vehicleRanges(row.priceRanges(), at + ".priceRanges", reasons);
				BigDecimal cheapest = ranges.stream()
					.map(ProductRequest.SeatRange::price)
					.filter((p) -> p != null)
					.min(BigDecimal::compareTo)
					.orElse(null);
				rows.add(new ProductRequest.VehicleRow(row.vehicleClassId(), null, cheapest, null, ranges));
			}
			else {
				BigDecimal price = money(row.price(), at + ".price", reasons);
				if (price != null && price.signum() <= 0) {
					reasons.add(at + ".price: more than 0");
				}
				rows.add(new ProductRequest.VehicleRow(row.vehicleClassId(), null, price));
			}
		}
		return new ProductRequest.OptionPeople("byVehicle", List.of(), rows);
	}

	/**
	 * bySeat (batch 13): 1 to 10 vehicle cards, one per class, each with 1 to 10 seat ranges from seat 1, whole
	 * numbers, no gaps or overlaps (the last within the class capacity: checked by ProductService). The card's
	 * price = its cheapest seat price.
	 */
	static ProductRequest.OptionPeople bySeat(ProductRequest.OptionPeople value, String path, List<String> reasons) {
		// Batch 15: one rule only (left out = ALL_SEATS); "Step by step" was removed.
		String rule = value.seatRule();
		if (ProductRequest.OptionPeople.STEPPED.equals(rule)) {
			reasons.add(path + ".seatRule: STEPPED was removed (ALL_SEATS only)");
		}
		else if (rule != null && !ProductRequest.OptionPeople.ALL_SEATS.equals(rule)) {
			reasons.add(path + ".seatRule: ALL_SEATS");
		}
		rule = ProductRequest.OptionPeople.ALL_SEATS;
		List<ProductRequest.VehicleRow> values = value.vehicles();
		List<ProductRequest.VehicleRow> rows = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > VEHICLE_ROWS_MAX) {
			reasons.add(path + ".vehicles: 1 to " + VEHICLE_ROWS_MAX + " vehicles");
			return new ProductRequest.OptionPeople("bySeat", List.of(), rows, null, rule);
		}
		Set<UUID> seen = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			ProductRequest.VehicleRow row = values.get(i);
			String at = path + ".vehicles[" + i + "]";
			if (row == null || row.vehicleClassId() == null) {
				reasons.add(at + ".vehicleClassId: required");
				continue;
			}
			if (!seen.add(row.vehicleClassId())) {
				reasons.add(at + ".vehicleClassId: already in the list");
				continue;
			}
			List<ProductRequest.SeatRange> ranges = seatRanges(row.seatRanges(), at + ".seatRanges",
					VEHICLE_CAPACITY_MAX, reasons);
			BigDecimal cheapest = ranges.stream()
				.map(ProductRequest.SeatRange::price)
				.filter((p) -> p != null)
				.min(BigDecimal::compareTo)
				.orElse(null);
			rows.add(new ProductRequest.VehicleRow(row.vehicleClassId(), null, cheapest, ranges));
		}
		return new ProductRequest.OptionPeople("bySeat", List.of(), rows, null, rule);
	}

	/**
	 * The seat ranges of one bySeat card, or a travelers option's ticket ranges (batch 15): from 1, each next from =
	 * the previous to + 1, to at least from and at most max.
	 */
	static List<ProductRequest.SeatRange> seatRanges(List<ProductRequest.SeatRange> values, String path, int max,
			List<String> reasons) {
		List<ProductRequest.SeatRange> ranges = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > SEAT_RANGES_MAX) {
			reasons.add(path + ": 1 to " + SEAT_RANGES_MAX + " ranges");
			return ranges;
		}
		int expected = 1;
		for (int i = 0; i < values.size(); i++) {
			ProductRequest.SeatRange range = values.get(i);
			String at = path + "[" + i + "]";
			if (range == null) {
				reasons.add(at + ": required");
				return ranges;
			}
			if (range.from() == null || range.from() != expected) {
				reasons.add(at + ".from: must be " + expected + ((i == 0) ? "" : " (no gaps or overlaps)"));
				return ranges;
			}
			if (range.to() == null || range.to() < range.from() || range.to() > max) {
				reasons.add(at + ".to: at least from (" + range.from() + "), " + max + " at most");
				return ranges;
			}
			BigDecimal price = money(range.price(), at + ".price", reasons);
			BigDecimal old = null;
			if (range.oldPrice() != null) {
				old = money(range.oldPrice(), at + ".oldPrice", reasons);
				if (old != null && price != null && old.compareTo(price) <= 0) {
					reasons.add(at + ".oldPrice: old price must be higher than the price");
				}
			}
			ranges.add(new ProductRequest.SeatRange(range.from(), range.to(), price, old));
			expected = range.to() + 1;
		}
		return ranges;
	}

	/** travelers with ranges (batch 15): prices = the cheapest range ("from" prices, lists). */
	static List<OptionPrice> rangePrices(List<ProductRequest.SeatRange> ranges) {
		ProductRequest.SeatRange cheapest = ranges.stream()
			.filter((r) -> r.price() != null)
			.min(Comparator.comparing(ProductRequest.SeatRange::price))
			.orElse(null);
		return List.of(new OptionPrice(ProductCatalog.TRAVELER, (cheapest != null) ? cheapest.price() : null,
				(cheapest != null) ? cheapest.oldPrice() : null));
	}

	/**
	 * Batch 19: an option's safety items: each kind once, price 0 or more, maxQuantity 1..20 or null, in the order of
	 * position (then as sent), renumbered 0..n-1. Empty = none (null).
	 */
	static List<ProductRequest.SafetyItem> safety(List<ProductRequest.SafetyItem> values, String path,
			List<String> reasons) {
		if (values == null || values.isEmpty()) {
			return null;
		}
		List<ProductRequest.SafetyItem> items = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			ProductRequest.SafetyItem item = values.get(i);
			String at = path + "[" + i + "]";
			if (item == null || item.kind() == null || !SafetyKinds.NAMES.containsKey(item.kind())) {
				reasons.add(at + ".kind: " + String.join(" or ", SafetyKinds.kinds()));
				continue;
			}
			if (!seen.add(item.kind())) {
				reasons.add(at + ".kind: already in the list");
				continue;
			}
			BigDecimal price = item.price();
			if (price == null || price.signum() < 0 || price.stripTrailingZeros().scale() > 2) {
				reasons.add(at + ".price: 0 or more, 2 decimals at most");
				continue;
			}
			if (item.maxQuantity() != null
					&& (item.maxQuantity() < 1 || item.maxQuantity() > SafetyKinds.MAX_QUANTITY)) {
				reasons.add(at + ".maxQuantity: 1 to " + SafetyKinds.MAX_QUANTITY);
				continue;
			}
			items.add(new ProductRequest.SafetyItem(item.kind(), !Boolean.FALSE.equals(item.active()),
					price.setScale(2, java.math.RoundingMode.HALF_UP), item.maxQuantity(),
					(item.position() != null) ? item.position() : Integer.MAX_VALUE - values.size() + i));
		}
		List<ProductRequest.SafetyItem> sorted = new ArrayList<>(items);
		sorted.sort(Comparator.comparingInt(ProductRequest.SafetyItem::position));
		List<ProductRequest.SafetyItem> renumbered = new ArrayList<>();
		for (int i = 0; i < sorted.size(); i++) {
			ProductRequest.SafetyItem s = sorted.get(i);
			renumbered.add(new ProductRequest.SafetyItem(s.kind(), s.active(), s.price(), s.maxQuantity(), i));
		}
		return renumbered.isEmpty() ? null : renumbered;
	}

	/** Batch 18: at most this many people ranges per vehicle (a by-seat migration makes one per group size). */
	static final int VEHICLE_RANGES_MAX = 60;

	/**
	 * Batch 18: a vehicle's people ranges. from 1 or more (a smaller group: not offered), each next from = the
	 * previous to + 1, to at least from and at most 60, price more than 0, oldPrice higher than the price.
	 */
	static List<ProductRequest.SeatRange> vehicleRanges(List<ProductRequest.SeatRange> values, String path,
			List<String> reasons) {
		List<ProductRequest.SeatRange> ranges = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > VEHICLE_RANGES_MAX) {
			reasons.add(path + ": 1 to " + VEHICLE_RANGES_MAX + " ranges");
			return ranges;
		}
		Integer expected = null;
		for (int i = 0; i < values.size(); i++) {
			ProductRequest.SeatRange range = values.get(i);
			String at = path + "[" + i + "]";
			if (range == null) {
				reasons.add(at + ": required");
				return ranges;
			}
			if (range.from() == null || range.from() < 1) {
				reasons.add(at + ".from: 1 or more");
				return ranges;
			}
			if (expected != null && !range.from().equals(expected)) {
				reasons.add(at + ".from: must be " + expected + " (no gaps or overlaps)");
				return ranges;
			}
			if (range.to() == null || range.to() < range.from() || range.to() > VEHICLE_CAPACITY_MAX) {
				reasons.add(at + ".to: at least from (" + range.from() + "), " + VEHICLE_CAPACITY_MAX + " at most");
				return ranges;
			}
			BigDecimal price = money(range.price(), at + ".price", reasons);
			if (price != null && price.signum() <= 0) {
				reasons.add(at + ".price: more than 0");
			}
			BigDecimal old = null;
			if (range.oldPrice() != null) {
				old = money(range.oldPrice(), at + ".oldPrice", reasons);
				if (old != null && price != null && old.compareTo(price) <= 0) {
					reasons.add(at + ".oldPrice: old price must be higher than the price");
				}
			}
			ranges.add(new ProductRequest.SeatRange(range.from(), range.to(), price, old));
			expected = range.to() + 1;
		}
		return ranges;
	}

	/** The price codes an option needs: traveler, or one per type (byVehicle/bySeat: none, the rows are the prices). */
	static List<String> priceCodes(ProductRequest.OptionPeople people) {
		if (people.withVehicles()) {
			return List.of();
		}
		return "travelers".equals(people.mode()) ? List.of(ProductCatalog.TRAVELER)
				: people.types().stream().map(ProductRequest.OptionPeopleType::code).toList();
	}

	// ---------------------------------------------------------------- additional info (V43)

	/**
	 * Left out = null (kept on edit). content null or an empty document = clear (content null).
	 * Else cleaned with the reduced allow-list and the html made.
	 */
	static ProductRequest.AdditionalInfo additionalInfo(ProductRequest.AdditionalInfo value, List<String> reasons) {
		if (value == null) {
			return null;
		}
		if (value.content() == null || value.content().isNull()) {
			return CLEAR_INFO;
		}
		if (ma.atlaswings.backoffice.legal.LegalContent.bytes(value.content()) > INFO_MAX_BYTES) {
			reasons.add("additionalInfo.content: 100 KB at most");
			return CLEAR_INFO;
		}
		try {
			tools.jackson.databind.node.ObjectNode clean = ma.atlaswings.backoffice.legal.LegalContent
				.cleanInfo(value.content());
			if (clean.get("content").isEmpty()) {
				return CLEAR_INFO;
			}
			return new ProductRequest.AdditionalInfo(clean, ma.atlaswings.backoffice.legal.LegalContent.htmlInfo(clean));
		}
		catch (IllegalArgumentException ex) {
			reasons.add("additionalInfo." + ex.getMessage());
			return CLEAR_INFO;
		}
	}

	/** Design t6e: an option's optional tier. Owner, 2026-12-24: not required; left out, null or "" = no tier. */
	public static final List<String> TIERS = List.of("STARTER", "CLASSIC", "MOST_POPULAR", "PREMIUM", "ULTIMATE");

	static String tier(String value, String at, List<String> reasons) {
		if (value == null || value.isBlank()) {
			return null;
		}
		if (!TIERS.contains(value.strip())) {
			reasons.add(at + ": null or one of " + String.join(", ", TIERS));
			return null;
		}
		return value.strip();
	}

	static final int RIBBON_MAX = 24;

	/** Owner, 2026-12-25: the option card's ribbon; trimmed, empty = null, one line, 24 characters at most. */
	static String ribbon(String value, String at, List<String> reasons) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String clean = value.strip();
		if (clean.chars().anyMatch(Character::isISOControl)) {
			reasons.add(at + ": one line of plain text");
			return null;
		}
		if (clean.codePointCount(0, clean.length()) > RIBBON_MAX) {
			reasons.add(at + ": " + RIBBON_MAX + " characters at most");
			return null;
		}
		return clean;
	}

	/** Owner, 2026-12-30: null = today's ribbon colour, else "#rrggbb" (saved lower case); no contrast rule. */
	static String ribbonColor(String value, String at, List<String> reasons) {
		return ribbonColor(value, at, "#008768", reasons);
	}

	/** null = the default, else "#rrggbb" saved lower case (no contrast rule); the reason shows {@code example}. */
	static String ribbonColor(String value, String at, String example, List<String> reasons) {
		if (value == null) {
			return null;
		}
		String clean = value.strip();
		if (!clean.matches("#[0-9a-fA-F]{6}")) {
			reasons.add(at + ": a colour like " + example);
			return null;
		}
		return clean.toLowerCase(Locale.ROOT);
	}

	/** Owner, 2026-12-30: null = the form's font, else one of the form fonts. */
	static String ribbonFont(String value, String at, List<String> reasons) {
		if (value == null) {
			return null;
		}
		List<String> fonts = ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings.Appearance.FONTS;
		if (!fonts.contains(value.strip())) {
			reasons.add(at + ": one of " + String.join(", ", fonts));
			return null;
		}
		return value.strip();
	}

	static String privacy(String value, String at, List<String> reasons) {
		if (value == null || !PRIVACY.contains(value)) {
			reasons.add(at + ": private, shared or both");
			return null;
		}
		return value;
	}

	/**
	 * The option's stops (design/option-itinerary). The route is never taken from the body: the
	 * service makes it (null here).
	 */
	static OptionItinerary itinerary(OptionItinerary value, String at, List<String> reasons) {
		List<ItineraryStop> clean = new ArrayList<>();
		if (value == null || value.stops() == null) {
			return new OptionItinerary(clean, null);
		}
		if (value.stops().size() > STOPS_MAX) {
			reasons.add(at + ".stops: " + STOPS_MAX + " stops at most");
			return new OptionItinerary(clean, null);
		}
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < value.stops().size(); i++) {
			ItineraryStop stop = value.stops().get(i);
			String path = at + ".stops[" + i + "]";
			if (stop == null) {
				reasons.add(path + ": required");
				continue;
			}
			String name = oneLine(stop.name(), path + ".name", 1, PICKUP_NAME_MAX, true, reasons);
			point(stop.lat(), stop.lng(), path, reasons);
			String activity = text(stop.activity(), path + ".activity", 0, STOP_ACTIVITY_MAX, false, reasons);
			Integer minutes = stop.durationMinutes();
			if (minutes != null && (minutes < 0 || minutes > STOP_MINUTES_MAX)) {
				reasons.add(path + ".durationMinutes: 0 to " + STOP_MINUTES_MAX);
				minutes = null;
			}
			String admission = stop.admission();
			if (admission != null && !ADMISSIONS.contains(admission)) {
				reasons.add(path + ".admission: included, free, notIncluded or null");
				admission = null;
			}
			UUID id = (stop.id() != null) ? stop.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(path + ".id: already used");
			}
			clean.add(new ItineraryStop(id, name, stop.lat(), stop.lng(), activity, minutes, admission));
		}
		return new OptionItinerary(clean, null);
	}

	/** Accessibility and fitness (all optional; null = not answered). */
	static Accessibility accessibility(Accessibility value, List<String> reasons) {
		if (value == null) {
			return NO_ACCESSIBILITY;
		}
		Boolean surfaces = value.allSurfacesAccessible();
		if (surfaces != null && !Boolean.TRUE.equals(value.wheelchair())) {
			reasons.add("accessibility.allSurfacesAccessible: only when wheelchair accessible");
			surfaces = null;
		}
		NotSuitableFor not = (value.notSuitableFor() != null) ? value.notSuitableFor()
				: NO_ACCESSIBILITY.notSuitableFor();
		Integer babies = not.babiesUnderAge();
		if (babies != null && (babies < 0 || babies > 17)) {
			reasons.add("accessibility.notSuitableFor.babiesUnderAge: 0 to 17");
			babies = null;
		}
		String difficulty = value.difficulty();
		if (difficulty != null && !DIFFICULTIES.contains(difficulty)) {
			reasons.add("accessibility.difficulty: easy, moderate or challenging");
			difficulty = null;
		}
		return new Accessibility(value.wheelchair(), surfaces, value.stroller(), value.serviceAnimals(),
				new NotSuitableFor(babies, Boolean.TRUE.equals(not.backProblems()), Boolean.TRUE.equals(not.pregnant()),
						Boolean.TRUE.equals(not.heartProblems())),
				difficulty);
	}

	/** The option's capacity; left out = a copy of the product's (required when that is left out too). */
	static Capacity optionCapacity(Capacity value, Capacity productCapacity, String at, List<String> reasons) {
		if (value == null) {
			if (productCapacity == null) {
				reasons.add(at + ": required");
			}
			return productCapacity;
		}
		Integer min = number(value.minPeople(), at + ".minPeople", 1, OPTION_PEOPLE_MAX, reasons);
		Integer max = number(value.maxPeople(), at + ".maxPeople", 1, OPTION_PEOPLE_MAX, reasons);
		if (min != null && max != null && max < min) {
			reasons.add(at + ".maxPeople: at least minPeople");
		}
		// Update 3: null = unlimited seats per day.
		Integer seats = (value.seatsPerDay() == null) ? null
				: number(value.seatsPerDay(), at + ".seatsPerDay", 1, SEATS_MAX, reasons);
		if (min != null && seats != null && seats < min) {
			reasons.add(at + ".seatsPerDay: at least minPeople");
		}
		return new Capacity(min, max, seats);
	}

	/** The option's guide (V33). Not provided (or left out): no guide, the rest dropped. */
	static OptionGuide guide(OptionGuide value, String at, List<String> reasons) {
		if (value == null || !Boolean.TRUE.equals(value.provided())) {
			return NO_GUIDE;
		}
		if (value.type() == null || !GUIDE_TYPES.contains(value.type())) {
			reasons.add(at + ".type: one of " + String.join(", ", GUIDE_TYPES));
		}
		List<String> languages = new ArrayList<>();
		if (value.languages() == null || value.languages().isEmpty()) {
			reasons.add(at + ".languages: at least one");
		}
		else {
			for (String language : value.languages()) {
				if (language == null || !GUIDE_LANGUAGES.contains(language)) {
					reasons.add(at + ".languages: each one of " + String.join(", ", GUIDE_LANGUAGES));
					break;
				}
				if (!languages.contains(language)) {
					languages.add(language);
				}
			}
			languages.sort(Comparator.comparingInt(GUIDE_LANGUAGES::indexOf));
		}
		String other = null;
		if (languages.contains("other")) {
			other = text(value.otherLanguage(), at + ".otherLanguage", 1, GUIDE_OTHER_LANGUAGE_MAX, true, reasons);
		}
		BigDecimal price = null;
		if (value.included() == null) {
			reasons.add(at + ".included: true or false");
		}
		else if (!value.included()) {
			price = (value.price() != null) ? money(value.price(), at + ".price", reasons) : null;
			if (value.price() == null) {
				reasons.add(at + ".price: required when the guide is not included (0 or more)");
			}
		}
		return new OptionGuide(true, value.type(), languages, other, value.included(), price);
	}

	/** The option's drop-off (V33): none, samePickup (pickup must be on) or other (a pin or an address). */
	static OptionDropoff dropoff(OptionDropoff value, OptionPickup pickup, String at, List<String> reasons) {
		if (value == null || value.mode() == null || "none".equals(value.mode())) {
			return NO_DROPOFF;
		}
		if ("samePickup".equals(value.mode())) {
			if (!PickupZones.offered(pickup)) {
				reasons.add(at + ".mode: pickup is off");
			}
			return new OptionDropoff("samePickup", null, null);
		}
		if (PickupZones.RADIUS.equals(value.mode())) {
			// Batch 13: the same center and rings as a pickup radius.
			return new OptionDropoff(PickupZones.RADIUS, null, null, center(value.center(), at, reasons),
					rings(value.rings(), at + ".rings", reasons));
		}
		if (!"other".equals(value.mode())) {
			reasons.add(at + ".mode: none, samePickup, other or radius");
			return NO_DROPOFF;
		}
		boolean hasAddress = value.address() != null && !value.address().isBlank();
		if ((value.place() == null) == !hasAddress) {
			reasons.add(at + ": a map place or an address (one, not both)");
			return new OptionDropoff("other", null, null);
		}
		if (hasAddress) {
			return new OptionDropoff("other", null,
					oneLine(value.address(), at + ".address", 1, DROPOFF_ADDRESS_MAX, true, reasons));
		}
		String name = oneLine(value.place().name(), at + ".place.name", 1, PICKUP_NAME_MAX, true, reasons);
		point(value.place().lat(), value.place().lng(), at + ".place", reasons);
		return new OptionDropoff("other", new DropoffPlace(name, value.place().lat(), value.place().lng()), null);
	}

	/**
	 * The pickup zones of one option. Mode "none" (or left out): the places, center and rings
	 * are dropped. Ids are filled in for new places and rings.
	 */
	static OptionPickup optionPickup(OptionPickup value, String at, List<String> reasons) {
		if (value == null || value.mode() == null) {
			return PickupZones.NO_PICKUP;
		}
		String mode = value.mode().strip();
		String note = text(value.note(), at + ".note", 0, PICKUP_NOTE_MAX, false, reasons);
		if (PickupZones.NONE.equals(mode)) {
			return new OptionPickup(PickupZones.NONE, note, List.of(), null, List.of());
		}
		if (PickupZones.PLACES.equals(mode)) {
			return new OptionPickup(PickupZones.PLACES, note, places(value.places(), at + ".places", reasons), null,
					List.of());
		}
		if (PickupZones.RADIUS.equals(mode)) {
			return new OptionPickup(PickupZones.RADIUS, note, List.of(), center(value.center(), at, reasons),
					rings(value.rings(), at + ".rings", reasons));
		}
		reasons.add(at + ".mode: none, places or radius");
		return PickupZones.NO_PICKUP;
	}

	/** A radius center (pickup and drop-off): required, a valid point, label 0 to 80 characters. */
	private static PickupCenter center(PickupCenter value, String at, List<String> reasons) {
		if (value == null) {
			reasons.add(at + ".center: required");
			return null;
		}
		boolean ok = point(value.lat(), value.lng(), at + ".center", reasons);
		String label = oneLine(value.label(), at + ".center.label", 0, PICKUP_NAME_MAX, false, reasons);
		return ok ? new PickupCenter(value.lat(), value.lng(), label) : null;
	}

	private static List<PickupPlace> places(List<PickupPlace> values, String field, List<String> reasons) {
		List<PickupPlace> clean = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > PICKUP_PLACES_MAX) {
			reasons.add(field + ": 1 to " + PICKUP_PLACES_MAX + " places");
			return clean;
		}
		Set<String> names = new HashSet<>();
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			PickupPlace place = values.get(i);
			String at = field + "[" + i + "]";
			if (place == null) {
				reasons.add(at + ": required");
				continue;
			}
			String name = oneLine(place.name(), at + ".name", 1, PICKUP_NAME_MAX, true, reasons);
			if (name != null && !names.add(name.toLowerCase(Locale.ROOT))) {
				reasons.add(at + ".name: already used");
			}
			point(place.lat(), place.lng(), at, reasons);
			UUID id = (place.id() != null) ? place.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			clean.add(new PickupPlace(id, name, place.lat(), place.lng(), pickupPrice(place.price(), at, reasons)));
		}
		return clean;
	}

	private static List<PickupRing> rings(List<PickupRing> values, String field, List<String> reasons) {
		List<PickupRing> clean = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > PICKUP_RINGS_MAX) {
			reasons.add(field + ": 1 to " + PICKUP_RINGS_MAX + " rings");
			return clean;
		}
		Set<UUID> ids = new HashSet<>();
		BigDecimal previous = null;
		for (int i = 0; i < values.size(); i++) {
			PickupRing ring = values.get(i);
			String at = field + "[" + i + "]";
			if (ring == null) {
				reasons.add(at + ": required");
				continue;
			}
			BigDecimal km = ring.radiusKm();
			if (km == null || km.signum() <= 0 || km.compareTo(PICKUP_RADIUS_MAX) > 0
					|| km.stripTrailingZeros().scale() > 1) {
				reasons.add(at + ".radiusKm: more than 0 and 300 km at most, 1 decimal at most");
				km = null;
			}
			else {
				km = km.setScale(1, RoundingMode.UNNECESSARY);
				if (previous != null && km.compareTo(previous) <= 0) {
					reasons.add(at + ".radiusKm: must be bigger than the ring before");
				}
				previous = km;
			}
			UUID id = (ring.id() != null) ? ring.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			clean.add(new PickupRing(id, km, pickupPrice(ring.price(), at, reasons)));
		}
		return clean;
	}

	/** Latitude -90 to 90, longitude -180 to 180. */
	private static boolean point(Double lat, Double lng, String at, List<String> reasons) {
		boolean ok = true;
		if (lat == null || !Double.isFinite(lat) || lat < -90 || lat > 90) {
			reasons.add(at + ".lat: -90 to 90");
			ok = false;
		}
		if (lng == null || !Double.isFinite(lng) || lng < -180 || lng > 180) {
			reasons.add(at + ".lng: -180 to 180");
			ok = false;
		}
		return ok;
	}

	/** Null = free; else the same format as the option prices. */
	private static BigDecimal pickupPrice(BigDecimal value, String at, List<String> reasons) {
		return (value != null) ? money(value, at + ".price", reasons) : null;
	}

	/** {@link #text} on one line (no line breaks). */
	private static String oneLine(String value, String field, int min, int max, boolean required,
			List<String> reasons) {
		String clean = text(value, field, min, max, required, reasons);
		if (clean != null && (clean.contains("\n") || clean.contains("\r"))) {
			reasons.add(field + ": one line");
			return null;
		}
		return clean;
	}

	private static List<String> startTimes(List<String> values, String field, List<String> reasons) {
		List<String> clean = new ArrayList<>();
		if (values == null || values.isEmpty() || values.size() > START_TIMES_MAX) {
			reasons.add(field + ": 1 to " + START_TIMES_MAX + " times");
			return clean;
		}
		for (int i = 0; i < values.size(); i++) {
			String time = (values.get(i) != null) ? values.get(i).strip() : "";
			if (!HH_MM.matcher(time).matches()) {
				reasons.add(field + "[" + i + "]: \"HH:mm\", 00:00 to 23:59");
			}
			else if (clean.contains(time)) {
				reasons.add(field + "[" + i + "]: already in the list");
			}
			else {
				clean.add(time);
			}
		}
		clean.sort(null);
		return clean;
	}

	/** One price per enabled people type, in display order; the old price must be higher. */
	private static List<OptionPrice> prices(List<OptionPrice> values, String field, List<String> enabled,
			List<String> reasons) {
		List<OptionPrice> clean = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		if (values != null) {
			for (int i = 0; i < values.size(); i++) {
				OptionPrice price = values.get(i);
				String at = field + "[" + i + "]";
				if (price == null || !enabled.contains(price.peopleType())) {
					reasons.add(at + ".peopleType: not an enabled people type");
					continue;
				}
				if (!seen.add(price.peopleType())) {
					reasons.add(at + ".peopleType: only one price per people type");
					continue;
				}
				BigDecimal amount = money(price.price(), at + ".price", reasons);
				BigDecimal old = null;
				if (price.oldPrice() != null) {
					old = money(price.oldPrice(), at + ".oldPrice", reasons);
					if (old != null && amount != null && old.compareTo(amount) <= 0) {
						reasons.add(at + ".oldPrice: old price must be higher than the price");
					}
				}
				clean.add(new OptionPrice(price.peopleType(), amount, old));
			}
		}
		for (String code : enabled) {
			if (!seen.contains(code)) {
				reasons.add(field + ": a price for " + label(code) + " is required");
			}
		}
		clean.sort(Comparator.comparingInt((OptionPrice price) -> ProductCatalog.peopleIndex(price.peopleType())));
		return clean;
	}

	private static Pickup pickup(Pickup value, List<String> reasons) {
		if (value == null || !Boolean.TRUE.equals(value.available())) {
			return NO_PICKUP;
		}
		return new Pickup(true, text(value.note(), "pickup.note", 0, PICKUP_NOTE_MAX, false, reasons));
	}

	private static Capacity capacity(Capacity value, List<String> reasons) {
		if (value == null) {
			reasons.add("capacity: required");
			return null;
		}
		Integer min = number(value.minPeople(), "capacity.minPeople", 1, PEOPLE_MAX, reasons);
		Integer max = number(value.maxPeople(), "capacity.maxPeople", 1, PEOPLE_MAX, reasons);
		if (min != null && max != null && max < min) {
			reasons.add("capacity.maxPeople: at least minPeople");
		}
		Integer seats = (value.seatsPerDay() == null) ? null
				: number(value.seatsPerDay(), "capacity.seatsPerDay", 1, SEATS_MAX, reasons);
		if (min != null && seats != null && seats < min) {
			reasons.add("capacity.seatsPerDay: at least minPeople");
		}
		return new Capacity(min, max, seats);
	}

	private static Integer number(Integer value, String field, int min, int max, List<String> reasons) {
		if (value == null || value < min || value > max) {
			reasons.add(field + ": " + min + " to " + max);
			return null;
		}
		return value;
	}

	/** Batch 11: the product's rule, or "default" (the form settings' rule; also when left out). */
	private static Payment payment(Payment value, List<String> reasons) {
		return PaymentRules.check(value, "payment", true, reasons);
	}

	private static List<Extra> extras(List<Extra> values, List<String> enabled, List<String> reasons) {
		List<Extra> clean = new ArrayList<>();
		if (values == null) {
			return clean;
		}
		if (values.size() > EXTRAS_MAX) {
			reasons.add("extras: " + EXTRAS_MAX + " at most");
			return clean;
		}
		Set<String> names = new HashSet<>();
		Set<UUID> ids = new HashSet<>();
		for (int i = 0; i < values.size(); i++) {
			Extra extra = values.get(i);
			String at = "extras[" + i + "]";
			if (extra == null) {
				reasons.add(at + ": required");
				continue;
			}
			UUID id = (extra.id() != null) ? extra.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			// Perks (design/perks): type -> item (or a free name for "other") -> pricing -> price.
			ProductCatalog.PerkTypeDef type = ProductCatalog.perkType(extra.type()).orElse(null);
			String name = null;
			String item = null;
			if (type == null) {
				reasons.add(at + ".type: one of " + String.join(", ",
						ProductCatalog.PERK_TYPES.stream().map(ProductCatalog.PerkTypeDef::code).toList()));
			}
			else if (ProductCatalog.PERK_OTHER.equals(type.code())) {
				name = text(extra.name(), at + ".name", 1, EXTRA_NAME_MAX, true, reasons);
				if (name != null && !names.add("other:" + name.toLowerCase(Locale.ROOT))) {
					reasons.add(at + ".name: already in the list");
				}
			}
			else {
				ProductCatalog.PerkItemDef def = type.item(extra.item()).orElse(null);
				if (def == null) {
					reasons.add(at + ".item: one of " + String.join(", ",
							type.items().stream().map(ProductCatalog.PerkItemDef::code).toList()));
				}
				else {
					item = def.code();
					name = def.label();
					if (!names.add("item:" + item)) {
						reasons.add(at + ".item: already in the list");
					}
				}
			}
			String pricing = extra.pricing();
			if (pricing == null || !ProductCatalog.PERK_PRICINGS.contains(pricing)) {
				reasons.add(at + ".pricing: included, perPerson or perGroup");
			}
			// One price per person for every extra (V42: people types are per option now).
			if (extra.peopleTypePrices() != null && !extra.peopleTypePrices().isEmpty()) {
				reasons.add(at + ".peopleTypePrices: no longer used; give one price (per person or per group)");
			}
			// Included: free, no price.
			BigDecimal price = "included".equals(pricing) ? null : money(extra.price(), at + ".price", reasons);
			// Required (batch 12): only a paid add-on; an included one is part of the trip already, so false.
			boolean required = Boolean.TRUE.equals(extra.required()) && !"included".equals(pricing);
			clean.add(new Extra(id, name, (type != null) ? type.code() : extra.type(), item, pricing, price, null,
					required));
		}
		return clean;
	}

	private static List<PeopleTypePrice> typePrices(List<PeopleTypePrice> values, List<String> enabled, String at,
			List<String> reasons) {
		List<PeopleTypePrice> clean = new ArrayList<>();
		Set<String> seen = new HashSet<>();
		boolean ok = values != null;
		if (values != null) {
			for (int i = 0; i < values.size(); i++) {
				PeopleTypePrice price = values.get(i);
				if (price == null || !enabled.contains(price.peopleType()) || !seen.add(price.peopleType())) {
					ok = false;
					continue;
				}
				clean.add(new PeopleTypePrice(price.peopleType(),
						money(price.price(), at + ".peopleTypePrices[" + i + "].price", reasons)));
			}
		}
		if (!ok || !seen.equals(new HashSet<>(enabled))) {
			reasons.add(at + ".peopleTypePrices: one price for every enabled people type");
		}
		clean.sort(Comparator.comparingInt((PeopleTypePrice p) -> ProductCatalog.peopleTypeIndex(p.peopleType())));
		return clean;
	}

	/** 0 to 1,000,000 EUR, at most 2 decimals; saved with 2 decimals. */
	private static BigDecimal money(BigDecimal value, String field, List<String> reasons) {
		if (value == null || value.signum() < 0 || value.compareTo(PRICE_MAX) > 0
				|| value.stripTrailingZeros().scale() > 2) {
			reasons.add(field + ": 0 to 1000000 EUR, 2 decimals at most");
			return null;
		}
		return value.setScale(2, RoundingMode.UNNECESSARY);
	}

	static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_product", "The product is not valid", reasons);
	}

}
