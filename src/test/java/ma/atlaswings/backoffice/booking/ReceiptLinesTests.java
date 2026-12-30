package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/**
 * The receipt lines of batches 17-20 and V70 (no database): safety items, promo, a price agreed with the client, and
 * pickup "decide later", in the staff and the customer email. Made-up data.
 */
class ReceiptLinesTests {

	private static final BigDecimal NONE = null;

	@Test
	void safetyPromoAndAgreedPriceHaveTheirOwnLines() {
		// 2 x 20 + child seats 2 x 5 = 50, promo -10% = 45 computed, agreed 40.
		BookingResponse.Price price = price(new BigDecimal("40.00"), promo(), new BigDecimal("45.00"),
				new BigDecimal("40.00"));
		BookingResponse.Booking b = booking(price, false);
		List<ReceiptEmail.Line> lines = BookingEmails.lines(b);
		assertThat(lines).extracting(ReceiptEmail.Line::label)
			.containsExactly("Travelers × 2", "Child seat × 2", "Promo SUMMER −10%", "Price agreed with you");
		assertThat(lines.get(1).amount()).isEqualByComparingTo("10");
		assertThat(lines.get(2).amount()).isEqualByComparingTo("-5");
		assertThat(lines.get(3).amount()).isEqualByComparingTo("-5");
		// An agreed price strikes nothing.
		assertThat(BookingEmails.oldTotal(price)).isNull();

		String html = ReceiptEmail.html(receipt(b, lines, price, false));
		assertThat(html).contains("Child seat × 2", "€10", "Promo SUMMER −10%", "Price agreed with you", "−€5", "€40");
		String text = ReceiptEmail.text(receipt(b, lines, price, true));
		assertThat(text).contains("Child seat × 2: €10", "Promo SUMMER −10%: −€5", "Price agreed with you: −€5",
				"Total: €40");
	}

	@Test
	void aPromoAloneStrikesTheTotalBeforeIt() {
		BookingResponse.Price price = price(new BigDecimal("45.00"), promo(), null, null);
		assertThat(BookingEmails.lines(booking(price, false))).extracting(ReceiptEmail.Line::label)
			.doesNotContain("Price agreed with you");
		assertThat(BookingEmails.oldTotal(price)).isEqualByComparingTo("50");
	}

	@Test
	void pickupLaterIsWordedForStaffAndCustomer() {
		BookingResponse.Booking b = booking(price(new BigDecimal("50.00"), null, null, null), true);
		String staff = BookingEmails.pickupText(b, true);
		String customer = BookingEmails.pickupText(b, false);
		assertThat(staff).isEqualTo("Pickup: the client will decide later — contact them on WhatsApp");
		assertThat(customer).isEqualTo("Pickup: you'll send us your pickup place at least 24 h before");
		assertThat(ReceiptEmail.html(receipt(b, BookingEmails.lines(b), b.price(), true))).contains(
				"the client will decide later — contact them on WhatsApp");
		assertThat(ReceiptEmail.text(receipt(b, BookingEmails.lines(b), b.price(), false)))
			.contains("you'll send us your pickup place at least 24 h before");
		// Not chosen: the usual line (no pickup here = none).
		assertThat(BookingEmails.pickupText(booking(b.price(), false), true)).isNull();
	}

	private static PromoCopy promo() {
		return new PromoCopy(UUID.randomUUID(), "SUMMER", "percent", new BigDecimal("10"), new BigDecimal("5.00"),
				new BigDecimal("50.00"));
	}

	private static BookingResponse.Price price(BigDecimal total, PromoCopy promo, BigDecimal computed,
			BigDecimal custom) {
		return new BookingResponse.Price(
				List.of(new BookingPricing.PeopleLine("traveler", "Traveler", 2, new BigDecimal("20.00"),
						new BigDecimal("20.00"), new BigDecimal("40.00"))),
				List.of(), total, total, BigDecimal.ZERO, total, null, NONE, NONE, NONE, promo,
				(promo != null) ? promo.totalBeforePromo() : total,
				List.of(new BookingPricing.SafetyLine("child_seat", "Child seat", 2, new BigDecimal("5.00"),
						new BigDecimal("10.00"))),
				(computed != null) ? computed : total, custom, null, null, null);
	}

	private static BookingResponse.Booking booking(BookingResponse.Price price, boolean pickupLater) {
		return new BookingResponse.Booking(UUID.randomUUID(), "AW-7KQ2M", null, null, UUID.randomUUID(), "Morning",
				LocalDate.of(2027, 1, 9), "09:00", 2, List.of(), 2, null, null, null, null, "Emma Laurent",
				"+33612345678", null, price, price.total(), "EUR", "NEW", "UNPAID", false, "FORM", null, null, null,
				null, null, null, null, false, false, null, false, null, null, "", List.of(), null, List.of(), null,
				null, null, "shared", null, List.of(), null, null, pickupLater, null, false, null, null);
	}

	private static ReceiptEmail.Receipt receipt(BookingResponse.Booking b, List<ReceiptEmail.Line> lines,
			BookingResponse.Price price, boolean staff) {
		return new ReceiptEmail.Receipt(staff ? "New booking AW-7KQ2M" : "Your booking", "Intro.", "Atlas Wings",
				"https://atlaswings.ma", null, "Family tour", null, b.reference(), b.tripDate(), b.optionName(),
				"09:00", "2 travelers", BookingEmails.pickupText(b, staff), null, null, lines, price.total(),
				BookingEmails.oldTotal(price), price.amountPaid(), price.leftToPay(), null,
				staff ? new ReceiptEmail.Staff("Emma Laurent", "+33 6 12 34 56 78", null, null, null) : null);
	}

}
