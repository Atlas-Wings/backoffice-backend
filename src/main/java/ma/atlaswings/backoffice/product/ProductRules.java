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
import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.NeedToKnow;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleType;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleTypePrice;
import ma.atlaswings.backoffice.product.ProductRequest.Pickup;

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

	static final int EXTRAS_MAX = 20;

	static final int EXTRA_NAME_MAX = 60;

	static final BigDecimal PRICE_MAX = new BigDecimal("1000000");

	static final BigDecimal HUNDRED = new BigDecimal("100");

	static final List<String> DEPOSIT_TYPES = List.of("none", "fixed", "percent");

	static final List<String> EXTRA_TYPES = List.of("guide", "meal", "other");

	static final List<String> PRICINGS = List.of("perPerson", "perGroup");

	/** Full payment only: what a product gets when payment is left out. */
	static final Payment NO_DEPOSIT = new Payment("none", null, true);

	static final Pickup NO_PICKUP = new Pickup(false, null);

	private static final Pattern HH_MM = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

	private ProductRules() {
	}

	/**
	 * @param category the reason the category can't be used (unknown, turned off), or null when
	 * it is fine
	 * @param active the value when the body leaves it out
	 * @throws ApiException 400 invalid_product with every reason
	 */
	static ProductRequest check(ProductRequest body, Function<UUID, String> category, boolean active) {
		if (body == null) {
			throw invalid(List.of("body: must be a JSON object"));
		}
		List<String> reasons = new ArrayList<>();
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
		List<Option> options = options(body.options(), enabled, reasons);
		Integer cancellation = body.freeCancellationHours();
		if (cancellation != null && !ProductCatalog.FREE_CANCELLATION_HOURS.contains(cancellation)) {
			reasons.add("freeCancellationHours: null (none), 24, 48 or 72");
		}
		Pickup pickup = pickup(body.pickup(), reasons);
		Capacity capacity = capacity(body.capacity(), reasons);
		Payment payment = payment(body.payment(), reasons);
		List<Extra> extras = extras(body.extras(), enabled, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return new ProductRequest(name, body.categoryId(), overview, description, highlights, included,
				notIncluded, needToKnow, trustSignals, peopleTypes, options, cancellation, pickup, capacity, payment,
				extras, (body.active() != null) ? body.active() : active);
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
		return ProductCatalog.peopleType(code).map(PeopleTypeDef::label).orElse(code);
	}

	private static List<Option> options(List<Option> values, List<String> enabled, List<String> reasons) {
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
			clean.add(new Option(id, name,
					text(option.description(), at + ".description", 0, OPTION_DESCRIPTION_MAX, false, reasons),
					duration(option.durationMinutes(), at + ".durationMinutes", reasons),
					startTimes(option.startTimes(), at + ".startTimes", reasons),
					items(option.included(), at + ".included", LIST_MAX, reasons),
					items(option.notIncluded(), at + ".notIncluded", LIST_MAX, reasons),
					prices(option.prices(), at + ".prices", enabled, reasons)));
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
		clean.sort(Comparator.comparingInt((OptionPrice price) -> ProductCatalog.peopleTypeIndex(price.peopleType())));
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
		Integer seats = number(value.seatsPerDay(), "capacity.seatsPerDay", 1, SEATS_MAX, reasons);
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

	private static Payment payment(Payment value, List<String> reasons) {
		if (value == null) {
			return NO_DEPOSIT;
		}
		String type = value.depositType();
		if (type == null || !DEPOSIT_TYPES.contains(type)) {
			reasons.add("payment.depositType: one of none, fixed, percent");
			return NO_DEPOSIT;
		}
		boolean full = !Boolean.FALSE.equals(value.allowFullPayment());
		return switch (type) {
			case "fixed" -> {
				BigDecimal amount = money(value.depositValue(), "payment.depositValue", reasons);
				if (amount != null && amount.signum() == 0) {
					reasons.add("payment.depositValue: more than 0");
				}
				yield new Payment(type, amount, full);
			}
			case "percent" -> {
				BigDecimal percent = value.depositValue();
				if (percent == null || percent.compareTo(BigDecimal.ONE) < 0 || percent.compareTo(HUNDRED) > 0
						|| percent.stripTrailingZeros().scale() > 2) {
					reasons.add("payment.depositValue: 1 to 100 (%)");
					yield new Payment(type, null, full);
				}
				yield new Payment(type, percent.setScale(2, RoundingMode.UNNECESSARY), full);
			}
			default -> NO_DEPOSIT;
		};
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
			String name = text(extra.name(), at + ".name", 1, EXTRA_NAME_MAX, true, reasons);
			if (name != null && !names.add(name.toLowerCase(Locale.ROOT))) {
				reasons.add(at + ".name: already used");
			}
			UUID id = (extra.id() != null) ? extra.id() : UUID.randomUUID();
			if (!ids.add(id)) {
				reasons.add(at + ".id: already used");
			}
			String type = extra.type();
			if (type == null || !EXTRA_TYPES.contains(type)) {
				reasons.add(at + ".type: one of guide, meal, other");
			}
			String pricing = extra.pricing();
			if (pricing == null || !PRICINGS.contains(pricing)) {
				reasons.add(at + ".pricing: perPerson or perGroup");
			}
			else if ("guide".equals(type) && !"perGroup".equals(pricing)) {
				reasons.add(at + ".pricing: a guide is always perGroup");
			}
			boolean perType = "meal".equals(type) && "perPerson".equals(pricing);
			BigDecimal price = null;
			List<PeopleTypePrice> typePrices = null;
			if (perType) {
				if (extra.price() != null) {
					reasons.add(at + ".price: leave it out; a meal per person has peopleTypePrices");
				}
				typePrices = typePrices(extra.peopleTypePrices(), enabled, at, reasons);
			}
			else {
				if (extra.peopleTypePrices() != null && !extra.peopleTypePrices().isEmpty()) {
					reasons.add(at + ".peopleTypePrices: only for a meal per person");
				}
				price = money(extra.price(), at + ".price", reasons);
			}
			clean.add(new Extra(id, name, type, pricing, price, typePrices));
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
