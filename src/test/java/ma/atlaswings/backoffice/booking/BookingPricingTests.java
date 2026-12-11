package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.booking.BookingPricing.PeopleLine;
import ma.atlaswings.backoffice.product.ProductRequest.Extra;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleTypePrice;
import org.junit.jupiter.api.Test;

/** The price of a booking: day price, extras, deposit, seats; and the reference and WhatsApp link. */
class BookingPricingTests {

	private static final Option GROUP = new Option(UUID.randomUUID(), "Group", null, null, List.of("08:00"), null, null,
			List.of(new OptionPrice("adult", new BigDecimal("20"), null),
					new OptionPrice("child", new BigDecimal("10"), null),
					new OptionPrice("infant", new BigDecimal("0"), null)));

	@Test
	void peopleAreCountedAtTheDayPrice() {
		List<PeopleLine> lines = BookingPricing.people(GROUP, Map.of("child", 1, "adult", 2, "infant", 0),
				(price) -> price.multiply(new BigDecimal("1.2")));

		assertThat(lines).extracting(PeopleLine::code).containsExactly("adult", "child");
		assertThat(lines.get(0).basePrice()).isEqualByComparingTo("20");
		assertThat(lines.get(0).unitPrice()).isEqualByComparingTo("24");
		assertThat(lines.get(0).amount()).isEqualByComparingTo("48");
		assertThat(BookingPricing.total(lines, List.of())).isEqualByComparingTo("60");
	}

	@Test
	void extrasFollowTheirPricing() {
		List<PeopleLine> people = BookingPricing.people(GROUP, Map.of("adult", 2, "child", 1), (price) -> price);
		UUID guide = UUID.randomUUID();
		UUID quad = UUID.randomUUID();
		UUID meal = UUID.randomUUID();
		List<Extra> extras = List.of(new Extra(guide, "Guide", "other", "perGroup", new BigDecimal("30"), null),
				new Extra(quad, "Quad", "other", "perPerson", new BigDecimal("25"), null),
				new Extra(meal, "Lunch", "meal", "perPerson", null,
						List.of(new PeopleTypePrice("adult", new BigDecimal("12")),
								new PeopleTypePrice("child", new BigDecimal("6")))));

		List<BookingPricing.ExtraLine> lines = BookingPricing.extras(extras,
				List.of(new BookingInput.ExtraChoice(guide, 2), new BookingInput.ExtraChoice(quad, null),
						new BookingInput.ExtraChoice(meal, 1)),
				people);

		assertThat(lines).extracting(BookingPricing.ExtraLine::amount)
			.usingElementComparator(BigDecimal::compareTo)
			.containsExactly(new BigDecimal("60"), new BigDecimal("75"), new BigDecimal("30"));
	}

	@Test
	void theDepositFollowsTheProductRule() {
		BigDecimal total = new BigDecimal("150.00");

		assertThat(BookingPricing.depositDue(new Payment("percent", new BigDecimal("30"), true), total))
			.isEqualByComparingTo("45");
		assertThat(BookingPricing.depositDue(new Payment("fixed", new BigDecimal("50"), true), total))
			.isEqualByComparingTo("50");
		assertThat(BookingPricing.depositDue(new Payment("fixed", new BigDecimal("500"), true), total))
			.isEqualByComparingTo("150");
		assertThat(BookingPricing.depositDue(new Payment("none", null, true), total)).isEqualByComparingTo("150");
	}

	@Test
	void infantsTakeASeatOnlyWhenTheSettingsSaySo() {
		List<PeopleLine> people = BookingPricing.people(GROUP, Map.of("adult", 2, "infant", 1), (price) -> price);

		assertThat(BookingPricing.seats(people, false)).isEqualTo(2);
		assertThat(BookingPricing.seats(people, true)).isEqualTo(3);
	}

	@Test
	void whatsappLinksAreReadyToSend() {
		assertThat(BookingService.whatsappUrl("+212650123456", "Hello AW-7K3P9 & co"))
			.isEqualTo("https://wa.me/212650123456?text=Hello%20AW-7K3P9%20%26%20co");
		assertThat(BookingService.whatsappUrl(null, "x")).isNull();
	}

}
