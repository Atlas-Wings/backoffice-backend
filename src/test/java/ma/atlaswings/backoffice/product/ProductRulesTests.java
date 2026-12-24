package ma.atlaswings.backoffice.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.ProductRequest.Capacity;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleType;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleTypePrice;
import ma.atlaswings.backoffice.product.ProductRequest.Pickup;
import ma.atlaswings.backoffice.storage.LocalImageStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The product rules (model v2) without the database, the full-day rule, prices and storage keys. */
class ProductRulesTests {

	private static final UUID CATEGORY = UUID.randomUUID();

	private static final List<PeopleType> ADULTS_AND_CHILDREN = List.of(new PeopleType("adult", true, 12, 99, 1, null),
			new PeopleType("child", true, 0, 11, null, 4));

	@Test
	void aCleanProductListsEveryTypeAndSortsTimes() {
		ProductRequest clean = check(product(ADULTS_AND_CHILDREN,
				List.of(option(" Group ", List.of(" 14:00", "08:00"), price("child", "5"), price("adult", "20")))));

		assertThat(clean.name()).isEqualTo("Ourika");
		assertThat(clean.peopleTypes()).extracting(PeopleType::code).containsExactly("adult", "child", "infant");
		assertThat(clean.peopleTypes().get(1).minCount()).isZero();
		assertThat(clean.peopleTypes().get(2)).isEqualTo(new PeopleType("infant", false, 0, 9, 0, null));
		Option option = clean.options().get(0);
		assertThat(option.id()).isNotNull();
		assertThat(option.name()).isEqualTo("Group");
		assertThat(option.startTimes()).containsExactly("08:00", "14:00");
		assertThat(option.prices()).extracting(OptionPrice::peopleType).containsExactly("adult", "child");
		assertThat(option.prices().get(0).price()).isEqualTo(new BigDecimal("20.00"));
		// Batch 11: left out = "use the default" (the form settings' rule).
		assertThat(clean.payment()).isEqualTo(PaymentRules.USE_DEFAULT);
		assertThat(clean.pickup()).isEqualTo(ProductRules.NO_PICKUP);
		assertThat(clean.needToKnow().whatToBring()).isEmpty();
		assertThat(clean.active()).isTrue();
	}

	@Test
	void theOldPriceMustBeHigher() {
		assertReasons(product(List.of(new PeopleType("adult", true, 18, 99, 1, null)),
				List.of(option("Group", List.of("09:00"), new OptionPrice("adult", new BigDecimal("20"),
						new BigDecimal("19.99"))))),
				"options[0].prices[0].oldPrice: old price must be higher than the price");
		ProductRequest ok = check(product(List.of(new PeopleType("adult", true, 18, 99, 1, null)),
				List.of(option("Group", List.of("09:00"),
						new OptionPrice("adult", BigDecimal.ZERO, new BigDecimal("5"))))));
		assertThat(ok.options().get(0).prices().get(0).oldPrice()).isEqualTo(new BigDecimal("5.00"));
	}

	@Test
	void priceFromAndDiscount() {
		ProductRequest product = check(product(ADULTS_AND_CHILDREN,
				List.of(option("Group", List.of("09:00"), price("adult", "20"), price("child", "5")),
						option("Private", List.of("09:00"), price("adult", "60"), price("child", "1")))));
		assertThat(ProductService.priceFrom(product)).isEqualTo(new BigDecimal("20.00"));
		assertThat(ProductService.priceFromOldPrice(product)).isNull();

		// The old price comes from the same option and people type as the "from" price.
		ProductRequest discounted = check(product(ADULTS_AND_CHILDREN,
				List.of(option("Group", List.of("09:00"), new OptionPrice("adult", new BigDecimal("30"),
						new BigDecimal("40")), new OptionPrice("child", new BigDecimal("5"), new BigDecimal("99"))),
						option("Private", List.of("09:00"), new OptionPrice("adult", new BigDecimal("25"),
								new BigDecimal("28")), price("child", "1")))));
		assertThat(ProductService.priceFrom(discounted)).isEqualTo(new BigDecimal("25.00"));
		assertThat(ProductService.priceFromOldPrice(discounted)).isEqualTo(new BigDecimal("28.00"));

		ProductRequest childrenOnly = check(product(List.of(new PeopleType("child", true, 0, 11, 1, null)),
				List.of(option("Kids", List.of("09:00"), price("child", "7")))));
		assertThat(ProductService.priceFrom(childrenOnly)).isEqualTo(new BigDecimal("7.00"));

		assertThat(ProductService.discountPercent(new BigDecimal("20"), new BigDecimal("24"))).isEqualTo(17);
		assertThat(ProductService.discountPercent(BigDecimal.ZERO, new BigDecimal("24"))).isEqualTo(100);
		assertThat(ProductService.discountPercent(new BigDecimal("20"), null)).isNull();
	}

	@Test
	void pickupAndCancellation() {
		ProductRequest base = product(ADULTS_AND_CHILDREN,
				List.of(option("Group", List.of("09:00"), price("adult", "20"), price("child", "5"))));
		ProductRequest withPickup = new ProductRequest(base.name(), CATEGORY, null, null, null, null, null, null,
				null, base.peopleTypes(), base.options(), 48, new Pickup(true, " At the lobby "), base.capacity(), null,
				null, null);
		ProductRequest clean = check(withPickup);
		assertThat(clean.pickup()).isEqualTo(new Pickup(true, "At the lobby"));
		assertThat(clean.freeCancellationHours()).isEqualTo(48);

		ProductRequest off = new ProductRequest(base.name(), CATEGORY, null, null, null, null, null, null, null,
				base.peopleTypes(), base.options(), null, new Pickup(false, "kept?"), base.capacity(), null, null,
				null);
		assertThat(check(off).pickup()).isEqualTo(ProductRules.NO_PICKUP);
	}

	@Test
	void paymentRules() {
		assertThat(check(withPayment(new Payment("fixed", new BigDecimal("200"), false))).payment())
			.isEqualTo(new Payment("fixed", new BigDecimal("200.00"), false));
		assertThat(check(withPayment(new Payment("percent", new BigDecimal("30"), null))).payment())
			.isEqualTo(new Payment("percent", new BigDecimal("30.00"), true));
		assertThat(check(withPayment(new Payment("none", new BigDecimal("5"), false))).payment())
			.isEqualTo(ProductRules.NO_DEPOSIT);
		assertReasons(withPayment(new Payment("fixed", BigDecimal.ZERO, true)), "payment.depositValue: more than 0");
		assertReasons(withPayment(new Payment("percent", new BigDecimal("101"), true)),
				"payment.depositValue: 1 to 100 (%)");
		assertReasons(withPayment(new Payment("half", null, true)), "payment.depositType: one of default, none, fixed, percent");
	}

	@Test
	void extraRules() {
		List<Option> options = List.of(option("Group", List.of("09:00"), price("adult", "20"), price("child", "5")));
		// V42: a meal per person has one price per person (no per-type prices).
		Extra mealPerPerson = new Extra(null, "Lunch", "food_drinks", "lunch", "perPerson", new BigDecimal("12.5"), null);
		Extra mealPerGroup = new Extra(null, "Dinner", "food_drinks", "dinner", "perGroup", new BigDecimal("50"), null);

		ProductRequest clean = check(withExtras(options, List.of(mealPerPerson, mealPerGroup)));
		assertThat(clean.extras().get(0).peopleTypePrices()).isNull();
		assertThat(clean.extras().get(0).price()).isEqualTo(new BigDecimal("12.50"));
		assertThat(clean.extras().get(1).price()).isEqualTo(new BigDecimal("50.00"));
		assertReasons(withExtras(options, List.of(new Extra(null, "Lunch", "food_drinks", "lunch", "perPerson", null,
				List.of(new PeopleTypePrice("adult", new BigDecimal("12")))))),
				"extras[0].peopleTypePrices: no longer used; give one price (per person or per group)",
				"extras[0].price: 0 to 1000000 EUR, 2 decimals at most");

		assertReasons(withExtras(options, List.of(new Extra(null, "Guide", "guide", "perPerson", BigDecimal.TEN, null))),
				"extras[0].type: one of food_drinks, accommodation, transport, experience, fees, other");
		assertReasons(withExtras(options,
				List.of(new Extra(null, "Quad", "other", "perGroup", new BigDecimal("1.005"), null))),
				"extras[0].price: 0 to 1000000 EUR, 2 decimals at most");
	}

	@Test
	void requestsPerMonthAreAlwaysTwelveNumbers() {
		assertThat(ProductService.months(new long[12])).hasSize(12).containsOnly(0L);
		assertThat(ProductService.months(new long[] { 3, 1 })).hasSize(12).startsWith(3L, 1L, 0L).endsWith(0L);
		long[] thirteen = new long[13];
		thirteen[11] = 7;
		thirteen[12] = 9;
		assertThat(ProductService.months(thirteen)).hasSize(12).endsWith(7L);
		assertThat(ProductService.months(null)).hasSize(12).containsOnly(0L);
	}

	@Test
	void aDayIsFullWhenTheSeatsAreTaken() {
		assertThat(ProductService.full(new ProductUsage.Taken(40, 29), 30)).isFalse();
		assertThat(ProductService.full(new ProductUsage.Taken(1, 30), 30)).isTrue();
		assertThat(ProductService.full(new ProductUsage.Taken(1, 20), 20)).isTrue();
	}

	@Test
	void aDayPriceChangeIsAppliedAndNeverGoesBelowZero() {
		ProductCalendarService.Change raise20 = new ProductCalendarService.Change("percent", new BigDecimal("20"));
		ProductCalendarService.Change lower20 = new ProductCalendarService.Change("percent", new BigDecimal("-20"));
		ProductCalendarService.Change minus5 = new ProductCalendarService.Change("amount", new BigDecimal("-5"));

		assertThat(raise20.apply(new BigDecimal("20"))).isEqualByComparingTo("24.00");
		assertThat(lower20.apply(new BigDecimal("20"))).isEqualByComparingTo("16.00");
		assertThat(raise20.apply(new BigDecimal("9.99"))).isEqualByComparingTo("11.99");
		assertThat(minus5.apply(new BigDecimal("20"))).isEqualByComparingTo("15.00");
		assertThat(minus5.apply(new BigDecimal("3"))).isEqualByComparingTo("0.00");
		assertThat(minus5.apply(null)).isNull();
		assertThat(lower20.response()).isEqualTo(new ProductCalendarService.PriceChange("lower", "percent",
				new BigDecimal("20.00")));
	}

	@Test
	void aDayPriceChangeIsChecked() {
		ProductRequest product = product(List.of(new PeopleType("adult", true, 18, 99, 1, null)),
				List.of(option("Group", List.of("09:00"), price("adult", "20")),
						option("Private", List.of("09:00"), price("adult", "60"))));

		assertThat(priceReasons(product, "lower", "amount", "20")).isEmpty();
		assertThat(priceReasons(product, "lower", "percent", "100")).isEmpty();
		assertThat(priceReasons(product, "raise", "percent", "1000")).isEmpty();
		assertThat(priceReasons(product, "lower", "amount", "20.01")).singleElement()
			.asString()
			.contains("can't go below 0 (the lowest price is 20 EUR)");
		assertThat(priceReasons(product, "lower", "percent", "101")).singleElement().asString().contains("below 0");
		assertThat(priceReasons(product, "raise", "percent", "1001")).singleElement().asString().contains("1000%");
		assertThat(priceReasons(product, "raise", "amount", "0")).containsExactly("price.value: more than 0");
		assertThat(priceReasons(product, "raise", "amount", "1.234")).containsExactly(
				"price.value: at most 2 decimals");
		assertThat(priceReasons(product, "up", "euro", "5")).containsExactly("price.direction: raise or lower",
				"price.type: percent or amount");
	}

	@Test
	void dayChangeDatesAreSortedWithoutRepeatsAndNotInThePast() {
		LocalDate today = LocalDate.of(2026, 12, 7);
		List<String> reasons = new ArrayList<>();

		assertThat(ProductCalendarService.dates(List.of("2026-12-19", "2026-12-07", "2026-12-19"), today, reasons))
			.containsExactly(today, LocalDate.of(2026, 12, 19));
		assertThat(reasons).isEmpty();
		ProductCalendarService.dates(List.of("2026-12-06", "12/19/2026", "2101-01-01"), today, reasons);
		assertThat(reasons).containsExactly("dates: 2026-12-06 is in the past",
				"dates: \"12/19/2026\" is not a date (YYYY-MM-DD)", "dates: 2101-01-01 is after 2100");
		reasons.clear();
		ProductCalendarService.dates(List.of(), today, reasons);
		ProductCalendarService.dates(java.util.Collections.nCopies(367, "2026-12-08"), today, reasons);
		assertThat(reasons).containsExactly("dates: at least one", "dates: at most 366");
	}

	@Test
	void storageKeysStayInsideTheFolder(@TempDir Path dir) {
		LocalImageStorage storage = new LocalImageStorage(dir.toString());
		storage.save("products/a/b.png", new byte[] { 1, 2 });

		assertThat(storage.read("products/a/b.png")).hasValueSatisfying((bytes) -> assertThat(bytes).hasSize(2));
		assertThat(storage.read("products/a/none.png")).isEmpty();
		storage.delete("products/a/b.png");
		storage.delete("products/a/b.png");
		assertThat(storage.read("products/a/b.png")).isEmpty();
		for (String bad : List.of("../x.png", "products/../../x", "/etc/passwd", "a\\b.png", "")) {
			assertThatThrownBy(() -> storage.read(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
		}
	}

	private static List<String> priceReasons(ProductRequest product, String direction, String type, String value) {
		List<String> reasons = new ArrayList<>();
		ProductCalendarService.priceChange(
				new ProductCalendarService.PriceChange(direction, type, new BigDecimal(value)), product, reasons);
		return reasons;
	}

	private static OptionPrice price(String type, String amount) {
		return new OptionPrice(type, new BigDecimal(amount), null);
	}

	private static Option option(String name, List<String> times, OptionPrice... prices) {
		return new Option(null, name, null, null, times, null, null, List.of(prices), null, null, null, null,
				"shared", null, null, null, null, true, null, "CLASSIC");
	}

	private static ProductRequest withPayment(Payment payment) {
		ProductRequest base = product(List.of(new PeopleType("adult", true, 18, 99, 1, null)),
				List.of(option("Group", List.of("09:00"), price("adult", "20"))));
		return new ProductRequest(base.name(), CATEGORY, null, null, null, null, null, null, null,
				base.peopleTypes(), base.options(), null, null, base.capacity(), payment, null, null);
	}

	private static ProductRequest withExtras(List<Option> options, List<Extra> extras) {
		return new ProductRequest(" Ourika ", CATEGORY, null, null, null, null, null, null, null,
				ADULTS_AND_CHILDREN, options, null, null, new Capacity(1, 8, 30), null, extras, null);
	}

	private static ProductRequest product(List<PeopleType> types, List<Option> options) {
		return new ProductRequest(" Ourika ", CATEGORY, null, null, null, null, null, null, null, types, options,
				null, null, new Capacity(1, 8, 30), null, null, null);
	}

	private static ProductRequest check(ProductRequest body) {
		return ProductRules.check(body, (id) -> null, true);
	}

	private static void assertReasons(ProductRequest body, String... reasons) {
		assertThatThrownBy(() -> check(body)).isInstanceOfSatisfying(ApiException.class, (ex) -> {
			assertThat(ex.getCode()).isEqualTo("invalid_product");
			assertThat(String.join("\n", ex.getReasons())).contains(reasons);
		});
	}

}
