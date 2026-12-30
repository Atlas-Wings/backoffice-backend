package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Locale;

import org.springframework.web.util.HtmlUtils;

/**
 * The booking email that looks like the booking form's receipt (design/batch-15/receipt-emails-contract.md):
 * the brand logo, then the summary card (product image header, date tile and trip lines, free cancellation, price
 * lines, total, payment, reference) and the WhatsApp help button. Email-safe: tables and inline CSS only, absolute
 * image URLs, an explicit background on every cell (dark mode), max 560 px, and a plain-text part.
 */
public final class ReceiptEmail {

	static final String TEAL = "#008768";

	static final String TEAL_DARK = "#006a52";

	static final String INK = "#1d1d1f";

	static final String TEXT = "#3d3d42";

	static final String MUTED = "#6b6b73";

	static final String LINE = "#e4e4e7";

	static final String PAGE = "#f4f4f5";

	static final String GOOD = "#15803d";

	static final String FONT = "'Plus Jakarta Sans',-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";

	private ReceiptEmail() {
	}

	/** One price line: "Travelers × 4" with "€90 each", and its amount ("Free" when 0). */
	/**
	 * A round trip's return leg (owner, 2026-12-30): its own date, time, route, flight ("Return flight: …"), state and
	 * reference.
	 */
	public record Leg(LocalDate tripDate, String timeText, String routeText, String flightText, String statusText,
			String reference) {
	}

	public record Line(String label, String detail, BigDecimal amount) {
	}

	/** Staff only: who booked, and the link to the booking in the back office. */
	public record Staff(String customerName, String customerPhone, String customerEmail, String source,
			String backOfficeUrl) {
	}

	/**
	 * Everything the receipt shows (made by BookingEmails from the booking).
	 * @param logoUrl absolute; null = the brand name as text
	 * @param imageUrl the product's main image, absolute; null = the teal header
	 * @param timeText "09:00" or "Time slot: 09:00–18:00"; null = none
	 * @param freeUntil "Sat 3 Jan, 09:00"; null = no free cancellation
	 * @param oldTotal the total before a lower day price; null = none
	 * @param helpWhatsapp digits with the country code; null = no button
	 */
	/**
	 * @param guideText the local guide line, e.g. "Local guide: English, French" (null = no guide)
	 * @param flightText owner, 2026-12-30: a transfer leg's flight, "Flight: AT 805" (null = none, no row)
	 * @param statusText owner, 2026-12-30: a round trip only, this (outbound) leg's state, e.g. "Confirmed"; else null
	 * @param returnLeg owner, 2026-12-30: a transfer round trip's other leg (null = one leg); the money is then the
	 * whole trip's
	 */
	public record Receipt(String heading, String intro, String brandName, String brandWebsite, String logoUrl,
			String productName, String imageUrl, String reference, LocalDate tripDate, String optionName,
			String timeText, String peopleText, String pickupText, String dropoffText, String freeUntil,
			List<Line> lines, BigDecimal total, BigDecimal oldTotal, BigDecimal paid, BigDecimal left,
			String helpWhatsapp, Staff staff, String guideText, String flightText, String statusText, Leg returnLeg) {

		/** One leg (before 2026-12-30's round trips). */
		public Receipt(String heading, String intro, String brandName, String brandWebsite, String logoUrl,
				String productName, String imageUrl, String reference, LocalDate tripDate, String optionName,
				String timeText, String peopleText, String pickupText, String dropoffText, String freeUntil,
				List<Line> lines, BigDecimal total, BigDecimal oldTotal, BigDecimal paid, BigDecimal left,
				String helpWhatsapp, Staff staff, String guideText, String flightText) {
			this(heading, intro, brandName, brandWebsite, logoUrl, productName, imageUrl, reference, tripDate,
					optionName, timeText, peopleText, pickupText, dropoffText, freeUntil, lines, total, oldTotal, paid,
					left, helpWhatsapp, staff, guideText, flightText, null, null);
		}

		/** Without a flight row. */
		public Receipt(String heading, String intro, String brandName, String brandWebsite, String logoUrl,
				String productName, String imageUrl, String reference, LocalDate tripDate, String optionName,
				String timeText, String peopleText, String pickupText, String dropoffText, String freeUntil,
				List<Line> lines, BigDecimal total, BigDecimal oldTotal, BigDecimal paid, BigDecimal left,
				String helpWhatsapp, Staff staff, String guideText) {
			this(heading, intro, brandName, brandWebsite, logoUrl, productName, imageUrl, reference, tripDate,
					optionName, timeText, peopleText, pickupText, dropoffText, freeUntil, lines, total, oldTotal, paid,
					left, helpWhatsapp, staff, guideText, null);
		}

		/** Without a guide line. */
		public Receipt(String heading, String intro, String brandName, String brandWebsite, String logoUrl,
				String productName, String imageUrl, String reference, LocalDate tripDate, String optionName,
				String timeText, String peopleText, String pickupText, String dropoffText, String freeUntil,
				List<Line> lines, BigDecimal total, BigDecimal oldTotal, BigDecimal paid, BigDecimal left,
				String helpWhatsapp, Staff staff) {
			this(heading, intro, brandName, brandWebsite, logoUrl, productName, imageUrl, reference, tripDate,
					optionName, timeText, peopleText, pickupText, dropoffText, freeUntil, lines, total, oldTotal, paid,
					left, helpWhatsapp, staff, null);
		}

	}

	/** €90, €90.50, or −€7.44 (a promo). */
	static String money(BigDecimal value) {
		if (value == null) {
			return "—";
		}
		if (value.signum() < 0) {
			return "−" + money(value.negate());
		}
		BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
		String text = (v.stripTrailingZeros().scale() <= 0) ? v.setScale(0, RoundingMode.UNNECESSARY).toPlainString()
				: v.toPlainString();
		return "€" + text;
	}

	// ---------------------------------------------------------------- HTML

	public static String html(Receipt r) {
		Map<String, String> blocks = blocks(r);
		StringBuilder h = new StringBuilder(16_000);
		shellStart(h, e(r.heading()), e(r.intro()));
		h.append(blocks.get("block.brand")).append(blocks.get("block.intro")).append(blocks.get("block.card"))
			.append(blocks.get("block.staff")).append(blocks.get("block.help"));
		h.append(SHELL_END);
		return h.toString();
	}

	/** Batch 22: the end of the email (closes the card column and the page). */
	static final String SHELL_END = "</table></td></tr></table></body></html>";

	/**
	 * Batch 22: the receipt's default template: today's email with its parts as blocks, so a reset (or no override)
	 * sends exactly today's email.
	 */
	public static final String DEFAULT_TEMPLATE = defaultTemplate();

	private static String defaultTemplate() {
		StringBuilder h = new StringBuilder();
		shellStart(h, "{{email.heading}}", "{{email.intro}}");
		h.append("{{block.brand}}{{block.intro}}{{block.card}}{{block.staff}}{{block.help}}").append(SHELL_END);
		return h.toString();
	}

	/**
	 * Batch 22: the ready-made parts: block.brand (logo or name), block.intro (heading and line), block.card (photo,
	 * trip, lines, totals, reference), block.staff (customer contact, back office button; empty for the customer),
	 * block.help (WhatsApp button, brand name). Each is one row of the 560 px column.
	 */
	public static Map<String, String> blocks(Receipt r) {
		Map<String, String> blocks = new java.util.LinkedHashMap<>();
		StringBuilder h = new StringBuilder();
		brand(h, r);
		blocks.put("block.brand", h.toString());
		h.setLength(0);
		intro(h, r);
		blocks.put("block.intro", h.toString());
		h.setLength(0);
		card(h, r);
		blocks.put("block.card", h.toString());
		h.setLength(0);
		if (r.staff() != null) {
			staff(h, r.staff());
		}
		blocks.put("block.staff", h.toString());
		h.setLength(0);
		help(h, r);
		blocks.put("block.help", h.toString());
		return blocks;
	}

	/** The document, the head, the page and the 560 px column (heading and intro already escaped). */
	private static void shellStart(StringBuilder h, String heading, String intro) {
		h.append("<!DOCTYPE html><html lang=\"en\" xmlns=\"http://www.w3.org/1999/xhtml\"><head>")
			.append("<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
			.append("<meta name=\"color-scheme\" content=\"light\"><meta name=\"supported-color-schemes\" content=\"light\">")
			.append("<title>").append(heading).append("</title>")
			.append("<style>:root{color-scheme:light;supported-color-schemes:light}")
			.append("@media (max-width:600px){.aw-pad{padding-left:12px!important;padding-right:12px!important}")
			.append(".aw-card{width:100%!important}}</style></head>")
			.append("<body style=\"margin:0;padding:0;background:").append(PAGE).append(";\">");
		// Preheader (inbox preview), hidden.
		h.append("<div style=\"display:none;max-height:0;overflow:hidden;opacity:0;\">").append(intro)
			.append("</div>");
		h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"")
			.append(PAGE).append("\" style=\"background:").append(PAGE).append(";\"><tr><td align=\"center\" class=\"aw-pad\" ")
			.append("style=\"padding:28px 16px 36px;\">");
		h.append("<table role=\"presentation\" class=\"aw-card\" width=\"560\" cellpadding=\"0\" cellspacing=\"0\" ")
			.append("border=\"0\" style=\"width:560px;max-width:560px;\">");
	}

	private static void brand(StringBuilder h, Receipt r) {
		h.append("<tr><td align=\"center\" style=\"padding:0 0 18px;\">");
		String open = (r.brandWebsite() != null) ? "<a href=\"" + e(r.brandWebsite())
				+ "\" target=\"_blank\" style=\"text-decoration:none;\">" : "";
		String close = (r.brandWebsite() != null) ? "</a>" : "";
		if (r.logoUrl() != null) {
			h.append(open).append("<img src=\"").append(e(r.logoUrl())).append("\" alt=\"").append(e(r.brandName()))
				.append("\" height=\"40\" style=\"display:block;height:40px;width:auto;max-width:220px;border:0;outline:none;\">")
				.append(close);
		}
		else {
			h.append(open).append("<span style=\"font-family:").append(FONT).append(";font-size:20px;font-weight:800;color:")
				.append(INK).append(";\">").append(e(r.brandName())).append("</span>").append(close);
		}
		h.append("</td></tr>");
	}

	private static void intro(StringBuilder h, Receipt r) {
		h.append("<tr><td align=\"center\" style=\"padding:0 8px 18px;font-family:").append(FONT).append(";\">")
			.append("<div style=\"font-size:22px;line-height:1.3;font-weight:800;color:").append(INK).append(";\">")
			.append(e(r.heading())).append("</div>")
			.append("<div style=\"margin-top:6px;font-size:14.5px;line-height:1.5;color:").append(TEXT).append(";\">")
			.append(e(r.intro())).append("</div></td></tr>");
	}

	private static void card(StringBuilder h, Receipt r) {
		h.append("<tr><td bgcolor=\"#ffffff\" style=\"background:#ffffff;border:1px solid ").append(LINE)
			.append(";border-radius:14px;overflow:hidden;\">")
			.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\">");
		header(h, r);
		h.append("<tr><td bgcolor=\"#ffffff\" style=\"background:#ffffff;padding:18px 20px 6px;font-family:").append(FONT)
			.append(";\">");
		when(h, r);
		if (r.freeUntil() != null) {
			h.append("<div style=\"margin-top:14px;font-size:13px;font-weight:700;color:").append(GOOD).append(";\">")
				.append("&#10003;&nbsp;Free cancellation <span style=\"font-weight:400;color:").append(MUTED)
				.append(";\">until ").append(e(r.freeUntil())).append("</span></div>");
		}
		h.append("</td></tr>");
		ticketLine(h);
		h.append("<tr><td bgcolor=\"#ffffff\" style=\"background:#ffffff;padding:6px 20px 20px;font-family:").append(FONT)
			.append(";\">");
		lines(h, r);
		h.append("</td></tr>");
		h.append("</table></td></tr>");
	}

	/** The product image with its name over it; Outlook desktop (no background images) and no image: teal. */
	private static void header(StringBuilder h, Receipt r) {
		String image = r.imageUrl();
		h.append("<tr><td height=\"132\" valign=\"bottom\" bgcolor=\"").append(TEAL).append("\"");
		if (image != null) {
			h.append(" background=\"").append(e(image)).append("\"");
		}
		h.append(" style=\"height:132px;border-radius:14px 14px 0 0;background-color:").append(TEAL).append(";");
		if (image != null) {
			h.append("background-image:linear-gradient(180deg,rgba(0,0,0,0) 30%,rgba(0,0,0,.6)),url('").append(e(image))
				.append("');background-size:cover;background-position:center;");
		}
		h.append("padding:0;\">")
			.append("<div style=\"padding:16px 20px;font-family:").append(FONT)
			.append(";font-size:17px;line-height:1.3;font-weight:800;color:#ffffff;text-shadow:0 1px 3px rgba(0,0,0,.45);\">")
			.append(e(r.productName())).append("</div></td></tr>");
	}

	private static void when(StringBuilder h, Receipt r) {
		h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
		// The date tile: WEEKDAY / day / MONTH.
		h.append("<td width=\"58\" valign=\"top\" style=\"width:58px;\">")
			.append("<table role=\"presentation\" width=\"54\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" ")
			.append("bgcolor=\"#ffffff\" style=\"width:54px;border:1px solid ").append(LINE)
			.append(";border-radius:11px;background:#ffffff;\"><tr><td align=\"center\" style=\"padding:6px 0 4px;font-family:")
			.append(FONT).append(";\">");
		if (r.tripDate() != null) {
			h.append("<div style=\"font-size:10px;font-weight:700;letter-spacing:.05em;color:").append(TEAL).append(";\">")
				.append(r.tripDate().format(DateTimeFormatter.ofPattern("EEE", Locale.UK)).toUpperCase(Locale.ROOT))
				.append("</div><div style=\"font-size:22px;line-height:1.1;font-weight:800;color:").append(INK)
				.append(";\">").append(r.tripDate().getDayOfMonth()).append("</div>")
				.append("<div style=\"font-size:10px;font-weight:700;letter-spacing:.05em;color:").append(MUTED).append(";\">")
				.append(r.tripDate().format(DateTimeFormatter.ofPattern("MMM", Locale.UK)).toUpperCase(Locale.ROOT))
				.append("</div>");
		}
		h.append("</td></tr></table></td>");
		// The trip lines.
		h.append("<td valign=\"top\" style=\"padding-left:14px;font-family:").append(FONT).append(";font-size:13.5px;")
			.append("line-height:1.45;color:").append(INK).append(";\">");
		item(h, "&#9673;", r.optionName(), true);
		item(h, "&#9719;", r.timeText(), false);
		item(h, "&#9992;", r.flightText(), false);
		item(h, "&#9786;", r.peopleText(), false);
		item(h, "&#9906;", r.pickupText(), false);
		item(h, "&#10148;", r.dropoffText(), false);
		item(h, "&#9733;", r.guideText(), false);
		item(h, stateIcon(r.statusText()), r.statusText(), false);
		h.append("</td></tr></table>");
		if (r.returnLeg() != null) {
			Leg leg = r.returnLeg();
			h.append("<div style=\"height:14px;line-height:14px;font-size:1px;\">&nbsp;</div>");
			h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
			dateTile(h, leg.tripDate());
			h.append("<td valign=\"top\" style=\"padding-left:14px;font-family:").append(FONT).append(";font-size:13.5px;")
				.append("line-height:1.45;color:").append(INK).append(";\">");
			item(h, "&#9673;", "Return", true);
			item(h, "&#9719;", leg.timeText(), false);
			item(h, "&#9992;", leg.flightText(), false);
			item(h, "&#10148;", leg.routeText(), false);
			item(h, stateIcon(leg.statusText()), leg.statusText(), false);
			item(h, "&#35;", (leg.reference() != null) ? "Reference " + leg.reference() : null, false);
			h.append("</td></tr></table>");
		}
	}

	/** A leg state's icon (owner, 2026-12-30): ✓ confirmed, ✕ cancelled, a clock while it waits. */
	static String stateIcon(String state) {
		if ("Confirmed".equals(state)) {
			return "&#10003;";
		}
		return "Cancelled".equals(state) ? "&#10005;" : "&#9719;";
	}

	/** The small date tile: WEEKDAY / day / MONTH. */
	private static void dateTile(StringBuilder h, LocalDate date) {
		h.append("<td width=\"58\" valign=\"top\" style=\"width:58px;\">")
			.append("<table role=\"presentation\" width=\"54\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" ")
			.append("bgcolor=\"#ffffff\" style=\"width:54px;border:1px solid ").append(LINE)
			.append(";border-radius:11px;background:#ffffff;\"><tr><td align=\"center\" style=\"padding:6px 0 4px;font-family:")
			.append(FONT).append(";\">");
		if (date != null) {
			h.append("<div style=\"font-size:10px;font-weight:700;letter-spacing:.05em;color:").append(TEAL).append(";\">")
				.append(date.format(DateTimeFormatter.ofPattern("EEE", Locale.UK)).toUpperCase(Locale.ROOT))
				.append("</div><div style=\"font-size:22px;line-height:1.1;font-weight:800;color:").append(INK)
				.append(";\">").append(date.getDayOfMonth()).append("</div>")
				.append("<div style=\"font-size:10px;font-weight:700;letter-spacing:.05em;color:").append(MUTED).append(";\">")
				.append(date.format(DateTimeFormatter.ofPattern("MMM", Locale.UK)).toUpperCase(Locale.ROOT))
				.append("</div>");
		}
		h.append("</td></tr></table></td>");
	}

	private static void item(StringBuilder h, String icon, String text, boolean bold) {
		if (text == null || text.isBlank()) {
			return;
		}
		// A long text typed by the client wraps instead of widening the card.
		h.append("<div style=\"padding:1px 0 3px;overflow-wrap:anywhere;word-break:break-word;")
			.append(bold ? "font-weight:700;" : "").append("\">")
			.append("<span style=\"color:").append(MUTED).append(";font-size:12px;\">").append(icon)
			.append("</span>&nbsp;&nbsp;").append(e(text)).append("</div>");
	}

	/** The receipt's tear line: two notches and a dashed rule (the zig-zag edge is not safe in email). */
	private static void ticketLine(StringBuilder h) {
		h.append("<tr><td bgcolor=\"#ffffff\" style=\"background:#ffffff;padding:8px 0;\">")
			.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>")
			.append("<td width=\"10\" height=\"20\" bgcolor=\"").append(PAGE).append("\" style=\"width:10px;height:20px;background:")
			.append(PAGE).append(";border-radius:0 10px 10px 0;border:1px solid ").append(LINE)
			.append(";border-left:0;font-size:0;line-height:0;\">&nbsp;</td>")
			.append("<td style=\"padding:0 10px;\"><div style=\"border-top:2px dashed ").append(LINE)
			.append(";font-size:0;line-height:0;\">&nbsp;</div></td>")
			.append("<td width=\"10\" height=\"20\" bgcolor=\"").append(PAGE).append("\" style=\"width:10px;height:20px;background:")
			.append(PAGE).append(";border-radius:10px 0 0 10px;border:1px solid ").append(LINE)
			.append(";border-right:0;font-size:0;line-height:0;\">&nbsp;</td>")
			.append("</tr></table></td></tr>");
	}

	private static void lines(StringBuilder h, Receipt r) {
		h.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" ")
			.append("style=\"font-family:").append(FONT).append(";font-size:13.5px;line-height:1.45;color:").append(INK)
			.append(";\">");
		for (Line line : r.lines()) {
			h.append("<tr><td style=\"padding:3px 0;\">").append(e(line.label()));
			if (line.detail() != null) {
				h.append(" <span style=\"color:").append(MUTED).append(";font-size:12.5px;\">").append(e(line.detail()))
					.append("</span>");
			}
			boolean free = line.amount() != null && line.amount().signum() == 0;
			h.append("</td><td align=\"right\" style=\"padding:3px 0;white-space:nowrap;").append(free ? "color:" + GOOD + ";" : "")
				.append("\">").append(free ? "Free" : money(line.amount())).append("</td></tr>");
		}
		// Total, with the old price struck when the day price is lower.
		h.append("<tr><td style=\"padding:12px 0 4px;border-top:1px solid ").append(LINE)
			.append(";font-size:16px;font-weight:800;\">Total</td><td align=\"right\" style=\"padding:12px 0 4px;border-top:1px solid ")
			.append(LINE).append(";font-size:19px;font-weight:800;white-space:nowrap;\">");
		if (r.oldTotal() != null && r.total() != null && r.oldTotal().compareTo(r.total()) > 0) {
			h.append("<s style=\"font-size:13px;font-weight:500;color:").append(MUTED).append(";\">").append(money(r.oldTotal()))
				.append("</s>&nbsp;");
		}
		h.append(money(r.total())).append("</td></tr>");
		boolean paid = r.paid() != null && r.paid().signum() > 0;
		boolean left = r.left() != null && r.left().signum() > 0;
		if (paid) {
			h.append("<tr><td style=\"padding:4px 0;font-weight:700;color:").append(TEAL_DARK)
				.append(";\">&#10003;&nbsp;Paid online</td><td align=\"right\" style=\"padding:4px 0;font-weight:700;color:")
				.append(TEAL_DARK).append(";white-space:nowrap;\">").append(money(r.paid())).append("</td></tr>");
		}
		if (left) {
			h.append("<tr><td style=\"padding:4px 0;color:").append(TEXT).append(";\">")
				.append(paid ? "Left to pay on the day" : "Pay on the day")
				.append(" <span style=\"color:").append(MUTED).append(";font-size:12.5px;\">(to your driver or guide)</span>")
				.append("</td><td align=\"right\" style=\"padding:4px 0;white-space:nowrap;\">").append(money(r.left()))
				.append("</td></tr>");
		}
		// The reference.
		h.append("<tr><td colspan=\"2\" style=\"padding:14px 0 0;\">")
			.append("<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" bgcolor=\"#e7f4f0\" ")
			.append("style=\"background:#e7f4f0;border-radius:10px;\"><tr>")
			.append("<td style=\"padding:10px 14px;font-family:").append(FONT).append(";font-size:12.5px;color:")
			.append(TEAL_DARK).append(";\">Booking reference</td>")
			.append("<td align=\"right\" style=\"padding:10px 14px;font-family:ui-monospace,Menlo,Consolas,monospace;")
			.append("font-size:16px;font-weight:700;letter-spacing:.04em;color:").append(INK).append(";\">")
			.append(e(r.reference())).append("</td></tr></table></td></tr>");
		h.append("</table>");
	}

	private static void staff(StringBuilder h, Staff s) {
		h.append("<tr><td style=\"padding:16px 0 0;\"><table role=\"presentation\" width=\"100%\" cellpadding=\"0\" ")
			.append("cellspacing=\"0\" border=\"0\" bgcolor=\"#ffffff\" style=\"background:#ffffff;border:1px solid ")
			.append(LINE).append(";border-radius:14px;\"><tr><td style=\"padding:16px 20px;font-family:").append(FONT)
			.append(";font-size:13.5px;line-height:1.6;color:").append(INK).append(";\">")
			.append("<div style=\"font-size:12px;font-weight:700;letter-spacing:.04em;color:").append(MUTED)
			.append(";\">CUSTOMER</div>")
			.append("<div style=\"font-weight:700;\">").append(e(s.customerName())).append("</div>");
		if (s.customerPhone() != null) {
			h.append("<div>").append(e(s.customerPhone())).append("</div>");
		}
		if (s.customerEmail() != null) {
			h.append("<div>").append(e(s.customerEmail())).append("</div>");
		}
		if (s.source() != null) {
			h.append("<div style=\"color:").append(MUTED).append(";\">").append(e(s.source())).append("</div>");
		}
		if (s.backOfficeUrl() != null) {
			button(h, s.backOfficeUrl(), "Open in the back office", INK);
		}
		h.append("</td></tr></table></td></tr>");
	}

	private static void help(StringBuilder h, Receipt r) {
		h.append("<tr><td align=\"center\" style=\"padding:22px 8px 0;font-family:").append(FONT)
			.append(";font-size:13px;line-height:1.5;color:").append(MUTED).append(";\">");
		if (r.helpWhatsapp() != null) {
			h.append("<div style=\"margin-bottom:6px;\">Questions about your trip?</div>");
			button(h, "https://wa.me/" + r.helpWhatsapp(), "Help on WhatsApp", TEAL);
		}
		h.append("<div style=\"margin-top:16px;\">").append(e(r.brandName())).append("</div></td></tr>");
	}

	/** A bulletproof button (a table cell with a background), works in Outlook too. */
	private static void button(StringBuilder h, String url, String label, String colour) {
		h.append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" align=\"center\" ")
			.append("style=\"margin:10px auto 0;\"><tr><td bgcolor=\"").append(colour).append("\" style=\"background:")
			.append(colour).append(";border-radius:11px;\"><a href=\"").append(e(url))
			.append("\" target=\"_blank\" style=\"display:inline-block;padding:12px 22px;font-family:").append(FONT)
			.append(";font-size:14.5px;font-weight:700;color:#ffffff;text-decoration:none;border-radius:11px;\">")
			.append(e(label)).append("</a></td></tr></table>");
	}

	// ---------------------------------------------------------------- text

	public static String text(Receipt r) {
		StringBuilder t = new StringBuilder();
		t.append(r.heading()).append("\n").append(r.intro()).append("\n\n");
		t.append(r.productName()).append("\n");
		if (r.tripDate() != null) {
			t.append(r.tripDate().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK))).append("\n");
		}
		for (String s : new String[] { r.optionName(), r.timeText(), r.flightText(), r.peopleText(), r.pickupText(),
				r.dropoffText(), r.guideText(), r.statusText() }) {
			if (s != null && !s.isBlank()) {
				t.append(s).append("\n");
			}
		}
		if (r.returnLeg() != null) {
			Leg leg = r.returnLeg();
			t.append("\nReturn\n");
			if (leg.tripDate() != null) {
				t.append(leg.tripDate().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.UK))).append("\n");
			}
			for (String s : new String[] { leg.timeText(), leg.flightText(), leg.routeText(), leg.statusText(),
					(leg.reference() != null) ? "Reference " + leg.reference() : null }) {
				if (s != null && !s.isBlank()) {
					t.append(s).append("\n");
				}
			}
		}
		if (r.freeUntil() != null) {
			t.append("Free cancellation until ").append(r.freeUntil()).append("\n");
		}
		t.append("\n");
		for (Line line : r.lines()) {
			t.append(line.label()).append((line.detail() != null) ? " (" + line.detail() + ")" : "").append(": ")
				.append((line.amount() != null && line.amount().signum() == 0) ? "Free" : money(line.amount())).append("\n");
		}
		t.append("Total: ").append(money(r.total())).append("\n");
		boolean paid = r.paid() != null && r.paid().signum() > 0;
		if (paid) {
			t.append("Paid online: ").append(money(r.paid())).append("\n");
		}
		if (r.left() != null && r.left().signum() > 0) {
			t.append(paid ? "Left to pay on the day" : "Pay on the day").append(" (to your driver or guide): ")
				.append(money(r.left())).append("\n");
		}
		t.append("\nBooking reference: ").append(r.reference()).append("\n");
		if (r.staff() != null) {
			Staff s = r.staff();
			t.append("\nCustomer: ").append(s.customerName()).append("\n");
			if (s.customerPhone() != null) {
				t.append("Phone: ").append(s.customerPhone()).append("\n");
			}
			if (s.customerEmail() != null) {
				t.append("Email: ").append(s.customerEmail()).append("\n");
			}
			if (s.backOfficeUrl() != null) {
				t.append("Open in the back office: ").append(s.backOfficeUrl()).append("\n");
			}
		}
		if (r.helpWhatsapp() != null) {
			t.append("\nHelp on WhatsApp: https://wa.me/").append(r.helpWhatsapp()).append("\n");
		}
		t.append("\n").append(r.brandName()).append("\n");
		return t.toString();
	}

	private static String e(String text) {
		return (text != null) ? HtmlUtils.htmlEscape(text, "UTF-8") : "";
	}

}
