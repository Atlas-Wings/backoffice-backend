package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The receipt email itself: content, escaping, money, and the preview files (target/receipt-previews, for the
 * screenshots: a travelers booking with pickup and an add-on, deposit paid). Made-up data.
 */
public class ReceiptEmailTests {

	public static ReceiptEmail.Receipt sample(boolean staff, String image) {
		return new ReceiptEmail.Receipt(staff ? "New booking AW-7KQ2M" : "Your booking is confirmed",
				staff ? "Paid online on the booking form." : "Thank you, Emma. Here is your booking.", "Atlas Wings",
				"https://atlaswings.ma", null, "Agafay desert sunset, camel ride & dinner", image, "AW-7KQ2M",
				LocalDate.of(2027, 1, 9), "Sunset with dinner", "16:00 · 4 h", "2 travelers",
				"Pickup: Riad Kniza, Derb l'Hotel, Marrakech", null, "Fri 8 Jan, 16:00",
				List.of(new ReceiptEmail.Line("Travelers × 2", "€45 each", new BigDecimal("90.00")),
						new ReceiptEmail.Line("Pickup", "up to 10 km", new BigDecimal("8.00")),
						new ReceiptEmail.Line("Quad bike, 30 min", null, new BigDecimal("40.00"))),
				new BigDecimal("138.00"), new BigDecimal("150.00"), new BigDecimal("41.40"), new BigDecimal("96.60"),
				"212650123456",
				staff ? new ReceiptEmail.Staff("Emma Laurent", "+33 6 12 34 56 78", "emma@example.com",
						"Booked on the website form", "https://app.atlaswings.ma/bookings?booking=0d8f3c2e") : null);
	}

	@Test
	void theReceiptHasTheFormsContentAndIsEscaped() throws Exception {
		String html = ReceiptEmail.html(sample(true, "https://book.atlaswings.ma/api/public/products/x/image?brand=b&v=1"));
		assertThat(html).contains("Agafay desert sunset, camel ride &amp; dinner", "SAT", ">9<", "JAN",
				"Travelers × 2", "€45 each", "up to 10 km", "€8", "Quad bike, 30 min", "€138", "<s ",
				"€150", "Paid online", "€41.40", "Left to pay on the day", "€96.60", "AW-7KQ2M",
				"Free cancellation", "until Fri 8 Jan, 16:00", "https://wa.me/212650123456", "Open in the back office",
				"Riad Kniza, Derb l&#39;Hotel", "max-width:560px", "color-scheme");
		assertThat(html).doesNotContain("<script");
		String text = ReceiptEmail.text(sample(false, null));
		assertThat(text).contains("Your booking is confirmed", "Saturday 9 January 2027", "Travelers × 2 (€45 each): €90",
				"Pickup (up to 10 km): €8", "Total: €138", "Paid online: €41.40",
				"Left to pay on the day (to your driver or guide): €96.60", "Booking reference: AW-7KQ2M",
				"Help on WhatsApp: https://wa.me/212650123456").doesNotContain("Customer:");
		assertThat(ReceiptEmail.money(new BigDecimal("90.00"))).isEqualTo("€90");
		assertThat(ReceiptEmail.money(new BigDecimal("41.4"))).isEqualTo("€41.40");
		assertThat(BookingEmails.plural(2, "child")).isEqualTo("children");
		assertThat(BookingEmails.plural(2, "traveler")).isEqualTo("travelers");
		assertThat(BookingEmails.plural(1, "adult")).isEqualTo("adult");
	}

	/** Writes the previews (customer and staff) for the screenshots; the photo is a local stand-in. */
	@Test
	void writePreviews() throws Exception {
		Path dir = Path.of("target", "receipt-previews");
		Files.createDirectories(dir);
		Files.writeString(dir.resolve("customer.html"), ReceiptEmail.html(sample(false, "photo.svg")),
				StandardCharsets.UTF_8);
		Files.writeString(dir.resolve("staff.html"), ReceiptEmail.html(sample(true, "photo.svg")), StandardCharsets.UTF_8);
		Files.writeString(dir.resolve("photo.svg"), """
				<svg xmlns="http://www.w3.org/2000/svg" width="1120" height="264" viewBox="0 0 1120 264">
				<defs><linearGradient id="s" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#f6b26b"/>
				<stop offset=".55" stop-color="#e98b4f"/><stop offset="1" stop-color="#b8643a"/></linearGradient></defs>
				<rect width="1120" height="264" fill="url(#s)"/><circle cx="820" cy="120" r="46" fill="#ffd9a0"/>
				<path d="M0 190 Q200 120 420 175 T820 160 T1120 175 V264 H0Z" fill="#c97a45"/>
				<path d="M0 225 Q260 170 560 215 T1120 205 V264 H0Z" fill="#9c5530"/></svg>""", StandardCharsets.UTF_8);
		assertThat(Files.size(dir.resolve("customer.html"))).isPositive();
	}

}
