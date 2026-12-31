package ma.atlaswings.backoffice.mail.templates;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import ma.atlaswings.backoffice.booking.ReceiptEmail;
import ma.atlaswings.backoffice.mail.AuthMails;
import ma.atlaswings.backoffice.payment.OnlinePaymentService;
import org.springframework.web.util.HtmlUtils;

/**
 * Batch 22 (design/batch-22/email-templates-contract.md): every email the backend sends, with its default (today's
 * email), its variables and sample data. A new email = one entry here.
 */
public final class EmailTemplateCatalog {

	private EmailTemplateCatalog() {
	}

	public record Variable(String name, String description, String sample) {
	}

	public record Block(String name, String description) {
	}

	/**
	 * @param audience customer, staff or user (a back office user)
	 * @param escape how values are escaped in the HTML: today's emails differ (the receipts keep accents as they are,
	 * the others use named entities); kept so a default renders exactly as today
	 */
	public record Definition(String key, String name, String audience, String trigger, String subject, String html,
			List<Variable> variables, List<Block> blocks, UnaryOperator<String> escape) {

		public Set<String> variableNames() {
			return this.variables.stream().map(Variable::name).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
		}

		public Set<String> blockNames() {
			return this.blocks.stream().map(Block::name).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
		}

		public Map<String, String> sampleValues() {
			Map<String, String> values = new LinkedHashMap<>();
			this.variables.forEach((v) -> values.put(v.name(), v.sample()));
			return values;
		}

	}

	static final UnaryOperator<String> RECEIPT_ESCAPE = (s) -> HtmlUtils.htmlEscape(s, "UTF-8");

	static final UnaryOperator<String> NAMED_ESCAPE = HtmlUtils::htmlEscape;

	private static final List<Block> RECEIPT_BLOCKS = List.of(
			new Block("block.brand", "The brand's logo (or its name), linked to its website"),
			new Block("block.intro", "The heading and the short line under it"),
			new Block("block.card", "The trip card: photo with the product name, date, option, time, flight, people, pickup, "
					+ "drop-off, free cancellation, the price lines (people, pickup, guide, add-ons, safety items, promo, "
					+ "agreed price), the total, paid and left to pay, the booking reference"),
			new Block("block.staff", "Staff email only: the customer's contact and the back office button"),
			new Block("block.help", "The WhatsApp help button and the brand name"));

	/** The "request received" heading and intro (owner, 2026-12-31: never says confirmed). */
	public static final String RECEIVED_HEADING = "We received your booking request";

	private static List<Variable> receiptVariables(boolean staff) {
		return receiptVariables(staff, false);
	}

	private static List<Variable> receiptVariables(boolean staff, boolean received) {
		List<Variable> list = new java.util.ArrayList<>(List.of(
				new Variable("email.heading", "The heading", staff ? "New booking AW-7KQ2M"
						: received ? RECEIVED_HEADING : "Your booking is confirmed"),
				new Variable("email.intro", "The line under the heading (also the inbox preview)",
						staff ? "Paid online on the booking form."
								: received ? "Thank you, Emma. We received your request and will confirm it soon."
										: "Thank you, Emma. Here is your booking."),
				new Variable("brand.name", "The brand", "Atlas Wings"),
				new Variable("brand.website", "The brand's website", "https://atlaswings.ma"),
				new Variable("customer.name", "The customer's full name", "Emma Laurent"),
				new Variable("customer.firstName", "The customer's first name", "Emma"),
				new Variable("customer.email", "The customer's email", "emma@example.com"),
				new Variable("customer.phone", "The customer's phone", "+33 6 12 34 56 78"),
				new Variable("booking.reference", "The booking reference", "AW-7KQ2M"),
				new Variable("booking.product", "The product", "Agafay desert sunset, camel ride & dinner"),
				new Variable("booking.option", "The option", "Sunset with dinner"),
				new Variable("booking.date", "The trip date", "Saturday 9 January 2027"),
				new Variable("booking.shortDate", "The trip date, short", "Sat 9 Jan"),
				new Variable("booking.time", "The start time and length", "16:00 · 4 h"),
				new Variable("booking.flight", "A transfer's flight number, e.g. \"AT 805\" (empty if none)", ""),
				new Variable("booking.people", "Who travels", "2 travelers"),
				new Variable("booking.pickup", "The pickup line (empty without pickup)",
						"Pickup: Riad Kniza, Derb l'Hotel, Marrakech"),
				new Variable("booking.dropoff", "The drop-off line (empty without drop-off)", ""),
				new Variable("booking.guide", "The local guide line, e.g. \"Local guide: English, French\" (empty without a guide)", ""),
				new Variable("booking.freeCancellationUntil", "Free cancellation until (empty if none)", "Fri 8 Jan, 16:00"),
				new Variable("price.total", "The total", "€138"),
				new Variable("price.paid", "Paid online (empty if nothing)", "€41.40"),
				new Variable("price.leftToPay", "Left to pay (empty if nothing)", "€96.60"),
				new Variable("help.whatsappUrl", "The WhatsApp help link (empty if none)", "https://wa.me/212650123456")));
		if (staff) {
			list.add(new Variable("backOffice.url", "The booking in the back office",
					"https://app.atlaswings.ma/bookings?booking=0d8f3c2e"));
		}
		return List.copyOf(list);
	}

	private static final String RESET_HTML = AuthMails.resetHtml("{{link.url}}", "{{link.expiresIn}}");

	public static final List<Definition> ALL = List.of(
			new Definition("booking_confirmed", "Booking receipt", "customer",
					"Staff confirm a new booking or add a confirmed one by hand, or an online payment is received (on the form or with a payment link)",
					"Your booking {{booking.reference}} is confirmed", ReceiptEmail.DEFAULT_TEMPLATE,
					receiptVariables(false), RECEIPT_BLOCKS, RECEIPT_ESCAPE),
			new Definition("booking_received", "Booking request received", "customer",
					"Staff add a booking by hand with the status New",
					"We received your booking request {{booking.reference}}", ReceiptEmail.DEFAULT_TEMPLATE,
					receiptVariables(false, true), RECEIPT_BLOCKS, RECEIPT_ESCAPE),
			new Definition("booking_new_staff", "New booking", "staff",
					"A booking request is sent on the form, a form booking is paid, or a transfer request is sent",
					"New booking {{booking.reference}}: {{booking.product}}, {{booking.shortDate}}",
					ReceiptEmail.DEFAULT_TEMPLATE, receiptVariables(true), RECEIPT_BLOCKS, RECEIPT_ESCAPE),
			new Definition("payment_link", "Payment link", "customer", "Staff send a payment link from a booking",
					"Payment link for your Atlas Wings booking {{booking.reference}}",
					OnlinePaymentService.paymentLinkHtml("{{customer.name}}", "{{payment.amount}}", "{{booking.reference}}",
							"{{booking.product}}", "{{payment.url}}", "{{payment.expiresAt}}"),
					List.of(new Variable("customer.name", "The customer's full name", "Emma Laurent"),
							new Variable("payment.amount", "The amount to pay (EUR)", "41.40"),
							new Variable("booking.reference", "The booking reference", "AW-7KQ2M"),
							new Variable("booking.product", "The product", "Agafay desert sunset"),
							new Variable("payment.url", "The payment page", "https://checkout.stripe.com/c/pay/cs_test_x"),
							new Variable("payment.expiresAt", "When the link stops working (UTC)", "2027-01-08T16:00:00Z")),
					List.of(), NAMED_ESCAPE),
			new Definition("late_payment_customer", "Late payment refunded", "customer",
					"A payment arrives after the time to pay ended and the spots were taken: refunded automatically",
					"We could not keep your booking {{booking.reference}}",
					"<p>" + HtmlUtils.htmlEscape(OnlinePaymentService.lateCustomerText("{{booking.reference}}"))
						.replace("\n\n", "</p><p>") + "</p>",
					List.of(new Variable("booking.reference", "The booking reference", "AW-7KQ2M")), List.of(),
					NAMED_ESCAPE),
			new Definition("late_payment_staff", "Late payment", "staff",
					"Same as the late payment refund; tells the staff whether the automatic refund worked",
					"Late payment {{refund.status}}: {{booking.reference}}",
					"<p>Booking {{booking.reference}} was paid after its time to pay ended and its seats were taken. "
							+ "{{refund.sentence}}</p>",
					List.of(new Variable("booking.reference", "The booking reference", "AW-7KQ2M"),
							new Variable("refund.status", "refunded, or to refund (the refund failed)", "refunded"),
							new Variable("refund.sentence", "What happened with the refund",
									OnlinePaymentService.lateRefundSentence(true))),
					List.of(), NAMED_ESCAPE),
			new Definition("password_reset", "Password reset", "user", "Someone asks to reset a back office password",
					"Reset your Atlas Wings password", RESET_HTML,
					List.of(new Variable("link.url", "The reset link", "https://app.atlaswings.ma/reset-password?token=x"),
							new Variable("link.expiresIn", "How long the link works", "1 hour")),
					List.of(), NAMED_ESCAPE),
			new Definition("user_invite", "Invitation", "user", "The owner invites someone (or sends the invite again)",
					"You're invited to the Atlas Wings back office",
					AuthMails.inviteHtml("{{user.name}}", "{{inviter.name}}", "{{link.url}}", "{{link.expiresIn}}"),
					List.of(new Variable("user.name", "The invited person", "Sara Alaoui"),
							new Variable("inviter.name", "Who invited them", "Hicham"),
							new Variable("link.url", "The link to choose a password",
									"https://app.atlaswings.ma/accept-invite?token=x"),
							new Variable("link.expiresIn", "How long the link works", "7 days")),
					List.of(), NAMED_ESCAPE),
			new Definition("login_email_changed", "Login email changed", "user",
					"The owner changes a user's login email (sent to the old and the new address)",
					"Your Atlas Wings login email changed",
					AuthMails.emailChangedHtml("{{user.name}}", "{{email.old}}", "{{email.new}}"),
					List.of(new Variable("user.name", "The user", "Sara Alaoui"),
							new Variable("email.old", "The old email", "sara@old.example"),
							new Variable("email.new", "The new email", "sara@new.example")),
					List.of(), NAMED_ESCAPE));

	public static Optional<Definition> find(String key) {
		return ALL.stream().filter((d) -> d.key().equals(key)).findFirst();
	}

	/** The sample receipt the previews use (made-up data). */
	/** The preview of "request received": the customer sample, its heading and intro saying it waits. */
	public static ReceiptEmail.Receipt sampleReceivedReceipt() {
		ReceiptEmail.Receipt r = sampleReceipt(false);
		return new ReceiptEmail.Receipt(RECEIVED_HEADING,
				"Thank you, Emma. We received your request and will confirm it soon.", r.brandName(), r.brandWebsite(),
				r.logoUrl(), r.productName(), r.imageUrl(), r.reference(), r.tripDate(), r.optionName(), r.timeText(),
				r.peopleText(), r.pickupText(), r.dropoffText(), r.freeUntil(), r.lines(), r.total(), r.oldTotal(),
				r.paid(), r.left(), r.helpWhatsapp(), r.staff(), r.guideText(), r.flightText(), r.statusText(),
				r.returnLeg());
	}

	public static ReceiptEmail.Receipt sampleReceipt(boolean staff) {
		return new ReceiptEmail.Receipt(staff ? "New booking AW-7KQ2M" : "Your booking is confirmed",
				staff ? "Paid online on the booking form." : "Thank you, Emma. Here is your booking.", "Atlas Wings",
				"https://atlaswings.ma", null, "Agafay desert sunset, camel ride & dinner", null, "AW-7KQ2M",
				LocalDate.of(2027, 1, 9), "Sunset with dinner", "16:00 · 4 h", "2 travelers",
				"Pickup: Riad Kniza, Derb l'Hotel, Marrakech", null, "Fri 8 Jan, 16:00",
				List.of(new ReceiptEmail.Line("Travelers × 2", "€45 each", new BigDecimal("90.00")),
						new ReceiptEmail.Line("Pickup", "up to 10 km", new BigDecimal("8.00")),
						new ReceiptEmail.Line("Quad bike, 30 min", null, new BigDecimal("40.00"))),
				new BigDecimal("138.00"), null, new BigDecimal("41.40"), new BigDecimal("96.60"), "212650123456",
				staff ? new ReceiptEmail.Staff("Emma Laurent", "+33 6 12 34 56 78", "emma@example.com",
						"Booked on the website form", "https://app.atlaswings.ma/bookings?booking=0d8f3c2e") : null);
	}

}
