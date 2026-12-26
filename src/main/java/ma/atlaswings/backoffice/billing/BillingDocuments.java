package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;

import ma.atlaswings.backoffice.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Billing details view: one stored document, read from its snapshot only (the snapshot is the document). Fields
 * the snapshot does not hold are null or empty (issuer, customer address and country, payments): env legal IDs and
 * bank numbers are never shown here. An editable invoice draft can store these same keys in its snapshot (issuer,
 * customer.address, customer.country, taxRate, payments) and this view reads them as they are.
 */
@Service
public class BillingDocuments {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcTemplate jdbc;

	private final BillingIssuers issuers;

	private final BillingEdits edits;

	public BillingDocuments(JdbcTemplate jdbc, BillingIssuers issuers, BillingEdits edits) {
		this.jdbc = jdbc;
		this.issuers = issuers;
		this.edits = edits;
	}

	/**
	 * Billing edit (design/billing-edit/contract.md): version (1 = as issued), edited, document (the editable content,
	 * for PUT) and totals. The older fields (customer, lines, subtotal, taxRate, tax, total, paid, due) follow the
	 * current version once the document is edited.
	 */
	public record View(UUID id, String type, String number, Instant issuedAt, Billing.Ref issuedBy, String source,
			BookingInfo booking, Billing.Ref brand, JsonNode issuer, Customer customer, Trip trip, List<Line> lines,
			String currency, BigDecimal subtotal, Discount discount, BigDecimal taxRate, BigDecimal tax, BigDecimal total,
			BigDecimal paid, BigDecimal due, JsonNode payments, int version, boolean edited, Document document,
			BillingData.Totals totals, Instant updatedAt) {
	}

	/** The editable document, with each line's TTC total. */
	public record Document(String number, BillingData.Client client, String currency, List<DocLine> lines,
			BillingData.Tax tax, String notes, BillingData.Exchange exchange) {
	}

	/** @param taxRate the line's TVA rate; @param taxMode INCLUDED or ADDED; @param total the line's TTC */
	public record DocLine(String label, BigDecimal quantity, BigDecimal unitPrice, BigDecimal unitPriceEur,
			BigDecimal taxRate, String taxMode, BigDecimal total) {
	}

	/** @param status the booking's status now (null if the booking is gone) */
	public record BookingInfo(UUID id, String reference, String status) {
	}

	public record Customer(String name, String email, String phone, String address, String country) {
	}

	public record Person(String label, int count) {
	}

	public record Trip(String product, String option, String date, String startTime, List<Person> people, String pickup,
			String dropoff) {
	}

	/** Amounts TTC, as charged. unitPrice = total / quantity. */
	public record Line(String label, String detail, int quantity, BigDecimal unitPrice, BigDecimal total) {
	}

	/** amount is positive (what was taken off). */
	public record Discount(String code, BigDecimal amount) {
	}

	/** @throws ApiException 404 document_not_found */
	@Transactional(readOnly = true)
	public View view(UUID id) {
		BillingEdits.Current c = this.edits.current(id);
		View v = view(c.id(), c.type(), c.number(), c.issuedAt(), c.issuedBy(), c.bookingId(), c.bookingStatus(),
				c.snapshot());
		BillingData.Data data = c.data();
		BillingData.Totals totals = BillingData.totals(data, c.paidEur());
		List<DocLine> docLines = new ArrayList<>();
		for (BillingData.Line l : data.lines()) {
			docLines.add(new DocLine(l.label(), l.quantity(), l.unitPrice(), l.unitPriceEur(),
					BillingData.rateOf(l, data.tax()), BillingData.modeOf(l, data.tax()),
					BillingData.amounts(l, data.tax()).ttc()));
		}
		Document document = new Document(data.number(), data.client(), data.currency(), docLines, data.tax(),
				data.notes(), data.exchange());
		if (!c.edited()) {
			return new View(v.id(), v.type(), v.number(), v.issuedAt(), v.issuedBy(), v.source(), v.booking(), v.brand(),
					v.issuer(), v.customer(), v.trip(), v.lines(), v.currency(), v.subtotal(), v.discount(), v.taxRate(),
					v.tax(), v.total(), v.paid(), v.due(), v.payments(), 1, false, document, totals, null);
		}
		// Edited: the older fields follow the current version.
		BillingData.Client cl = data.client();
		List<Line> lines = new ArrayList<>();
		BigDecimal subtotal = BigDecimal.ZERO.setScale(2);
		for (DocLine l : docLines) {
			lines.add(new Line(l.label(), null, l.quantity().intValue(), l.unitPrice(), l.total()));
			subtotal = subtotal.add(l.total());
		}
		// One rate on every line: that rate; several: null (see totals.taxes).
		BigDecimal rate = (totals.taxes().size() == 1) ? totals.taxes().get(0).rate()
				: totals.taxes().isEmpty() ? BigDecimal.ZERO : null;
		return new View(v.id(), v.type(), c.number(), v.issuedAt(), v.issuedBy(), v.source(), v.booking(), v.brand(),
				v.issuer(), new Customer(cl.name(), cl.email(), cl.phone(), cl.address(), v.customer().country()),
				v.trip(), lines, data.currency(), subtotal, null, (rate == null || rate.signum() > 0) ? rate : null,
				(rate == null || rate.signum() > 0) ? totals.tva() : null, totals.ttc(), totals.paid(), totals.due(), v.payments(),
				c.version(), true, document, totals, c.updatedAt());
	}

	private View view(UUID id, String type, String number, Instant issuedAt, Billing.Ref issuedBy, UUID bookingId,
			String status, JsonNode s) {
		JsonNode b = s.path("booking");
		JsonNode br = s.path("brand");
		Billing.Ref brand = br.isObject() ? new Billing.Ref(uuid(br.path("id")), text(br.path("name"))) : null;
		JsonNode c = s.path("customer");
		Customer customer = new Customer(text(c.path("name")), text(c.path("email")), text(c.path("phone")),
				text(c.path("address")), text(c.path("country")));
		JsonNode t = s.path("trip");
		List<Person> people = new ArrayList<>();
		for (JsonNode p : t.path("people")) {
			people.add(new Person(p.path("label").asString(""), p.path("count").asInt()));
		}
		Trip trip = new Trip(text(t.path("product")), text(t.path("option")), text(t.path("date")),
				text(t.path("time")), people, text(t.path("pickup")), text(t.path("dropoff")));
		List<Line> lines = new ArrayList<>();
		Discount discount = null;
		BigDecimal subtotal = BigDecimal.ZERO;
		for (JsonNode l : s.path("lines")) {
			String label = l.path("label").asString("");
			String detail = text(l.path("detail"));
			BigDecimal amount = decimal(l.path("amount"));
			if (label.startsWith("Promo ") && amount.signum() <= 0 && discount == null) {
				discount = new Discount(label.substring(6), amount.negate());
				continue;
			}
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
			lines.add(new Line(label, detail, quantity,
					amount.divide(BigDecimal.valueOf(quantity), 2, RoundingMode.HALF_UP), amount));
			subtotal = subtotal.add(amount);
		}
		BigDecimal total = decimal(s.path("total"));
		// A stored rate wins (a future draft); else the issuer's rate, as the PDF prints it.
		BigDecimal rate = s.path("taxRate").isNumber() ? s.path("taxRate").decimalValue()
				: this.issuers.forType(type).vatRate();
		BigDecimal tax = (rate != null && rate.signum() > 0) ? total.subtract(BillingPdf.ht(total, rate)) : null;
		JsonNode payments = s.path("payments").isArray() ? s.path("payments") : JSON.createArrayNode();
		return new View(id, type, number, issuedAt, issuedBy, text(s.path("source")),
				new BookingInfo(bookingId, text(b.path("reference")), status), brand,
				s.path("issuer").isObject() ? s.path("issuer") : null, customer, trip, lines,
				(text(s.path("currency")) != null) ? text(s.path("currency")) : "EUR", subtotal, discount,
				(tax != null) ? rate : null, tax, total, decimal(s.path("paid")), decimal(s.path("leftToPay")), payments,
				1, false, null, null, null);
	}

	private static String text(JsonNode node) {
		return (node == null || node.isNull() || node.isMissingNode()) ? null : node.asString();
	}

	private static UUID uuid(JsonNode node) {
		String t = text(node);
		return (t != null) ? UUID.fromString(t) : null;
	}

	private static BigDecimal decimal(JsonNode node) {
		return (node != null && node.isNumber()) ? node.decimalValue() : BigDecimal.ZERO;
	}

}
