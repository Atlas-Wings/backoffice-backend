package ma.atlaswings.backoffice.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Billing documents edited after issue (design/billing-edit/contract.md). */
class BillingEditIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private Billing billing;

	@Autowired
	private BillingPdf pdf;

	@Autowired
	private ExchangeRates rates;

	private UUID category;

	private String productId;

	private String optionId;

	private LocalDate day;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.rates.reset();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test billing edit', 99, true, NULL, 'booking', now(), now())""", this.category);
		user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		JsonNode product = JSON.readTree(loggedIn("owner@example.com").post("/api/products", """
				{"name":"Billing tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","privacy":"shared","startTimes":["09:00"],
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}],"faqs":[]}"""
			.formatted(this.category)).body());
		this.productId = product.get("id").asString();
		this.optionId = product.get("options").get(0).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.execute("""
				DO $$ BEGIN PERFORM set_config('billing.allow_delete', 'on', true); DELETE FROM billing_documents; END $$""");
		this.jdbc.update("DELETE FROM billing_counters");
		this.jdbc.update("DELETE FROM exchange_rates");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test billing edit'");
	}

	private String book(Client owner, String name) throws Exception {
		HttpResponse<String> made = owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":2},
				 "customer":{"fullName":"%s","phone":"+33 6 12 34 56 78"}}"""
			.formatted(this.productId, this.optionId, this.day, name));
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		return JSON.readTree(made.body()).get("id").asString();
	}

	private String invoice(Client owner, String bookingId) throws Exception {
		HttpResponse<String> made = owner.post("/api/bookings/" + bookingId + "/invoice", "{}");
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		return JSON.readTree(made.body()).get("id").asString();
	}

	private static int year() {
		return LocalDate.now(ZoneId.of("Africa/Casablanca")).getYear();
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static String body(int version, String number, String currency, String lines, String tax,
			String exchange) {
		return """
				{"version":%d,"number":"%s",
				 "client":{"name":" Emma Laurent ","company":"Laurent SARL","address":"12 rue de la Paix\\nParis",
				           "taxId":"ICE 001234567000089","email":"emma@example.com","phone":"+33612345678"},
				 "currency":"%s","lines":%s,"tax":%s,"notes":"Paid by bank transfer.","exchange":%s}"""
			.formatted(version, number, currency, lines, tax, exchange);
	}

	@Test
	void theOwnerEditsAnInvoiceAndEveryChangeIsKept() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String bookingId = book(owner, "Emma Laurent");
		String id = invoice(owner, bookingId);
		String path = "/api/billing/documents/" + id;

		// As issued: version 1, the snapshot's lines, the issuer's TVA included.
		JsonNode issued = ok(owner.get(path));
		assertThat(issued.get("version").asInt()).isEqualTo(1);
		assertThat(issued.get("edited").asBoolean()).isFalse();
		JsonNode doc = issued.get("document");
		assertThat(doc.get("number").asString()).isEqualTo("F-" + year() + "-0001");
		assertThat(doc.get("lines").get(0).get("label").asString()).isEqualTo("Billing tour · Morning (09:00) – Traveler");
		assertThat(doc.get("lines").get(0).get("quantity").decimalValue()).isEqualByComparingTo("2");
		assertThat(doc.get("lines").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("20");
		assertThat(doc.get("tax").get("mode").asString()).isEqualTo("INCLUDED");
		assertThat(doc.get("lines").get(0).get("taxRate").decimalValue()).isEqualByComparingTo("10");
		assertThat(issued.get("totals").get("ttc").decimalValue()).isEqualByComparingTo("40");
		assertThat(issued.get("totals").get("tva").decimalValue()).isEqualByComparingTo("3.64");
		assertThat(issued.get("totals").get("amountInWords").asString()).isEqualTo("Quarante euros");

		// Edited: a new number, the client, TVA 20 % on top, a second line, notes.
		String lines = """
				[{"label":"Ourika valley – Adult","quantity":2,"unitPrice":20},
				 {"label":"Lunch","quantity":1.5,"unitPrice":10}]""";
		JsonNode edited = ok(owner.put(path, body(1, "F-" + year() + "-0100", "EUR", lines,
				"{\"rate\":20,\"mode\":\"ADDED\"}", "null")));
		assertThat(edited.get("version").asInt()).isEqualTo(2);
		assertThat(edited.get("edited").asBoolean()).isTrue();
		assertThat(edited.get("number").asString()).isEqualTo("F-" + year() + "-0100");
		assertThat(edited.get("document").get("client").get("name").asString()).isEqualTo("Emma Laurent");
		JsonNode t = edited.get("totals");
		assertThat(t.get("ht").decimalValue()).isEqualByComparingTo("55");
		assertThat(t.get("tva").decimalValue()).isEqualByComparingTo("11");
		assertThat(t.get("ttc").decimalValue()).isEqualByComparingTo("66");
		assertThat(t.get("amountInWords").asString()).isEqualTo("Soixante-six euros");
		// The older fields follow the edit.
		assertThat(edited.get("total").decimalValue()).isEqualByComparingTo("66");
		assertThat(edited.get("taxRate").decimalValue()).isEqualByComparingTo("20");
		assertThat(edited.get("customer").get("address").asString()).isEqualTo("12 rue de la Paix\nParis");
		// The booking and the Billing page show the new number.
		assertThat(ok(owner.get("/api/bookings/" + bookingId)).get("billing").get("invoice").get("number").asString())
			.isEqualTo("F-" + year() + "-0100");
		assertThat(ok(owner.get("/api/billing?search=0100")).get("items").size()).isEqualTo(1);

		// History and the action log.
		JsonNode history = ok(owner.get(path + "/history")).get("items");
		assertThat(history.size()).isEqualTo(1);
		assertThat(history.get(0).get("version").asInt()).isEqualTo(2);
		assertThat(history.get(0).get("by").get("name").isNull()).isFalse();
		assertThat(history.get(0).get("changes").toString()).contains("\"field\":\"number\"",
				"\"field\":\"client.company\"", "\"field\":\"lines\"", "\"field\":\"tax.rate\"", "\"field\":\"tax.mode\"",
				"\"after\":\"ADDED\"", "\"field\":\"notes\"");
		assertThat(this.jdbc.queryForObject("""
				SELECT count(*) FROM audit_log WHERE action = 'BILLING_DOCUMENT_EDITED' AND target_id = ?
				  AND new_value ->> 'tax.mode' = 'ADDED'""", Integer.class, id)).isEqualTo(1);
		// The original stays as issued; the history is never changed.
		assertThat(this.jdbc.queryForObject("SELECT number FROM billing_documents WHERE id = ?::uuid", String.class, id))
			.isEqualTo("F-" + year() + "-0001");
		assertThatThrownBy(() -> this.jdbc.update("DELETE FROM billing_document_changes"))
			.hasMessageContaining("never changed or deleted");

		// The same again: nothing new. An old version: 409.
		assertThat(ok(owner.put(path, body(2, "F-" + year() + "-0100", "EUR", lines, "{\"rate\":20,\"mode\":\"ADDED\"}",
				"null"))).get("version").asInt()).isEqualTo(2);
		HttpResponse<String> late = owner.put(path, body(1, "F-" + year() + "-0100", "EUR", lines,
				"{\"rate\":10,\"mode\":\"ADDED\"}", "null"));
		assertThat(late.statusCode()).isEqualTo(409);
		assertThat(late.body()).contains("version_conflict");

		// The PDF prints the edit.
		String html = this.pdf.html(this.billing.stored(UUID.fromString(id)));
		assertThat(html).contains("F-" + year() + "-0100", "Laurent SARL", "12 rue de la Paix, Paris",
				"ICE 001234567000089", "TVA 20\u00a0%", "Paid by bank transfer.", "Soixante-six euros", "1,5");
		assertThat(owner.get(path + "/pdf").statusCode()).isEqualTo(200);
		shot(this.pdf.pdf(this.billing.stored(UUID.fromString(id))), "invoice-edited.png");

		// Only the owner edits.
		HttpResponse<String> manager = loggedIn("manager@example.com").put(path, body(2, "F-1", "EUR", lines,
				"{\"rate\":20,\"mode\":\"ADDED\"}", "null"));
		assertThat(manager.statusCode()).isEqualTo(403);
	}

	/** Page 1 as a picture in target/billing-shots (to look at the totals by eye). */
	private static void shot(byte[] pdfBytes, String name) throws Exception {
		java.io.File dir = new java.io.File("target/billing-shots");
		dir.mkdirs();
		try (org.apache.pdfbox.pdmodel.PDDocument d = org.apache.pdfbox.Loader.loadPDF(pdfBytes)) {
			javax.imageio.ImageIO.write(new org.apache.pdfbox.rendering.PDFRenderer(d).renderImageWithDPI(0, 130), "png",
					new java.io.File(dir, name));
		}
	}

	@Test
	void eachLineHasItsOwnTvaRate() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = invoice(owner, book(owner, "Emma Laurent"));
		String path = "/api/billing/documents/" + id;
		// TVA on top: 40 at 10 % and 15 at 20 %; a line without a rate takes the document's default (20).
		JsonNode added = ok(owner.put(path, body(1, "F-" + year() + "-0001", "EUR", """
				[{"label":"Tour","quantity":2,"unitPrice":20,"taxRate":10},
				 {"label":"Lunch","quantity":1.5,"unitPrice":10,"taxRate":20},
				 {"label":"Water","quantity":1,"unitPrice":5}]""", "{\"rate\":20,\"mode\":\"ADDED\"}", "null")));
		JsonNode t = added.get("totals");
		assertThat(t.get("ht").decimalValue()).isEqualByComparingTo("60");
		assertThat(t.get("tva").decimalValue()).isEqualByComparingTo("8");
		assertThat(t.get("ttc").decimalValue()).isEqualByComparingTo("68");
		assertThat(t.get("taxes").size()).isEqualTo(2);
		assertThat(t.get("taxes").get(0).get("rate").decimalValue()).isEqualByComparingTo("10");
		assertThat(t.get("taxes").get(0).get("base").decimalValue()).isEqualByComparingTo("40");
		assertThat(t.get("taxes").get(0).get("amount").decimalValue()).isEqualByComparingTo("4");
		assertThat(t.get("taxes").get(1).get("rate").decimalValue()).isEqualByComparingTo("20");
		assertThat(t.get("taxes").get(1).get("base").decimalValue()).isEqualByComparingTo("20");
		assertThat(t.get("taxes").get(1).get("amount").decimalValue()).isEqualByComparingTo("4");
		assertThat(added.get("document").get("lines").get(2).get("taxRate").decimalValue()).isEqualByComparingTo("20");
		assertThat(added.get("document").get("lines").get(2).get("taxMode").asString()).isEqualTo("ADDED");
		// Several rates: the older single taxRate field is null.
		assertThat(added.get("taxRate").isNull()).isTrue();
		assertThat(added.get("total").decimalValue()).isEqualByComparingTo("68");
		String html = this.pdf.html(this.billing.stored(UUID.fromString(id)));
		assertThat(html).contains("TVA 10\u00a0%", "TVA 20\u00a0%", "Soixante-huit euros");
		shot(this.pdf.pdf(this.billing.stored(UUID.fromString(id))), "invoice-two-rates.png");
		// TVA included: per rate, HT = TTC x 100 / (100 + rate).
		JsonNode included = ok(owner.put(path, body(2, "F-" + year() + "-0001", "EUR", """
				[{"label":"Tour","quantity":1,"unitPrice":110,"taxRate":10},
				 {"label":"Lunch","quantity":1,"unitPrice":120,"taxRate":20}]""", "{\"rate\":10,\"mode\":\"INCLUDED\"}",
				"null")));
		assertThat(included.get("totals").get("ht").decimalValue()).isEqualByComparingTo("200");
		assertThat(included.get("totals").get("tva").decimalValue()).isEqualByComparingTo("30");
		assertThat(included.get("totals").get("ttc").decimalValue()).isEqualByComparingTo("230");
		// Each line its own mode: 100 TVA included and 100 TVA on top, both at 20 %: one TVA row.
		JsonNode mixed = ok(owner.put(path, body(3, "F-" + year() + "-0001", "EUR", """
				[{"label":"Tour","quantity":1,"unitPrice":100,"taxRate":20,"taxMode":"INCLUDED"},
				 {"label":"Lunch","quantity":1,"unitPrice":100,"taxRate":20,"taxMode":"ADDED"}]""",
				"{\"rate\":20,\"mode\":\"INCLUDED\"}", "null")));
		JsonNode m = mixed.get("totals");
		assertThat(m.get("ht").decimalValue()).isEqualByComparingTo("183.33");
		assertThat(m.get("tva").decimalValue()).isEqualByComparingTo("36.67");
		assertThat(m.get("ttc").decimalValue()).isEqualByComparingTo("220");
		assertThat(m.get("taxes").size()).isEqualTo(1);
		assertThat(mixed.get("document").get("lines").get(0).get("total").decimalValue()).isEqualByComparingTo("100");
		assertThat(mixed.get("document").get("lines").get(1).get("total").decimalValue()).isEqualByComparingTo("120");
		// History keeps the line rates.
		assertThat(ok(owner.get(path + "/history")).get("items").get(0).get("changes").toString()).contains("\"taxRate\"");
		// The check.
		assertThat(owner.put(path, body(4, "F-" + year() + "-0001", "EUR",
				"[{\"label\":\"Tour\",\"quantity\":1,\"unitPrice\":10,\"taxRate\":100.001,\"taxMode\":\"BOTH\"}]",
				"{\"rate\":10,\"mode\":\"INCLUDED\"}", "null")).body())
			.contains("lines[0].taxRate: 0 to 100, 2 decimals at most", "lines[0].taxMode: INCLUDED or ADDED");
	}

	@Test
	void theMigrationCopiesTheDocumentRateOntoEachLine() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = invoice(owner, book(owner, "Emma Laurent"));
		// An edited document as stored before rates per line.
		this.jdbc.update("""
				INSERT INTO billing_document_current (document_id, type, number, version, data, updated_at, updated_by)
				VALUES (?::uuid, 'INVOICE', 'F-OLD-1', 2, ?::jsonb, now(), NULL)""", id, """
				{"number":"F-OLD-1","client":{"name":"Old"},"currency":"EUR",
				 "lines":[{"label":"A","quantity":1,"unitPrice":100,"unitPriceEur":100},
				          {"label":"B","quantity":2,"unitPrice":10,"unitPriceEur":10,"taxRate":7}],
				 "tax":{"rate":20,"mode":"ADDED"},"notes":null,"exchange":null}""");
		String sql = new String(new org.springframework.core.io.ClassPathResource(
				"db/migration/V81__billing_line_tax_rates.sql").getInputStream().readAllBytes(),
				java.nio.charset.StandardCharsets.UTF_8);
		this.jdbc.execute(sql);
		JsonNode lines = ok(owner.get("/api/billing/documents/" + id)).get("document").get("lines");
		assertThat(lines.get(0).get("label").asString()).isEqualTo("A");
		assertThat(lines.get(0).get("taxRate").decimalValue()).isEqualByComparingTo("20");
		assertThat(lines.get(1).get("taxRate").decimalValue()).isEqualByComparingTo("7");
		assertThat(lines.get(0).get("taxMode").asString()).isEqualTo("ADDED");
		assertThat(this.jdbc.queryForObject(
				"SELECT data -> 'lines' -> 1 ->> 'taxMode' FROM billing_document_current WHERE document_id = ?::uuid",
				String.class, id)).isEqualTo("ADDED");
	}

	@Test
	void numbersStayUniqueInTheirSeries() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String first = invoice(owner, book(owner, "Anna Alpha"));
		String second = invoice(owner, book(owner, "Ben Beta"));
		String lines = "[{\"label\":\"Tour\",\"quantity\":1,\"unitPrice\":40}]";
		String tax = "{\"rate\":10,\"mode\":\"INCLUDED\"}";
		HttpResponse<String> taken = owner.put("/api/billing/documents/" + second,
				body(1, "F-" + year() + "-0001", "EUR", lines, tax, "null"));
		assertThat(taken.statusCode()).isEqualTo(400);
		assertThat(taken.body()).contains("number: already used by another invoice");
		// The next number of the counter, taken by an edit, is skipped when the next invoice is made.
		ok(owner.put("/api/billing/documents/" + first, body(1, "F-" + year() + "-0003", "EUR", lines, tax, "null")));
		String third = invoice(owner, book(owner, "Cleo Gamma"));
		assertThat(ok(owner.get("/api/billing/documents/" + third)).get("number").asString())
			.isEqualTo("F-" + year() + "-0004");
		// The old number is free again in the series; another series may use any number.
		ok(owner.put("/api/billing/documents/" + second, body(1, "F-" + year() + "-0001", "EUR", lines, tax, "null")));
		String receipt = ok(owner.get("/api/bookings/" + this.jdbc.queryForObject(
				"SELECT booking_id FROM billing_documents WHERE id = ?::uuid", String.class, second))).get("billing")
			.get("receipt").get("id").asString();
		ok(owner.put("/api/billing/documents/" + receipt, body(1, "F-" + year() + "-0001", "EUR", lines, tax, "null")));

		// The checks.
		HttpResponse<String> bad = owner.put("/api/billing/documents/" + third, """
				{"version":1,"number":"no spaces!","client":{"email":"nope","address":"%s"},"currency":"USD",
				 "lines":[{"label":" ","quantity":0,"unitPrice":1.234}],"tax":{"rate":100.5,"mode":"ON_TOP"},
				 "notes":null,"exchange":null}""".formatted("x".repeat(301)));
		assertThat(bad.statusCode()).isEqualTo(400);
		assertThat(bad.body()).contains("number: 1 to 20 letters, digits, - / or .", "client.email: not a valid email",
				"client.address: 300 characters at most", "currency: EUR or MAD", "lines[0].label: 1 to 200 characters",
				"lines[0].quantity: more than 0, at most 9999, 2 decimals",
				"lines[0].unitPrice: -1000000 to 1000000, 2 decimals at most", "tax.rate: 0 to 100, 2 decimals at most",
				"tax.mode: INCLUDED or ADDED");
		assertThat(owner.put("/api/billing/documents/" + third, body(1, "X-1", "EUR", "[]", tax, "null")).body())
			.contains("lines: 1 to 50 lines");
		assertThat(owner.put("/api/billing/documents/" + UUID.randomUUID(), body(1, "X-1", "EUR", lines, tax, "null"))
			.statusCode()).isEqualTo(404);
	}

	@Test
	void madAmountsComeFromTheDailyRateATypedRateOrTypedPrices() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = invoice(owner, book(owner, "Emma Laurent"));
		String path = "/api/billing/documents/" + id;
		String lines = "[{\"label\":\"Tour\",\"quantity\":2,\"unitPrice\":20,\"unitPriceEur\":20}]";
		String tax = "{\"rate\":10,\"mode\":\"INCLUDED\"}";

		// No rate stored (and the outside source is off in tests): AUTO is refused, the endpoint says 503.
		assertThat(owner.get("/api/billing/exchange-rate").statusCode()).isEqualTo(503);
		assertThat(owner.put(path, body(1, "F-" + year() + "-0001", "MAD", lines, tax, "{\"mode\":\"AUTO\"}")).body())
			.contains("exchange.mode: no daily rate is available; type the rate (RATE)");
		assertThat(owner.put(path, body(1, "F-" + year() + "-0001", "MAD", lines, tax, "null")).body())
			.contains("exchange: required for MAD");

		// Today's rate: AUTO converts the EUR prices.
		this.jdbc.update("""
				INSERT INTO exchange_rates (base, quote, rate_date, rate, source, fetched_at)
				VALUES ('EUR', 'MAD', current_date, 11, 'open.er-api.com', now())""");
		JsonNode rate = ok(owner.get("/api/billing/exchange-rate?from=EUR&to=MAD"));
		assertThat(rate.get("rate").decimalValue()).isEqualByComparingTo("11");
		assertThat(rate.get("stale").asBoolean()).isFalse();
		assertThat(rate.get("attribution").get("text").asString()).isEqualTo("Rates By Exchange Rate API");
		JsonNode auto = ok(owner.put(path, body(1, "F-" + year() + "-0001", "MAD", lines, tax, "{\"mode\":\"AUTO\"}")));
		JsonNode d = auto.get("document");
		assertThat(d.get("lines").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("220");
		assertThat(d.get("exchange").get("source").asString()).isEqualTo("open.er-api.com");
		assertThat(d.get("exchange").get("manual").asBoolean()).isFalse();
		assertThat(auto.get("totals").get("ttc").decimalValue()).isEqualByComparingTo("440");
		assertThat(auto.get("totals").get("amountInWords").asString()).isEqualTo("Quatre cent quarante dirhams");
		assertThat(auto.get("currency").asString()).isEqualTo("MAD");

		// A typed rate.
		JsonNode typed = ok(owner.put(path, body(2, "F-" + year() + "-0001", "MAD", lines, tax,
				"{\"mode\":\"RATE\",\"rate\":10.5}")));
		assertThat(typed.get("document").get("lines").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("210");
		assertThat(typed.get("document").get("exchange").get("manual").asBoolean()).isTrue();
		assertThat(typed.get("document").get("exchange").get("source").asString()).isEqualTo("manual");

		// Typed MAD prices: kept; the rate is what they make of the EUR prices.
		JsonNode manual = ok(owner.put(path, body(3, "F-" + year() + "-0001", "MAD",
				"[{\"label\":\"Tour\",\"quantity\":2,\"unitPrice\":300,\"unitPriceEur\":20}]", tax,
				"{\"mode\":\"MANUAL\"}")));
		assertThat(manual.get("document").get("lines").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("300");
		assertThat(manual.get("document").get("exchange").get("rate").decimalValue()).isEqualByComparingTo("15");
		String html = this.pdf.html(this.billing.stored(UUID.fromString(id)));
		assertThat(html).contains("Taux de change : 1 EUR = 15\u00a0MAD (taux manuel", "600,00\u00a0MAD",
				"Six cents dirhams");

		// Only yesterday's rate: given, but stale.
		this.jdbc.update("DELETE FROM exchange_rates");
		this.jdbc.update("""
				INSERT INTO exchange_rates (base, quote, rate_date, rate, source, fetched_at)
				VALUES ('EUR', 'MAD', current_date - 1, 10.9, 'open.er-api.com', now() - interval '1 day')""");
		JsonNode stale = ok(owner.get("/api/billing/exchange-rate"));
		assertThat(stale.get("stale").asBoolean()).isTrue();
		assertThat(stale.get("message").asString()).contains("Today's rate could not be fetched");
	}

	@Test
	void theRateSourcesAreReadAsDocumented() {
		JsonNode open = JSON.readTree("""
				{"result":"success","time_last_update_unix":1798243351,"base_code":"EUR","rates":{"EUR":1,"MAD":11.013699}}""");
		ExchangeRates.Fetched a = HttpRateSource.openErApi(open, "MAD").orElseThrow();
		assertThat(a.rate()).isEqualByComparingTo("11.013699");
		assertThat(a.rateDate()).isEqualTo(LocalDate.of(2026, 12, 26));
		assertThat(a.source()).isEqualTo("open.er-api.com");
		assertThat(HttpRateSource.openErApi(JSON.readTree("{\"result\":\"error\"}"), "MAD")).isEmpty();
	}

	@Test
	void theDailyRateIsAskedOnceAndTheLastOneKeptWhenTheSourceFails() {
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		java.util.concurrent.atomic.AtomicBoolean up = new java.util.concurrent.atomic.AtomicBoolean(true);
		ExchangeRates.RateSource fake = (quote) -> {
			calls.incrementAndGet();
			return up.get() ? java.util.Optional.of(new ExchangeRates.Fetched(new java.math.BigDecimal("11.5"),
					LocalDate.now(), "open.er-api.com")) : java.util.Optional.empty();
		};
		ExchangeRates live = new ExchangeRates(this.jdbc, java.time.Clock.systemUTC(), "Africa/Casablanca", fake, true);
		ExchangeRates.Rate first = live.eurToMad().orElseThrow();
		assertThat(first.rate()).isEqualByComparingTo("11.5");
		assertThat(first.stale()).isFalse();
		// The same day: read from the table, not asked again.
		assertThat(live.eurToMad().orElseThrow().rate()).isEqualByComparingTo("11.5");
		assertThat(calls.get()).isEqualTo(1);
		// A new day and the source is down: yesterday's rate, stale.
		this.jdbc.update("UPDATE exchange_rates SET fetched_at = now() - interval '1 day', rate_date = current_date - 1");
		up.set(false);
		ExchangeRates.Rate stale = live.eurToMad().orElseThrow();
		assertThat(stale.stale()).isTrue();
		assertThat(stale.rate()).isEqualByComparingTo("11.5");
		assertThat(calls.get()).isEqualTo(2);
		// Not asked again within the hour.
		live.eurToMad();
		assertThat(calls.get()).isEqualTo(2);
	}

}
