package ma.atlaswings.backoffice.product;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionDropoff;
import ma.atlaswings.backoffice.product.ProductRequest.OptionGuide;

/** What an option has when a part is missing (stored before V33): no guide, no drop-off, the product's capacity. */
public final class OptionDefaults {

	private OptionDefaults() {
	}

	public static OptionGuide guide(OptionGuide guide) {
		return (guide == null || guide.provided() == null) ? ProductRules.NO_GUIDE : guide;
	}

	/**
	 * The option's guides (owner, 2026-12-30, design/multiple-guides). Stored before: made from the one guide, filled on
	 * read (no migration): name and extra null, active, and a fixed id made from the option id (the same on every read).
	 */
	public static List<ProductRequest.Guide> guides(Option option) {
		if (option == null) {
			return List.of();
		}
		List<ProductRequest.Guide> guides = (option.guides() != null) ? option.guides()
				: fromOldGuide(option.id(), option.guide());
		// Prices as saved: 2 decimals (a stored 30.00 may read back as 30.0).
		return guides.stream()
			.map((g) -> (g.price() == null || g.price().scale() == 2) ? g
					: new ProductRequest.Guide(g.id(), g.active(), g.name(), g.type(), g.languages(), g.otherLanguage(),
							g.included(), g.price().setScale(2, java.math.RoundingMode.HALF_UP), g.extra()))
			.toList();
	}

	/** One guide from the old single guide (provided), else none. */
	public static List<ProductRequest.Guide> fromOldGuide(UUID optionId, OptionGuide old) {
		OptionGuide g = guide(old);
		if (!Boolean.TRUE.equals(g.provided())) {
			return List.of();
		}
		return List.of(new ProductRequest.Guide(oldGuideId(optionId), true, null, g.type(),
				(g.languages() != null) ? g.languages() : List.of(), g.otherLanguage(), g.included(), g.price(), null));
	}

	/** The fixed id of a guide made from the old single guide. */
	public static UUID oldGuideId(UUID optionId) {
		return UUID.nameUUIDFromBytes(("option-guide:" + optionId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	/** The default guide: the first active included one, else the first active one, else the first; null = none. */
	public static ProductRequest.Guide defaultGuide(List<ProductRequest.Guide> guides) {
		ProductRequest.Guide active = defaultActiveGuide(guides);
		return (active != null) ? active : (guides.isEmpty() ? null : guides.get(0));
	}

	/** The first active included guide, else the first active one; null = no active guide. */
	public static ProductRequest.Guide defaultActiveGuide(List<ProductRequest.Guide> guides) {
		return guides.stream()
			.filter((g) -> g.isActive() && g.isIncluded())
			.findFirst()
			.orElse(guides.stream().filter(ProductRequest.Guide::isActive).findFirst().orElse(null));
	}

	/** The first active included guide; null = none (the guide is then optional). */
	public static ProductRequest.Guide includedGuide(List<ProductRequest.Guide> guides) {
		return guides.stream().filter((g) -> g.isActive() && g.isIncluded()).findFirst().orElse(null);
	}

	/** The old "guide" field of the back office: the default guide, provided = it is active. */
	public static OptionGuide guideView(Option option) {
		ProductRequest.Guide d = defaultGuide(guides(option));
		return (d != null) ? d.view() : ProductRules.NO_GUIDE;
	}

	/** The old "guide" field of the public form: the default active guide, else none. */
	public static OptionGuide publicGuideView(Option option) {
		ProductRequest.Guide d = defaultActiveGuide(guides(option));
		return (d != null) ? d.view() : ProductRules.NO_GUIDE;
	}

	public static OptionDropoff dropoff(OptionDropoff dropoff) {
		return (dropoff == null || dropoff.mode() == null) ? ProductRules.NO_DROPOFF : dropoff;
	}

	/** The option's schedule; null (before V41) = every day, its startTimes. */
	public static ProductRequest.OptionSchedule schedule(Option option) {
		if (option.schedule() != null) {
			return option.schedule();
		}
		return new ProductRequest.OptionSchedule(ProductRules.WEEKDAYS, "fixed",
				(option.startTimes() != null) ? option.startTimes() : java.util.List.of(), java.util.List.of(), null);
	}

	/** The perks this option offers (batch 6): its perkIds; null (stored before) = every product perk. */
	public static java.util.List<java.util.UUID> perkIds(ProductRequest product, Option option) {
		if (option != null && option.perkIds() != null) {
			return option.perkIds();
		}
		return (product.extras() != null) ? product.extras().stream().map(ProductRequest.Extra::id).toList()
				: java.util.List.of();
	}

	/** Open hours (batch 6): no start times, the customer comes any time in a window. */
	public static boolean open(Option option) {
		return option != null && option.schedule() != null && "open".equals(option.schedule().mode());
	}

	/** "No time" (owner, 2026-12-30): a date only, no windows, no start times. */
	public static boolean none(Option option) {
		return option != null && option.schedule() != null && "none".equals(option.schedule().mode());
	}

	/** A start of this option that is on the next calendar day (a repeating window past midnight). */
	public static boolean nextDay(Option option, String time) {
		return option != null && option.schedule() != null && ProductRules.nextDay(option.schedule(), time);
	}

	/** The real start: the trip date at the time, the next day for a start after midnight. */
	public static java.time.LocalDateTime start(java.time.LocalDate date, String time, boolean nextDay) {
		java.time.LocalDateTime at = date.atTime(java.time.LocalTime.parse(time));
		return nextDay ? at.plusDays(1) : at;
	}

	/** No start time is chosen: open hours or "No time". */
	public static boolean noStartTime(Option option) {
		return open(option) || none(option);
	}

	/**
	 * When the option's day ends for the notice rule: open = the end of the latest window (the next day when it
	 * passes midnight); none = the end of the day (midnight after it).
	 */
	public static java.time.LocalDateTime dayEnd(Option option, java.time.LocalDate date) {
		if (open(option) && option.schedule().windows() != null && !option.schedule().windows().isEmpty()) {
			int latest = 0;
			for (ProductRequest.TimeWindow w : option.schedule().windows()) {
				latest = Math.max(latest, ProductRules.span(w)[1]);
			}
			return date.atStartOfDay().plusMinutes(latest);
		}
		return date.plusDays(1).atStartOfDay();
	}

	/** byVehicle (batch 6) or bySeat (batch 13): the booking picks one of the option's vehicles. */
	public static boolean byVehicle(ProductRequest product, Option option) {
		return option != null && people(product, option).withVehicles();
	}

	/** bySeat (batch 13): seat price ranges per vehicle. */
	public static boolean bySeat(ProductRequest product, Option option) {
		return option != null && "bySeat".equals(people(product, option).mode());
	}

	/** The option runs on this day (its schedule's weekdays). */
	public static boolean runsOn(Option option, java.time.LocalDate date) {
		if (option == null || option.schedule() == null || option.schedule().weekdays() == null) {
			return true;
		}
		return option.schedule().weekdays().contains(ProductRules.WEEKDAYS.get(date.getDayOfWeek().getValue() - 1));
	}

	/** The option's people; null (before V42) = byType with the codes of its prices and the product's ages. */
	public static ProductRequest.OptionPeople people(ProductRequest product, Option option) {
		if (option.people() != null) {
			return option.people();
		}
		boolean traveler = option.prices().stream().anyMatch((p) -> ProductCatalog.TRAVELER.equals(p.peopleType()));
		if (traveler) {
			return new ProductRequest.OptionPeople("travelers", java.util.List.of());
		}
		java.util.List<ProductRequest.OptionPeopleType> types = new java.util.ArrayList<>();
		for (ProductRequest.OptionPrice price : option.prices()) {
			ProductRequest.PeopleType type = (product.peopleTypes() != null) ? product.peopleTypes()
				.stream()
				.filter((t) -> price.peopleType().equals(t.code()))
				.findFirst()
				.orElse(null) : null;
			ProductCatalog.PeopleTypeDef def = ProductCatalog.anyPeopleType(price.peopleType()).orElse(null);
			types.add(new ProductRequest.OptionPeopleType(price.peopleType(),
					(type != null && type.minAge() != null) ? type.minAge() : (def != null) ? def.minAge() : 0,
					(type != null && type.maxAge() != null) ? type.maxAge() : (def != null) ? def.maxAge() : 99));
		}
		return new ProductRequest.OptionPeople("byType", types);
	}

	/**
	 * Compatibility (old clients, the public booking site): on a travelers option, counts sent by
	 * people type codes (adult, child...) become one traveler count, their sum. A map that already
	 * has "traveler", or has an unknown code, is given back unchanged (the normal checks answer).
	 */
	public static <V> java.util.Map<String, V> travelersCompat(ProductRequest product, Option option,
			java.util.Map<String, V> counts, java.util.function.Function<Integer, V> wrap) {
		if (option == null || counts == null || counts.isEmpty() || counts.containsKey(ProductCatalog.TRAVELER)
				|| (!"travelers".equals(people(product, option).mode())
						&& !people(product, option).withVehicles())) {
			return counts;
		}
		int sum = 0;
		for (java.util.Map.Entry<String, V> entry : counts.entrySet()) {
			if (ProductCatalog.anyPeopleType(entry.getKey()).isEmpty()
					|| !(entry.getValue() instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())
					|| n.intValue() < 0) {
				return counts;
			}
			sum += n.intValue();
		}
		return java.util.Map.of(ProductCatalog.TRAVELER, wrap.apply(sum));
	}

	/** The people codes a booking of this option counts: traveler (also byVehicle), or its types. */
	public static java.util.List<String> peopleCodes(ProductRequest product, Option option) {
		if (byVehicle(product, option)) {
			return java.util.List.of(ProductCatalog.TRAVELER);
		}
		return ProductRules.priceCodes(people(product, option));
	}

	/** The product's accessibility; null = not answered at all. */
	public static ProductRequest.Accessibility accessibility(ProductRequest.Accessibility accessibility) {
		return (accessibility != null) ? accessibility : ProductRules.NO_ACCESSIBILITY;
	}

	/** The option's itinerary; null (stored before V40) = no stops. */
	public static ProductRequest.OptionItinerary itinerary(ProductRequest.OptionItinerary itinerary) {
		return (itinerary == null || itinerary.stops() == null)
				? new ProductRequest.OptionItinerary(java.util.List.of(), null) : itinerary;
	}

	/** The option's capacity, else the product's. */
	public static Capacity capacity(ProductRequest product, Option option) {
		return (option != null && option.capacity() != null) ? option.capacity() : product.capacity();
	}

	/** The option with this id, or null. */
	public static Option option(ProductRequest product, UUID optionId) {
		if (optionId == null) {
			return null;
		}
		return product.options().stream().filter((o) -> Objects.equals(o.id(), optionId)).findFirst().orElse(null);
	}

	/** The option's minimum notice in hours (owner, 2026-12-30): its own, else the Form settings one. */
	public static int minNoticeHours(Option option, int general) {
		return (option != null && option.minNoticeHours() != null) ? option.minNoticeHours() : general;
	}

	/** A guide the customer may add for a price (an active one, not included). */
	public static boolean guideForSale(Option option) {
		return guides(option).stream().anyMatch((g) -> g.isActive() && !g.isIncluded());
	}

}
