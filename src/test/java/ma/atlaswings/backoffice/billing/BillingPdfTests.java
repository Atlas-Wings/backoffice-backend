package ma.atlaswings.backoffice.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The "A · Panel" PDFs: two issuers, TVA, amount in words, hidden empty rows, cut details, page 2. */
class BillingPdfTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");

	private static final Instant ISSUED = Instant.parse("2026-05-15T10:00:00Z");

	/** The rendered samples are kept here (for a look at the design). */
	private static final Path OUT = Path.of("target", "billing-pdf");

	@Test
	void theWarmUpRendersAReceiptAndAnInvoiceAndCanBeTurnedOff() {
		List<String> made = new ArrayList<>();
		BillingPdf counting = new BillingPdf(ZONE, new BillingIssuers(null, null)) {
			@Override
			public byte[] pdf(Billing.Stored doc) {
				byte[] bytes = super.pdf(doc);
				made.add(doc.type() + ":" + new String(bytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII));
				return bytes;
			}
		};
		new BillingPdfWarmup(counting, true).run();
		assertThat(made).containsExactly("RECEIPT:%PDF-", "INVOICE:%PDF-");
		made.clear();
		new BillingPdfWarmup(counting, false).warm();
		assertThat(made).isEmpty();
	}

	@Test
	void theReceiptIsAProFormaFromTheLlc() throws Exception {
		BillingPdf pdf = new BillingPdf(ZONE, new BillingIssuers(null, null));
		List<Map<String, Object>> lines = new ArrayList<>();
		lines.add(line("Adults × 2", null, "220.00"));
		lines.add(line("Children × 1", null, "55.00"));
		lines.add(line("Pickup", "Marrakech centre", "33.00"));
		lines.add(line("Lunch", "× 3", "66.00"));
		lines.add(line("Golf bag storage (free) — kept at the hotel for the whole stay, with daily cleaning and checks",
				null, "0"));
		lines.add(line("Promo SPRING", null, "-11.00"));
		Text t = render(pdf, doc(Billing.RECEIPT, "R-2026-0042", "CONFIRMED", lines, "363.00", "100.00"), "receipt");

		assertThat(t.pages()).isEqualTo(1);
		assertThat(t.text()).contains("PRO FORMA", "Reçu n° R-2026-0042", "émis le 15/05/2026", "Atlas Wings LLC · USA",
				"Fairway Escapes Ltd", "AW-1042", "TRANSFERT / DÉTAIL",
				"Al Maaden Golf · Morning (08:30)", "– Adults", "Prise en charge – Marrakech centre", "Code promo SPRING",
				"Total HT 330,00 €", "TVA 10 % 33,00 €", "Total TTC 363,00 €", "Déjà payé 100,00 €",
				"Reste à payer 263,00 €", "CONTACTS", "EIN : 00-0000000", "[State of registration]", "Page 1/1");
		// Qté from "× N"; unit price HT = line HT / Qté.
		assertThat(t.text()).contains("100,00 02 200,00 220,00").contains("20,00 03 60,00 66,00");
		// No bank numbers in the repo: no bank box; no TVA column and no amount in words on a receipt.
		assertThat(t.text()).doesNotContain("COORDONNÉES BANCAIRES", "IBAN", "Arrêté", "FACTURE");
		// Long details are cut at 60 characters.
		assertThat(t.text()).contains("Golf bag storage (free)", "…").doesNotContain("daily cleaning");
		assertThat(BillingPdf.cut("x".repeat(80))).hasSize(60).endsWith("…");
		assertThat(BillingPdf.cut("x".repeat(60))).isEqualTo("x".repeat(60));
	}

	@Test
	void theInvoiceIsAFactureFromTheSarlWithTvaAndWords() throws Exception {
		BillingIssuers issuers = new BillingIssuers(null, new BillingIssuers.Sarl(null, "000 TEST RIB 00", null,
				"TESTBIC0", null, "ICE-TEST", null, null, null, null));
		BillingPdf pdf = new BillingPdf(ZONE, issuers);
		Text t = render(pdf, doc(Billing.INVOICE, "F-2026-0007", "CANCELLED",
				List.of(line("Adults × 4", null, "4785.00")), "4785.00", "0"), "invoice");

		assertThat(t.pages()).isEqualTo(1);
		assertThat(t.text()).contains("FACTURE", "Facture n° F-2026-0007", "Atlas Wings SARL AU · Maroc",
				"Réservation annulée", "Total HT 4 350,00 €", "TVA 10 % 435,00 €", "Total TTC 4 785,00 €",
				"Arrêté la présente facture à la somme de :", "Quatre mille sept cent quatre-vingt-cinq euros",
				"COORDONNÉES BANCAIRES", "ATLAS WINGS SARL AU", "Attijariwafa Bank", "RIB 000 TEST RIB 00",
				"BIC / SWIFT TESTBIC0", "ICE : ICE-TEST", "Mhamid Ain Raha", "Page 1/1");
		// The TVA rate per line.
		assertThat(t.text()).contains("1 087,50 04 10 % 4 350,00 4 785,00");
		// Empty settings print nothing (no IBAN row, no IF/RC/TP/CNSS, nothing paid yet).
		assertThat(t.text()).doesNotContain("IBAN", "IF :", "RC :", "CNSS", "Déjà payé", "PRO FORMA");
	}

	@Test
	void aLongDocumentGoesToPageTwoWithItsHeadAndFooter() throws Exception {
		BillingPdf pdf = new BillingPdf(ZONE, new BillingIssuers(null, null));
		List<Map<String, Object>> lines = new ArrayList<>();
		for (int i = 1; i <= 30; i++) {
			lines.add(line("Extra service number " + i + " × 2", null, "22.00"));
		}
		Text t = render(pdf, doc(Billing.INVOICE, "F-2026-0030", "CONFIRMED", lines, "660.00", "0"), "invoice-long");

		assertThat(t.pages()).isEqualTo(2);
		assertThat(t.text()).contains("Page 1/2", "Page 2/2", "Extra service number 1", "Extra service number 30");
		// The table head repeats on page 2; the footer is on both pages.
		assertThat(count(t.text(), "MONTANT TTC")).isEqualTo(2);
		assertThat(count(t.text(), "ATLAS WINGS SARL AU")).isGreaterThanOrEqualTo(2);
		// Every row is whole on one page.
		for (int i = 1; i <= 30; i++) {
			assertThat(t.text()).contains("Extra service number " + i + " ");
		}
	}

	@Test
	void aTransferLegShowsItsFlight() throws Exception {
		// Owner, 2026-12-30: the leg's own flight on the receipt and the invoice; none = no row; a long one is cut.
		BillingPdf pdf = new BillingPdf(ZONE, new BillingIssuers(null, null));
		List<Map<String, Object>> lines = List.of(line("Passengers × 2", null, "60.00"));
		Text with = render(pdf, withFlight(doc(Billing.RECEIPT, "R-2026-0050", "CONFIRMED", lines, "60.00", "0"),
				"AT 805"), "receipt-flight");
		assertThat(with.text()).contains("Vol AT 805", "AW-1042");
		Text invoice = render(pdf, withFlight(doc(Billing.INVOICE, "F-2026-0050", "CONFIRMED", lines, "60.00", "0"),
				"AT 805"), "invoice-flight");
		assertThat(invoice.text()).contains("Vol AT 805");
		Text without = render(pdf, doc(Billing.RECEIPT, "R-2026-0051", "CONFIRMED", lines, "60.00", "0"),
				"receipt-no-flight");
		assertThat(without.text()).doesNotContain("Vol ");
		Text longOne = render(pdf, withFlight(doc(Billing.RECEIPT, "R-2026-0052", "CONFIRMED", lines, "60.00", "0"),
				"<B>AT 805 VIA PARIS AND THEN CASABLANCA</B>"), "receipt-long-flight");
		assertThat(longOne.pages()).isEqualTo(1);
		assertThat(longOne.text()).contains("Vol <B>AT 805 VIA PARIS AND…");
	}

	/** The same document, its trip with this flight (as Billing.snapshot writes it for a transfer). */
	private static Billing.Stored withFlight(Billing.Stored doc, String flight) {
		tools.jackson.databind.node.ObjectNode s = (tools.jackson.databind.node.ObjectNode) doc.snapshot().deepCopy();
		((tools.jackson.databind.node.ObjectNode) s.get("trip")).put("flight", flight);
		return new Billing.Stored(doc.id(), doc.type(), doc.number(), doc.issuedAt(), s, doc.bookingStatus());
	}

	private record Text(int pages, String text) {
	}

	private static Text render(BillingPdf pdf, Billing.Stored doc, String name) throws IOException {
		byte[] bytes = pdf.pdf(doc);
		Files.createDirectories(OUT);
		Files.write(OUT.resolve(name + ".pdf"), bytes);
		try (PDDocument d = Loader.loadPDF(bytes)) {
			String text = new PDFTextStripper().getText(d).replace('\u00a0', ' ').replaceAll("[ \\t]+", " ");
			return new Text(d.getNumberOfPages(), text);
		}
	}

	private static int count(String text, String part) {
		int n = 0;
		for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) {
			n++;
		}
		return n;
	}

	private static Billing.Stored doc(String type, String number, String status, List<Map<String, Object>> lines,
			String total, String paid) {
		Map<String, Object> s = new LinkedHashMap<>();
		s.put("source", "booking");
		s.put("booking", Map.of("id", UUID.randomUUID().toString(), "reference", "AW-1042", "source", "STAFF"));
		s.put("customer", Map.of("name", "Fairway Escapes Ltd", "email", "olivia@example.com", "phone", "+64 21 000 0000"));
		s.put("trip", Map.of("product", "Al Maaden Golf", "option", "Morning", "date", "2026-05-12", "time", "08:30",
				"people", List.of(Map.of("label", "Adults", "count", 2), Map.of("label", "Children", "count", 1))));
		s.put("lines", lines);
		BigDecimal t = new BigDecimal(total);
		BigDecimal p = new BigDecimal(paid);
		s.put("total", t);
		s.put("paid", p);
		s.put("leftToPay", t.subtract(p).max(BigDecimal.ZERO));
		s.put("currency", "EUR");
		return new Billing.Stored(UUID.randomUUID(), type, number, ISSUED,
				JSON.readTree(JSON.writeValueAsString(s)), status);
	}

	private static Map<String, Object> line(String label, String detail, String amount) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("label", label);
		m.put("detail", detail);
		m.put("amount", new BigDecimal(amount));
		return m;
	}

}
