package ma.atlaswings.backoffice.billing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import ma.atlaswings.backoffice.billing.BillingIssuers.Field;
import ma.atlaswings.backoffice.billing.BillingIssuers.Issuer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * A receipt's or an invoice's PDF, made from its snapshot: XHTML in the "A · Panel" design (design/billing-pdf), then
 * openhtmltopdf. Receipts are issued by the LLC, invoices by the SARL AU ({@link BillingIssuers}). Snapshot amounts are
 * TTC (what the customer pays); HT = TTC / (1 + TVA rate of the issuer). The table head repeats on every page, rows
 * never split, and the footer (legal line + "Page x/y") is on every page. Built-in Helvetica: text outside
 * Windows-1252 (e.g. Arabic) shows as "?".
 */
@Component
public class BillingPdf {

	/** Detail texts are cut to this many characters, then "…" (at most 2 lines in the column). */
	static final int DETAIL_MAX = 60;

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

	static final Pattern LABEL_TIMES = Pattern.compile("^(.*\\S)\\s*×\\s*(\\d+)$");

	static final Pattern DETAIL_TIMES = Pattern.compile("^×\\s*(\\d+)$");

	private static final String MARK = mark();

	private final ZoneId zone;

	private final BillingIssuers issuers;

	@Autowired
	public BillingPdf(Billing billing, BillingIssuers issuers) {
		this(billing.zone(), issuers);
	}

	BillingPdf(ZoneId zone, BillingIssuers issuers) {
		this.zone = zone;
		this.issuers = issuers;
	}

	public byte[] pdf(Billing.Stored doc) {
		String html = html(doc);
		try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			PdfRendererBuilder builder = new PdfRendererBuilder();
			builder.useFastMode();
			builder.withHtmlContent(html, null);
			builder.toStream(out);
			builder.run();
			return out.toByteArray();
		}
		catch (IOException ex) {
			throw new IllegalStateException("The PDF could not be made", ex);
		}
	}

	/** A printed line: the unit price HT, the quantity, its TVA rate, and the line's HT and TTC. */
	record Line(String date, String detail, BigDecimal price, BigDecimal quantity, BigDecimal rate, BigDecimal ht,
			BigDecimal ttc) {
	}

	/** "02" for whole numbers, else "1,50". */
	static String quantity(BigDecimal q) {
		BigDecimal s = q.stripTrailingZeros();
		if (s.scale() <= 0) {
			return String.format("%02d", s.intValueExact());
		}
		return s.toPlainString().replace('.', ',');
	}

	/**
	 * The document's XHTML (well-formed: openhtmltopdf reads it as XML). Billing edit: the current version (number,
	 * client, currency, lines, TVA rate and mode, notes, exchange rate); never edited = as issued.
	 */
	String html(Billing.Stored doc) {
		JsonNode s = doc.snapshot();
		boolean invoice = Billing.INVOICE.equals(doc.type());
		Issuer is = this.issuers.forType(doc.type());
		BillingData.Data d = (doc.data() != null) ? doc.data() : BillingData.initial(doc.number(), s, is.vatRate());
		String issued = doc.issuedAt().atZone(this.zone).toLocalDate().format(DAY);
		StringBuilder h = new StringBuilder(16_000);
		h.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"fr\">")
			.append("<head><title>").append(e(d.number())).append("</title><style>").append(CSS)
			.append("</style></head><body>");
		footer(h, is);
		header(h, is);
		h.append("<div class=\"ti\">").append(e(is.title())).append("</div><div class=\"ti-sub\">")
			.append(invoice ? "Facture" : "Reçu").append(" n° ").append(e(d.number())).append("  ·  émis le ")
			.append(issued).append("</div>");
		if ("CANCELLED".equals(doc.bookingStatus())) {
			h.append("<div class=\"band\">Réservation annulée</div>");
		}
		cards(h, is, doc, d, issued);
		table(h, lines(d, BillingData.tripDate(s)), invoice);
		totals(h, d, BillingData.totals(d, BillingData.decimal(s.path("paid"))), invoice);
		notes(h, d);
		bottom(h, is);
		h.append("</body></html>");
		return h.toString();
	}

	/** First in the body: a running element, printed in the bottom margin of every page. */
	private static void footer(StringBuilder h, Issuer is) {
		h.append("<table class=\"ft\"><tr><td><b>").append(e(is.holder())).append("</b>");
		if (!is.legal().isEmpty()) {
			h.append("<br/>");
			for (int i = 0; i < is.legal().size(); i++) {
				Field f = is.legal().get(i);
				h.append((i > 0) ? "  ·  " : "").append(e(f.label())).append(" : ").append(e(f.value()));
			}
		}
		h.append("<br/>").append(e(is.footerAddress()))
			.append("</td><td class=\"pg\"><span class=\"pgn\"></span></td></tr></table>");
	}

	private static void header(StringBuilder h, Issuer is) {
		h.append("<table class=\"hd\"><tr><td style=\"width:11mm\"><img class=\"tile\" src=\"").append(MARK)
			.append("\" alt=\"\"/></td><td class=\"brand\">Atlas Wings<small>").append(e(is.tagline()))
			.append("</small></td><td class=\"hd-c\"><b>").append(e(is.website())).append("</b><br/>")
			.append(e(is.email())).append("</td><td class=\"hd-c\" style=\"width:34mm\"><b>").append(e(is.phone()))
			.append("</b><br/>").append(e(is.phone2())).append("</td></tr></table><div class=\"rule\"></div>");
	}

	private static void cards(StringBuilder h, Issuer is, Billing.Stored doc, BillingData.Data d, String issued) {
		BillingData.Client c = d.client();
		h.append("<table class=\"cards\"><colgroup><col style=\"width:58%\"/><col/></colgroup><tr>")
			.append("<td style=\"padding-right:4mm\"><div class=\"card\">")
			.append("<div class=\"card-h\">Client</div><table class=\"kv\">");
		if (c != null) {
			kv(h, "Nom", c.name());
			kv(h, "Société", c.company());
			kv(h, "Adresse", (c.address() != null) ? c.address().replaceAll("\\s*[\\r\\n]+\\s*", ", ") : null);
			kv(h, "ICE / ID fiscal", c.taxId());
			kv(h, "E-mail", c.email());
			kv(h, "Tél", c.phone());
		}
		h.append("</table></div></td><td><div class=\"card\"><div class=\"card-h\">").append(e(is.docLabel()))
			.append("</div><table class=\"kv\">");
		kv(h, "Date", issued);
		h.append("<tr><th>Numéro</th><td><span class=\"pill\">").append(e(d.number())).append("</span></td></tr>");
		kv(h, "Réservation", text(doc.snapshot().path("booking").path("reference")));
		// Owner, 2026-12-30: a transfer leg's flight, typed by the client: cut so it never widens the card.
		String flight = text(doc.snapshot().path("trip").path("flight"));
		kv(h, "Vol", (flight != null) ? cut(flight, FLIGHT_MAX) : null);
		h.append("</table></div></td></tr></table>");
	}

	private static void table(StringBuilder h, List<Line> lines, boolean invoice) {
		h.append("<table class=\"lines\"><colgroup><col style=\"width:19mm\"/><col/><col style=\"width:19mm\"/>")
			.append("<col style=\"width:15mm\"/>").append(invoice ? "<col style=\"width:12mm\"/>" : "")
			.append("<col style=\"width:24mm\"/><col style=\"width:25mm\"/></colgroup><thead><tr>")
			.append("<th>Date</th><th>").append(invoice ? "Détail" : "Transfert / détail")
			.append("</th><th class=\"num\">Prix</th><th class=\"c-q\">Dur./Qté</th>")
			.append(invoice ? "<th class=\"c-q\">TVA</th>" : "")
			.append("<th class=\"num\">Montant HT</th><th class=\"num\">Montant TTC</th></tr></thead><tbody>");
		for (Line l : lines) {
			boolean free = l.ttc().signum() == 0;
			h.append("<tr><td class=\"c-date\">").append(e(l.date())).append("</td><td><div class=\"cut\">")
				.append(e(cut(l.detail()))).append("</div></td><td class=\"num\">").append(number(l.price()))
				.append("</td><td class=\"c-q\">").append(free ? "–" : quantity(l.quantity())).append("</td>");
			if (invoice) {
				h.append("<td class=\"c-q\">").append(percent(l.rate())).append("</td>");
			}
			h.append("<td class=\"num\">").append(free ? "–" : number(l.ht())).append("</td><td class=\"num\">")
				.append(free ? "–" : number(l.ttc())).append("</td></tr>");
		}
		h.append("</tbody></table>");
	}

	/** Totals (HT, TVA in or on top, TTC); invoices add the amount in words; MAD prints the exchange rate. */
	private static void totals(StringBuilder h, BillingData.Data d, BillingData.Totals t, boolean invoice) {
		String cur = d.currency();
		h.append("<div class=\"tot-wrap\"><table class=\"tot\">");
		if (t.tva().signum() != 0 || t.taxes().size() > 1) {
			// HT, then one TVA row per rate (owner, 2026-12-26), then TTC.
			h.append("<tr><td>Total HT</td><td class=\"num\">").append(money(t.ht(), cur)).append("</td></tr>");
			for (BillingData.TaxLine tax : t.taxes()) {
				h.append("<tr><td>TVA ").append(percent(tax.rate())).append("</td><td class=\"num\">").append(money(tax.amount(), cur)).append("</td></tr>");
			}
		}
		h.append("<tr class=\"grand\"><td>Total TTC</td><td class=\"num\">").append(money(t.ttc(), cur))
			.append("</td></tr>");
		if (t.paid().signum() > 0) {
			h.append("<tr class=\"paid\"><td>Déjà payé</td><td class=\"num\">").append(money(t.paid(), cur))
				.append("</td></tr><tr class=\"paid\"><td>Reste à payer</td><td class=\"num\">")
				.append(money(t.due(), cur)).append("</td></tr>");
		}
		h.append("</table><div class=\"clear\"></div></div>");
		if (d.exchange() != null && d.exchange().rate() != null) {
			BillingData.Exchange x = d.exchange();
			String day = (x.rateDate() != null) ? LocalDate.parse(x.rateDate()).format(DAY) : null;
			h.append("<div class=\"fx muted\">Taux de change : 1 EUR = ")
				.append(x.rate().stripTrailingZeros().toPlainString().replace('.', ',')).append("\u00a0MAD (")
				.append(Boolean.TRUE.equals(x.manual()) ? "taux manuel" : e(x.source()))
				.append((day != null) ? ", " + day : "").append(")</div>");
		}
		if (invoice) {
			h.append("<div class=\"words\"><div class=\"words-box\"><div class=\"muted\">")
				.append("Arrêté la présente facture à la somme de :</div><b>").append(e(t.amountInWords()))
				.append("</b></div></div>");
		}
	}

	private static void notes(StringBuilder h, BillingData.Data d) {
		if (d.notes() == null || d.notes().isBlank()) {
			return;
		}
		h.append("<div class=\"notes\"><div class=\"ct-h\">Notes</div><div>");
		String[] parts = d.notes().split("\\r?\\n");
		for (int i = 0; i < parts.length; i++) {
			h.append((i > 0) ? "<br/>" : "").append(e(parts[i]));
		}
		h.append("</div></div>");
	}

	private static void bottom(StringBuilder h, Issuer is) {
		h.append("<table class=\"bottom\"><colgroup>").append(is.hasBank() ? "<col style=\"width:66%\"/>" : "")
			.append("<col/></colgroup><tr>");
		if (is.hasBank()) {
			h.append("<td style=\"padding-right:6mm\"><div class=\"bank\"><div class=\"bk-h\">")
				.append("Coordonnées bancaires</div><div class=\"bk-n\">").append(e(is.holder()))
				.append("</div><table class=\"kv bk\">");
			kv(h, "Banque", is.bankName());
			for (Field f : is.bank()) {
				kv(h, f.label(), f.value());
			}
			h.append("</table></div></td>");
		}
		h.append("<td><div class=\"ct-h\">Contacts</div><table class=\"kv contacts\">");
		for (Field f : is.contacts()) {
			kv(h, f.label(), f.value());
		}
		h.append("</table></td></tr></table>");
	}

	/** The document's lines, priced: the unit price HT, the line's HT and TTC; date = trip date. */
	static List<Line> lines(BillingData.Data d, String date) {
		List<Line> out = new ArrayList<>();
		for (BillingData.Line l : d.lines()) {
			BillingData.Amounts a = BillingData.amounts(l, d.tax());
			BigDecimal rate = BillingData.rateOf(l, d.tax());
			BigDecimal unitHt = BillingData.ADDED.equals(BillingData.modeOf(l, d.tax())) ? l.unitPrice()
					: ht(l.unitPrice(), rate);
			out.add(new Line(date, l.label(), unitHt, l.quantity(), rate, a.ht(), a.ttc()));
		}
		return out;
	}

	/** The snapshot's lines as issued (tests). */
	static List<Line> lines(JsonNode s, BigDecimal rate) {
		return lines(BillingData.initial(null, s, rate), BillingData.tripDate(s));
	}

	static BigDecimal ht(BigDecimal ttc, BigDecimal rate) {
		return BillingData.ht(ttc, rate);
	}

	/** The flight on the PDF: at most this many characters. */
	static final int FLIGHT_MAX = 24;

	/** At most {@code max} characters, the last one "…" when cut. */
	static String cut(String text, int max) {
		String t = text.strip();
		return (t.codePointCount(0, t.length()) <= max) ? t
				: t.substring(0, t.offsetByCodePoints(0, max - 1)).stripTrailing() + "…";
	}

	/** At most {@link #DETAIL_MAX} characters, the last one "…" when cut. */
	static String cut(String text) {
		if (text == null) {
			return "";
		}
		String t = text.strip();
		return (t.codePointCount(0, t.length()) <= DETAIL_MAX) ? t
				: t.substring(0, t.offsetByCodePoints(0, DETAIL_MAX - 1)).stripTrailing() + "…";
	}

	private static void kv(StringBuilder h, String label, String value) {
		if (value != null && !value.isBlank()) {
			h.append("<tr><th>").append(e(label)).append("</th><td>").append(e(value)).append("</td></tr>");
		}
	}

	private static String text(JsonNode node) {
		if (node == null || node.isNull() || node.isMissingNode()) {
			return null;
		}
		String t = node.asString("");
		return (t.isBlank() || "null".equals(t)) ? null : t;
	}

	private static BigDecimal decimal(JsonNode node) {
		return (node != null && node.isNumber()) ? node.decimalValue() : BigDecimal.ZERO;
	}

	/** French number: "4 350,00" (no-break space between thousands). */
	static String number(BigDecimal value) {
		BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
		String digits = v.abs().toPlainString();
		int dot = digits.indexOf('.');
		String whole = digits.substring(0, dot);
		StringBuilder g = new StringBuilder();
		for (int i = 0; i < whole.length(); i++) {
			if (i > 0 && (whole.length() - i) % 3 == 0) {
				g.append('\u00a0');
			}
			g.append(whole.charAt(i));
		}
		return ((v.signum() < 0) ? "-" : "") + g + "," + digits.substring(dot + 1);
	}

	static String money(BigDecimal value, String currency) {
		return number(value) + "\u00a0" + ("EUR".equals(currency) ? "€" : currency);
	}

	private static String percent(BigDecimal rate) {
		return rate.stripTrailingZeros().toPlainString().replace('.', ',') + "\u00a0%";
	}

	private static String mark() {
		try (InputStream in = BillingPdf.class.getResourceAsStream("/billing/aw-mark.png")) {
			return "data:image/png;base64," + Base64.getEncoder().encodeToString(in.readAllBytes());
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** Escaped for XHTML, and only what Helvetica can draw (else "?"). */
	static String e(String text) {
		if (text == null) {
			return "";
		}
		CharsetEncoder winAnsi = Charset.forName("windows-1252").newEncoder();
		StringBuilder out = new StringBuilder(text.length());
		text.replace('\u2212', '-').codePoints().forEach((cp) -> {
			String ch = new String(Character.toChars(cp));
			if (cp == '&') {
				out.append("&amp;");
			}
			else if (cp == '<') {
				out.append("&lt;");
			}
			else if (cp == '>') {
				out.append("&gt;");
			}
			else if (cp == '"') {
				out.append("&quot;");
			}
			else if (cp < 0x20 && cp != '\n' && cp != '\t') {
				out.append(' ');
			}
			else if (winAnsi.canEncode(ch)) {
				out.append(ch);
			}
			else {
				out.append('?');
			}
		});
		return out.toString();
	}

	/** The "A · Panel" styles (tables only, Helvetica, mm/pt). */
	private static final String CSS = """
			@page { size: A4 portrait; margin: 14mm 14mm 30mm 14mm;
			  @bottom-center { content: element(ft); vertical-align: top; } }
			body { margin: 0; font-family: Helvetica, Arial, sans-serif; font-size: 8.6pt; line-height: 1.35; color: #0a0a0a; }
			table { border-collapse: collapse; width: 100%; }
			.cut { overflow: hidden; }
			.num { text-align: right; white-space: nowrap; }
			.c-q { text-align: center; white-space: nowrap; }
			.muted { color: #71717a; }
			.kv { table-layout: fixed; }
			.kv th { white-space: nowrap; text-align: left; font-weight: normal; color: #71717a; vertical-align: top; padding: 0.7mm 0; }
			.kv td { vertical-align: top; padding: 0.7mm 0; }
			.hd td { vertical-align: middle; }
			.tile { width: 11mm; height: 11mm; display: block; }
			.brand { font-size: 15pt; font-weight: bold; padding-left: 3mm; }
			.brand small { display: block; font-size: 7.4pt; font-weight: normal; color: #71717a; margin-top: 0.6mm; }
			.hd-c { text-align: right; font-size: 7.8pt; color: #52525b; line-height: 1.5; }
			.hd-c b { color: #0a0a0a; }
			.rule { border-top: 0.3mm solid #e7e7e9; margin: 6mm 0 7mm 0; }
			.ti { font-size: 22pt; font-weight: bold; letter-spacing: 0.6pt; }
			.ti-sub { font-size: 8.4pt; color: #71717a; margin-top: 1mm; }
			.band { margin-top: 4mm; background: #fdecec; color: #b42318; font-weight: bold; border-radius: 2mm; padding: 2mm 3.5mm; }
			.pill { border: 0.3mm solid #d4d4d8; border-radius: 1.6mm; padding: 0.4mm 2mm; font-weight: bold; }
			.cards { margin-top: 7mm; table-layout: fixed; }
			.cards td { vertical-align: top; }
			.card { border: 0.3mm solid #e7e7e9; border-radius: 2.6mm; padding: 3.2mm 4mm 2.6mm 4mm; }
			.card-h, .bk-h, .ct-h { font-size: 6.8pt; font-weight: bold; letter-spacing: 0.7pt; text-transform: uppercase; color: #71717a; }
			.card-h { margin-bottom: 1.6mm; }
			.card .kv th { width: 21mm; }
			.card .kv td { font-weight: bold; white-space: nowrap; overflow: hidden; }
			.lines { margin-top: 7mm; table-layout: fixed; -fs-table-paginate: paginate; }
			.lines thead { display: table-header-group; }
			.lines tr { page-break-inside: avoid; }
			.lines th { background: #f4f4f5; font-size: 6.8pt; font-weight: bold; letter-spacing: 0.5pt; text-transform: uppercase; color: #52525b; padding: 2.2mm 2mm; text-align: left; }
			.lines th.num { text-align: right; }
			.lines th.c-q { text-align: center; }
			.lines td { padding: 2.1mm 2mm; border-bottom: 0.25mm solid #e7e7e9; vertical-align: top; }
			.lines td.c-date { color: #52525b; }
			.tot-wrap { margin-top: 5mm; page-break-inside: avoid; }
			.tot { width: 76mm; float: right; }
			.tot td { padding: 1.5mm 3mm; }
			.tot td.num { font-weight: bold; }
			.tot tr.grand td { background: #18181b; color: #ffffff; font-size: 10.5pt; font-weight: bold; padding: 2.6mm 3mm; }
			.tot tr.paid td { color: #52525b; font-size: 8pt; }
			.clear { clear: both; }
			.words { padding-top: 6mm; page-break-inside: avoid; }
			.fx { margin-top: 2mm; font-size: 7.6pt; text-align: right; }
			.notes { margin-top: 6mm; font-size: 8pt; page-break-inside: avoid; }
			.words-box { border-left: 0.9mm solid #18181b; padding: 1.2mm 0 1.2mm 3.5mm; }
			.words-box .muted { font-size: 7.8pt; }
			.words-box b { font-size: 10pt; }
			.bottom { margin-top: 12mm; table-layout: fixed; page-break-inside: avoid; }
			.bottom td { vertical-align: top; }
			.bank { border: 0.3mm solid #e7e7e9; border-radius: 2.6mm; padding: 3.2mm 3.5mm; }
			.bk-n { font-size: 9.6pt; font-weight: bold; margin: 0.8mm 0 1.2mm 0; }
			.kv.bk th { width: 20mm; }
			.kv.bk td { font-size: 7.8pt; }
			.ct-h { margin: 0 0 1.2mm 0; }
			.kv.contacts th { width: 21mm; }
			.kv.contacts td { font-size: 8pt; }
			.ft { position: running(ft); width: 182mm; border-top: 0.3mm solid #e7e7e9; }
			.ft td { vertical-align: bottom; font-size: 6.9pt; color: #52525b; line-height: 1.5; padding-top: 3mm; }
			.ft b { color: #0a0a0a; font-size: 7.6pt; letter-spacing: 0.5pt; }
			.ft .pg { text-align: right; width: 20mm; white-space: nowrap; }
			.pgn::after { content: "Page " counter(page) "/" counter(pages); }
			""";

}
