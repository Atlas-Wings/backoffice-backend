package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The two companies that issue billing documents, in ONE place: receipts (R-) come from Atlas Wings LLC (USA), invoices
 * (F-) from Atlas Wings SARL AU (Maroc). Names, contacts and addresses are fixed here; bank numbers and legal IDs come
 * from the server settings ({@code app.billing.*}, env {@code BILLING_*}), empty in the repo: an empty row is not
 * printed. The LLC's legal line keeps placeholders until the owner sends the real values.
 */
@ConfigurationProperties(prefix = "app.billing")
public record BillingIssuers(Llc llc, Sarl sarl) {

	/** The receipt title; it may change (owner). */
	public static final String RECEIPT_TITLE = "PRO FORMA";

	public static final String INVOICE_TITLE = "FACTURE";

	private static final String WEBSITE = "www.atlaswings.ma";

	private static final String EMAIL = "contact@atlaswings.ma";

	private static final String OFFICE = "Mhamid Ain Raha GH 14 C – Mag 10, Marrakech – Maroc";

	public BillingIssuers {
		llc = (llc != null) ? llc : new Llc(null, null, null, null, null, null, null, null);
		sarl = (sarl != null) ? sarl : new Sarl(null, null, null, null, null, null, null, null, null, null);
	}

	/**
	 * Atlas Wings LLC (receipts).
	 * @param vatRate TVA in % (default 10)
	 */
	public record Llc(BigDecimal vatRate, String iban, String bic, String bankAgency, String ein, String state,
			String fileNumber, String address) {
	}

	/**
	 * Atlas Wings SARL AU (invoices).
	 * @param vatRate TVA in % (default 10)
	 */
	public record Sarl(BigDecimal vatRate, String rib, String iban, String bic, String bankAgency, String ice,
			String ifNumber, String rc, String tp, String cnss) {
	}

	/** A label and its value (a printed row). */
	public record Field(String label, String value) {
	}

	/**
	 * One issuer's profile, as the PDF prints it.
	 * @param currency the documents' currency (ISO code). Invoices stay in the booking currency (EUR) until the owner
	 * decides on MAD (with the invoice editor): then this is the one value to switch.
	 * @param bank the bank rows that have a value
	 * @param legal the legal IDs that have a value
	 */
	public record Issuer(String title, String docLabel, String holder, String tagline, String website, String email,
			String phone, String phone2, List<Field> contacts, String currency, BigDecimal vatRate, String bankName,
			List<Field> bank, List<Field> legal, String footerAddress) {

		/** Bank details are printed only with an account number. */
		public boolean hasBank() {
			return this.bank.stream().anyMatch((f) -> f.label().equals("RIB") || f.label().equals("IBAN"));
		}

	}

	public Issuer forType(String type) {
		return Billing.INVOICE.equals(type) ? invoice() : receipt();
	}

	public Issuer receipt() {
		return new Issuer(RECEIPT_TITLE, "Pro forma", "ATLAS WINGS LLC", "Atlas Wings LLC · USA", WEBSITE, EMAIL,
				"06 61 14 86 06", "06 00 31 66 81", contacts(), "EUR", rate(this.llc.vatRate()), "Wise – Atlas Wings LLC",
				fields("IBAN", this.llc.iban(), "BIC / SWIFT", this.llc.bic(), "Agence", this.llc.bankAgency()),
				fields("EIN", or(this.llc.ein(), "00-0000000"), "État", or(this.llc.state(), "[State of registration]"),
						"File n°", or(this.llc.fileNumber(), "[000000]")),
				or(this.llc.address(), "[US registered address – street, city, state, ZIP]") + "  ·  United States");
	}

	public Issuer invoice() {
		return new Issuer(INVOICE_TITLE, "Facture", "ATLAS WINGS SARL AU", "Atlas Wings SARL AU · Maroc", WEBSITE, EMAIL,
				"06 61 14 86 06", "06 00 31 66 81", contacts(), "EUR", rate(this.sarl.vatRate()), "Attijariwafa Bank",
				fields("RIB", this.sarl.rib(), "IBAN", this.sarl.iban(), "BIC / SWIFT", this.sarl.bic(), "Agence",
						this.sarl.bankAgency()),
				fields("ICE", this.sarl.ice(), "IF", this.sarl.ifNumber(), "RC", this.sarl.rc(), "TP", this.sarl.tp(),
						"CNSS", this.sarl.cnss()),
				OFFICE);
	}

	private static List<Field> contacts() {
		return List.of(new Field("Administratif", "+212 6 61 14 86 06"), new Field("Réservation", "+212 6 00 31 66 81"),
				new Field("Site web", WEBSITE), new Field("E-mail", EMAIL), new Field("Adresse", OFFICE));
	}

	private static BigDecimal rate(BigDecimal value) {
		return (value != null && value.signum() >= 0) ? value : BigDecimal.TEN;
	}

	private static String or(String value, String placeholder) {
		return (value != null && !value.isBlank()) ? value.strip() : placeholder;
	}

	private static List<Field> fields(String... kv) {
		List<Field> out = new ArrayList<>();
		for (int i = 0; i < kv.length; i += 2) {
			if (kv[i + 1] != null && !kv[i + 1].isBlank()) {
				out.add(new Field(kv[i], kv[i + 1].strip()));
			}
		}
		return List.copyOf(out);
	}

}
