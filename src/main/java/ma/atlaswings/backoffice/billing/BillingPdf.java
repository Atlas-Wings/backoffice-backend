package ma.atlaswings.backoffice.billing;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Batch 23: a receipt's or an invoice's PDF, made from its snapshot (HTML, then openhtmltopdf). Version 1 uses the
 * PDF's built-in Helvetica: text it can't draw (outside Windows-1252, e.g. Arabic) shows as "?" until a Unicode font
 * comes with the company details batch.
 */
@Component
public class BillingPdf {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK);

	private static final DateTimeFormatter TRIP_DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK);

	private final Billing billing;

	public BillingPdf(Billing billing) {
		this.billing = billing;
	}

	public byte[] pdf(Billing.Stored doc) {
		String html = html(doc, this.billing.logo(doc.brandId()));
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

	/** The document's XHTML (well-formed: openhtmltopdf reads it as XML). */
	String html(Billing.Stored doc, String logo) {
		JsonNode s = doc.snapshot();
		boolean invoice = Billing.INVOICE.equals(doc.type());
		String title = invoice ? "Invoice" : "Receipt";
		StringBuilder h = new StringBuilder(8_000);
		h.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>")
			.append(e(title + " " + doc.number())).append("</title><style>")
			.append("@page{size:A4;margin:18mm 16mm}body{font-family:Helvetica,Arial,sans-serif;font-size:10.5pt;")
			.append("color:#1d1d1f}table{border-collapse:collapse;width:100%}td{vertical-align:top}")
			.append(".muted{color:#6b6b73}.h1{font-size:20pt;font-weight:bold}.box{border:1px solid #e4e4e7;")
			.append("padding:8pt 10pt;margin-top:10pt}.lines td{padding:4pt 0;border-bottom:1px solid #f0f0f2}")
			.append(".num{text-align:right;white-space:nowrap}.tot td{padding:4pt 0;font-weight:bold}")
			.append(".band{background:#fdecec;color:#b42318;font-weight:bold;padding:6pt 10pt;margin-bottom:10pt}")
			.append("</style></head><body>");
		if ("CANCELLED".equals(doc.bookingStatus())) {
			h.append("<div class=\"band\">Booking cancelled</div>");
		}
		// Brand and document.
		String brand = s.path("brand").isObject() ? s.path("brand").path("name").asString("") : "Atlas Wings";
		h.append("<table><tr><td>");
		if (logo != null) {
			h.append("<img src=\"").append(logo).append("\" style=\"height:36pt;width:auto\" alt=\"\"/><br/>");
		}
		h.append("<b>").append(e(brand)).append("</b>")
			.append("<div class=\"box muted\" style=\"width:60mm\">Company details<br/>(coming soon)</div></td>")
			.append("<td style=\"text-align:right\"><div class=\"h1\">").append(e(title)).append("</div><div><b>")
			.append(e(doc.number())).append("</b></div><div class=\"muted\">Issued ")
			.append(e(doc.issuedAt().atZone(this.billing.zone()).toLocalDate().format(DAY))).append("</div>")
			.append("<div class=\"muted\">Booking ").append(e(s.path("booking").path("reference").asString("")))
			.append("</div></td></tr></table>");
		// Customer and trip.
		JsonNode c = s.path("customer");
		JsonNode t = s.path("trip");
		h.append("<table style=\"margin-top:14pt\"><tr><td style=\"width:50%\"><div class=\"muted\">Customer</div><b>")
			.append(e(c.path("name").asString(""))).append("</b>");
		appendLine(h, c.path("email").asString(null));
		appendLine(h, c.path("phone").asString(null));
		h.append("</td><td><div class=\"muted\">Trip</div><b>").append(e(t.path("product").asString(""))).append("</b>");
		appendLine(h, t.path("option").asString(null));
		String date = t.path("date").asString(null);
		String time = t.path("time").asString(null);
		if (date != null && !date.equals("null")) {
			String when = LocalDate.parse(date).format(TRIP_DAY);
			appendLine(h, (time != null && !time.isBlank()) ? when + ", " + time : when);
		}
		StringBuilder people = new StringBuilder();
		for (JsonNode p : t.path("people")) {
			if (people.length() > 0) {
				people.append(", ");
			}
			people.append(p.path("count").asInt()).append(' ').append(p.path("label").asString(""));
		}
		appendLine(h, (people.length() > 0) ? people.toString() : null);
		appendLine(h, label("Pickup: ", t.path("pickup").asString(null)));
		appendLine(h, label("Drop-off: ", t.path("dropoff").asString(null)));
		h.append("</td></tr></table>");
		// Lines and totals.
		h.append("<table class=\"lines\" style=\"margin-top:16pt\">");
		for (JsonNode line : s.path("lines")) {
			String detail = line.path("detail").asString(null);
			h.append("<tr><td>").append(e(line.path("label").asString("")));
			if (detail != null && !detail.isBlank()) {
				h.append(" <span class=\"muted\">").append(e(detail)).append("</span>");
			}
			h.append("</td><td class=\"num\">").append(e(money(line.path("amount").decimalValue()))).append("</td></tr>");
		}
		h.append("</table><table class=\"tot\" style=\"margin-top:8pt\">")
			.append("<tr><td>Total</td><td class=\"num\">").append(e(money(s.path("total").decimalValue())))
			.append("</td></tr>");
		BigDecimal paid = s.path("paid").decimalValue();
		BigDecimal left = s.path("leftToPay").decimalValue();
		h.append("<tr><td class=\"muted\" style=\"font-weight:normal\">Paid</td><td class=\"num\" style=\"font-weight:normal\">")
			.append(e(money(paid))).append("</td></tr>")
			.append("<tr><td class=\"muted\" style=\"font-weight:normal\">Left to pay</td><td class=\"num\" ")
			.append("style=\"font-weight:normal\">").append(e(money(left))).append("</td></tr></table>");
		h.append("<div class=\"muted\" style=\"margin-top:18pt;font-size:9pt\">Amounts in EUR. ").append(e(title))
			.append(" ").append(e(doc.number())).append(" for booking ")
			.append(e(s.path("booking").path("reference").asString(""))).append(".</div>");
		h.append("</body></html>");
		return h.toString();
	}

	private static void appendLine(StringBuilder h, String text) {
		if (text != null && !text.isBlank() && !"null".equals(text)) {
			h.append("<br/>").append(e(text));
		}
	}

	private static String label(String prefix, String value) {
		return (value != null && !value.isBlank() && !"null".equals(value)) ? prefix + value : null;
	}

	static String money(BigDecimal value) {
		BigDecimal v = (value != null) ? value : BigDecimal.ZERO;
		return (v.signum() < 0 ? "-" : "") + "€" + v.abs().setScale(2, RoundingMode.HALF_UP).toPlainString();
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

}
