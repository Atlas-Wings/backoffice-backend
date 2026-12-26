package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

import tools.jackson.databind.JsonNode;

/**
 * The editable content of a billing document (design/billing-edit/contract.md 2) and its totals. A document that was
 * never edited reads as {@link #initial}: the snapshot's lines as the PDF printed them, its currency, and the issuer's
 * TVA rate included in the prices.
 */
public final class BillingData {

	public static final String INCLUDED = "INCLUDED";

	public static final String ADDED = "ADDED";

	public static final String AUTO = "AUTO";

	public static final String RATE = "RATE";

	public static final String MANUAL = "MANUAL";

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

	private static final Map<String, String> LABELS = Map.of("Pickup", "Prise en charge", "Drop-off", "Dépose",
			"Price agreed with you", "Ajustement de prix");

	private BillingData() {
	}

	/** @param exchange null for EUR */
	public record Data(String number, Client client, String currency, List<Line> lines, Tax tax, String notes,
			Exchange exchange) {
	}

	public record Client(String name, String company, String address, String taxId, String email, String phone) {
	}

	/**
	 * @param unitPrice in the document currency: TTC when the tax is INCLUDED, HT when ADDED
	 * @param unitPriceEur the EUR price a MAD price comes from (null = none)
	 */
	public record Line(String label, BigDecimal quantity, BigDecimal unitPrice, BigDecimal unitPriceEur) {
	}

	/** @param mode INCLUDED or ADDED */
	public record Tax(BigDecimal rate, String mode) {
	}

	/** @param mode AUTO, RATE or MANUAL; @param rateDate YYYY-MM-DD */
	public record Exchange(String mode, BigDecimal rate, String rateDate, String source, Boolean manual) {
	}

	/** A line's amounts. */
	public record Amounts(BigDecimal ht, BigDecimal tva, BigDecimal ttc) {
	}

	/** @param paid and due in the document currency */
	public record Totals(BigDecimal ht, BigDecimal tva, BigDecimal ttc, BigDecimal paid, BigDecimal due,
			String amountInWords) {
	}

	/** The document as issued: from its snapshot. */
	static Data initial(String number, JsonNode s, BigDecimal issuerRate) {
		JsonNode c = s.path("customer");
		Client client = new Client(text(c.path("name")), null, text(c.path("address")), null, text(c.path("email")),
				text(c.path("phone")));
		String currency = (text(s.path("currency")) != null) ? text(s.path("currency")) : "EUR";
		BigDecimal rate = s.path("taxRate").isNumber() ? s.path("taxRate").decimalValue() : issuerRate;
		return new Data(number, client, currency, initialLines(s), new Tax(rate, INCLUDED), null, null);
	}

	/** The snapshot's lines, with the PDF's text: Qté from "label × N" (or detail "× N"), else 1. */
	static List<Line> initialLines(JsonNode s) {
		JsonNode trip = s.path("trip");
		Set<String> people = new HashSet<>();
		for (JsonNode p : trip.path("people")) {
			people.add(p.path("label").asString(""));
		}
		String product = text(trip.path("product"));
		String option = text(trip.path("option"));
		String time = text(trip.path("time"));
		String what = ((product != null) ? product : "") + ((option != null) ? " · " + option : "")
				+ ((time != null) ? " (" + time + ")" : "");
		String currency = (text(s.path("currency")) != null) ? text(s.path("currency")) : "EUR";
		List<Line> out = new ArrayList<>();
		for (JsonNode l : s.path("lines")) {
			String label = l.path("label").asString("");
			String detail = text(l.path("detail"));
			int quantity = 1;
			Matcher m = BillingPdf.LABEL_TIMES.matcher(label);
			if (m.matches()) {
				label = m.group(1);
				quantity = Integer.parseInt(m.group(2));
			}
			else if (detail != null && (m = BillingPdf.DETAIL_TIMES.matcher(detail)).matches()) {
				quantity = Integer.parseInt(m.group(1));
				detail = null;
			}
			quantity = Math.max(quantity, 1);
			if (label.startsWith("Promo ")) {
				label = "Code promo " + label.substring(6);
			}
			label = LABELS.getOrDefault(label, label);
			String text = (people.contains(label) && !what.isBlank()) ? what + " – " + label : label;
			if (detail != null) {
				text = text + " – " + detail;
			}
			BigDecimal amount = decimal(l.path("amount")).setScale(2, RoundingMode.HALF_UP);
			BigDecimal q = BigDecimal.valueOf(quantity);
			BigDecimal unit = amount.divide(q, 2, RoundingMode.HALF_UP);
			if (unit.multiply(q).compareTo(amount) != 0) {
				// Not an exact split: one line with the whole amount, the count kept in the text.
				text = text + " × " + quantity;
				q = BigDecimal.ONE;
				unit = amount;
			}
			out.add(new Line(text, q, unit, "EUR".equals(currency) ? unit : null));
		}
		return out;
	}

	/** The trip date as the PDF prints it, or "–". */
	static String tripDate(JsonNode s) {
		String date = text(s.path("trip").path("date"));
		return (date != null) ? LocalDate.parse(date).format(DAY) : "–";
	}

	/** One line: quantity x unit price, then the TVA in or on top. */
	public static Amounts amounts(Line l, Tax tax) {
		BigDecimal rate = tax.rate();
		BigDecimal base = l.quantity().multiply(l.unitPrice()).setScale(2, RoundingMode.HALF_UP);
		if (ADDED.equals(tax.mode())) {
			BigDecimal tva = base.multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
			return new Amounts(base, tva, base.add(tva));
		}
		BigDecimal ht = ht(base, rate);
		return new Amounts(ht, base.subtract(ht), base);
	}

	/**
	 * INCLUDED: TTC = the lines, HT = TTC x 100 / (100 + rate). ADDED: HT = the lines, TVA = HT x rate / 100.
	 * @param paidEur what the booking paid (EUR), converted with the document's rate for MAD
	 */
	public static Totals totals(Data d, BigDecimal paidEur) {
		BigDecimal sum = BigDecimal.ZERO.setScale(2);
		for (Line l : d.lines()) {
			sum = sum.add(l.quantity().multiply(l.unitPrice()).setScale(2, RoundingMode.HALF_UP));
		}
		BigDecimal rate = d.tax().rate();
		BigDecimal ht;
		BigDecimal tva;
		BigDecimal ttc;
		if (ADDED.equals(d.tax().mode())) {
			ht = sum;
			tva = sum.multiply(rate).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
			ttc = ht.add(tva);
		}
		else {
			ttc = sum;
			ht = ht(sum, rate);
			tva = ttc.subtract(ht);
		}
		BigDecimal paid = (paidEur != null) ? paidEur : BigDecimal.ZERO;
		if ("MAD".equals(d.currency())) {
			paid = (d.exchange() != null && d.exchange().rate() != null)
					? paid.multiply(d.exchange().rate()).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
		}
		paid = paid.setScale(2, RoundingMode.HALF_UP);
		return new Totals(ht, tva, ttc, paid, ttc.subtract(paid).max(BigDecimal.ZERO), FrenchAmount.of(ttc, d.currency()));
	}

	static BigDecimal ht(BigDecimal ttc, BigDecimal rate) {
		return ttc.multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(100).add(rate), 2, RoundingMode.HALF_UP);
	}

	static String text(JsonNode node) {
		if (node == null || node.isNull() || node.isMissingNode()) {
			return null;
		}
		String t = node.asString("");
		return (t.isBlank() || "null".equals(t)) ? null : t;
	}

	static BigDecimal decimal(JsonNode node) {
		return (node != null && node.isNumber()) ? node.decimalValue() : BigDecimal.ZERO;
	}

}
