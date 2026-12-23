package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;

import ma.atlaswings.backoffice.product.ProductCatalog;
import ma.atlaswings.backoffice.product.ProductCatalog.PeopleTypeDef;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleTypePrice;

/** The price of a booking (PRD-28..31, PRD-24): people at the day price, extras, deposit. EUR, 2 decimals. */
public final class BookingPricing {

	private BookingPricing() {
	}

	/**
	 * One line per people type with people, in the catalog order.
	 * @param dayPrice the product price → the price of the trip day
	 */
	static List<PeopleLine> people(Option option, Map<String, Integer> counts, UnaryOperator<BigDecimal> dayPrice) {
		List<PeopleLine> lines = new ArrayList<>();
		// The option's prices are its codes, in display order (traveler, or adult, senior, youth, child, infant).
		for (OptionPrice price : option.prices()) {
			String code = price.peopleType();
			int count = counts.getOrDefault(code, 0);
			if (count <= 0) {
				continue;
			}
			String label = ProductCatalog.anyPeopleType(code).map(PeopleTypeDef::label).orElse(code);
			BigDecimal listed = price.price();
			// Batch 15: travelers ranges: the range holding the ticket count prices every ticket.
			if (ProductCatalog.TRAVELER.equals(code) && option.people() != null) {
				ma.atlaswings.backoffice.product.ProductRequest.SeatRange range = option.people().priceRange(count);
				if (range != null) {
					listed = range.price();
				}
			}
			BigDecimal base = ((listed != null) ? listed : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
			BigDecimal unit = dayPrice.apply(base).setScale(2, RoundingMode.HALF_UP);
			lines.add(new PeopleLine(code, label, count, base, unit,
					unit.multiply(BigDecimal.valueOf(count)).setScale(2, RoundingMode.HALF_UP)));
		}
		return lines;
	}

	/**
	 * byVehicle (batch 6): one line at the day price, the whole vehicle. code "traveler", count = the people,
	 * "Travelers (Van)", the price counted once.
	 */
	static List<PeopleLine> vehicle(ma.atlaswings.backoffice.product.ProductRequest.VehicleRow row, String name,
			int people, UnaryOperator<BigDecimal> dayPrice) {
		// Batch 18: the price of the range holding the group (the whole vehicle).
		BigDecimal listed = row.priceFor(people);
		if (listed == null) {
			listed = row.price();
		}
		BigDecimal base = ((listed != null) ? listed : BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
		BigDecimal unit = dayPrice.apply(base).setScale(2, RoundingMode.HALF_UP);
		return List.of(new PeopleLine(ProductCatalog.TRAVELER, "Travelers (" + name + ")", people, base, unit, unit));
	}

	/**
	 * bySeat (batch 13): the seats of one vehicle card, code "traveler": the range holding the seat count prices
	 * every seat at its day price, one line "Seats (Van)" (batch 15: the only rule). Null when the card's ranges
	 * don't reach this many seats.
	 */
	static List<PeopleLine> bySeat(ma.atlaswings.backoffice.product.ProductRequest.VehicleRow row, String name,
			int seats, UnaryOperator<BigDecimal> dayPrice) {
		List<ma.atlaswings.backoffice.product.ProductRequest.SeatRange> ranges = (row.seatRanges() != null)
				? row.seatRanges() : List.of();
		Integer last = row.lastSeat();
		if (seats < 1 || last == null || seats > last) {
			return null;
		}
		List<PeopleLine> lines = new ArrayList<>();
		for (ma.atlaswings.backoffice.product.ProductRequest.SeatRange range : ranges) {
			if (seats >= range.from() && seats <= range.to()) {
				lines.add(seatLine("Seats (" + name + ")", seats, range.price(), dayPrice));
			}
		}
		return lines;
	}

	private static PeopleLine seatLine(String label, int count, BigDecimal price, UnaryOperator<BigDecimal> dayPrice) {
		BigDecimal base = money(price);
		BigDecimal unit = dayPrice.apply(base).setScale(2, RoundingMode.HALF_UP);
		return new PeopleLine(ProductCatalog.TRAVELER, label, count, base, unit,
				unit.multiply(BigDecimal.valueOf(count)).setScale(2, RoundingMode.HALF_UP));
	}

	/** bySeat: the seats' total at the product prices (to pick the cheapest card); null when it doesn't fit. */
	public static BigDecimal seatTotal(ma.atlaswings.backoffice.product.ProductRequest.VehicleRow row, int seats) {
		List<PeopleLine> lines = bySeat(row, "", seats, UnaryOperator.identity());
		return (lines == null) ? null
				: lines.stream().map(PeopleLine::amount).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
	}

	/**
	 * The chosen extras. Per group: price × quantity (a guide is always per group); per person:
	 * price × people; a meal per person: the price of each type × its people.
	 */
	static List<ExtraLine> extras(List<Extra> productExtras, List<BookingInput.ExtraChoice> chosen,
			List<PeopleLine> people) {
		int peopleCount = people.stream().mapToInt(PeopleLine::count).sum();
		List<ExtraLine> lines = new ArrayList<>();
		for (BookingInput.ExtraChoice choice : chosen) {
			Extra extra = productExtras.stream().filter((e) -> choice.id().equals(e.id())).findFirst().orElseThrow();
			int quantity = (choice.quantity() != null) ? choice.quantity() : 1;
			BigDecimal amount;
			if ("included".equals(extra.pricing())) {
				// Included perks never add to the price (design/perks).
				amount = BigDecimal.ZERO;
				quantity = 1;
			}
			else if ("perGroup".equals(extra.pricing())) {
				amount = money(extra.price()).multiply(BigDecimal.valueOf(quantity));
			}
			else if (extra.peopleTypePrices() != null && !extra.peopleTypePrices().isEmpty()) {
				amount = BigDecimal.ZERO;
				for (PeopleLine line : people) {
					BigDecimal price = extra.peopleTypePrices()
						.stream()
						.filter((p) -> line.code().equals(p.peopleType()))
						.map(PeopleTypePrice::price)
						.findFirst()
						.orElse(BigDecimal.ZERO);
					amount = amount.add(money(price).multiply(BigDecimal.valueOf(line.count())));
				}
				quantity = 1;
			}
			else {
				amount = money(extra.price()).multiply(BigDecimal.valueOf(peopleCount));
				quantity = 1;
			}
			lines.add(new ExtraLine(extra.id(), extra.name(), extra.type(), extra.pricing(), quantity,
					amount.setScale(2, RoundingMode.HALF_UP)));
		}
		return lines;
	}

	static BigDecimal total(List<PeopleLine> people, List<ExtraLine> extras) {
		BigDecimal total = BigDecimal.ZERO.setScale(2);
		for (PeopleLine line : people) {
			total = total.add(line.amount());
		}
		for (ExtraLine line : extras) {
			total = total.add(line.amount());
		}
		return total;
	}

	/** Fixed: that amount (at most the total). Percent: of the total. None: the total (full payment only). */
	static BigDecimal depositDue(Payment rule, BigDecimal total) {
		if (rule == null || rule.depositType() == null || "none".equals(rule.depositType())
				|| rule.depositValue() == null) {
			return total;
		}
		if ("fixed".equals(rule.depositType())) {
			return money(rule.depositValue()).min(total);
		}
		return total.multiply(rule.depositValue()).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP).min(total);
	}

	/** People counted in the seats: infants only when the form settings say so. */
	static int seats(List<PeopleLine> people, boolean infantsCount) {
		return people.stream()
			.filter((line) -> infantsCount
					|| !ProductCatalog.anyPeopleType(line.code()).map(PeopleTypeDef::infant).orElse(false))
			.mapToInt(PeopleLine::count)
			.sum();
	}

	private static BigDecimal money(BigDecimal value) {
		return (value != null) ? value.setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
	}

	/**
	 * @param basePrice the product price for this type
	 * @param unitPrice the price on the trip day (Module 5 rule, then the day override)
	 */
	public record PeopleLine(String code, String label, int count, BigDecimal basePrice, BigDecimal unitPrice,
			BigDecimal amount) {
	}

	public record ExtraLine(UUID id, String name, String type, String pricing, int quantity, BigDecimal amount) {
	}

	/** Batch 19: a safety item on the booking: quantity × unitPrice (no day price change, like add-ons). */
	public record SafetyLine(String kind, String name, int quantity, BigDecimal unitPrice, BigDecimal amount) {
	}

	/** The safety items chosen, priced from the option (the caller checked them). */
	static List<SafetyLine> safety(Option option, List<BookingInput.SafetyChoice> chosen) {
		List<SafetyLine> lines = new ArrayList<>();
		if (option == null || chosen == null) {
			return lines;
		}
		for (BookingInput.SafetyChoice choice : chosen) {
			ma.atlaswings.backoffice.product.ProductRequest.SafetyItem item = option.activeSafety()
				.stream()
				.filter((s) -> s.kind().equals(choice.kind()))
				.findFirst()
				.orElse(null);
			if (item == null || choice.quantity() == null || choice.quantity() < 1) {
				continue;
			}
			BigDecimal unit = money(item.price());
			lines.add(new SafetyLine(item.kind(), ma.atlaswings.backoffice.product.SafetyKinds.name(item.kind()),
					choice.quantity(), unit, unit.multiply(BigDecimal.valueOf(choice.quantity())).setScale(2,
							RoundingMode.HALF_UP)));
		}
		return lines;
	}

}
