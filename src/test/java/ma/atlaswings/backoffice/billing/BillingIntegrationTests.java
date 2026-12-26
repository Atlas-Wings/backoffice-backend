package ma.atlaswings.backoffice.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Batch 23: receipts (automatic) and invoices (owner), gap-free numbers, snapshots, PDFs. */
class BillingIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private UUID category;

	private String productId;

	private String optionId;

	private LocalDate day;

	private User manager;

	@BeforeEach
	void setUp() throws Exception {
		clean();
		this.day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(10);
		this.category = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, booking_form_key, created_at, updated_at)
				VALUES (?, 'Test billing', 99, true, NULL, 'booking', now(), now())""", this.category);
		user("owner@example.com", Role.OWNER);
		this.manager = user("manager@example.com", Role.MANAGER);
		JsonNode product = created(loggedIn("owner@example.com").post("/api/products", """
				{"name":"Billing tour","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99}],
				 "options":[{"name":"Morning","tier":"CLASSIC","privacy":"shared","startTimes":["09:00"],
				             "people":{"mode":"travelers"},"prices":[{"peopleType":"traveler","price":20}],
				             "capacity":{"minPeople":1,"maxPeople":10,"seatsPerDay":40}}],"faqs":[]}"""
			.formatted(this.category)));
		this.productId = product.get("id").asString();
		this.optionId = product.get("options").get(0).get("id").asString();
	}

	@AfterEach
	void clean() {
		this.jdbc.execute("""
				DO $$ BEGIN PERFORM set_config('billing.allow_delete', 'on', true); DELETE FROM billing_documents; END $$""");
		this.jdbc.update("DELETE FROM billing_counters");
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products WHERE system_key IS NULL");
		this.jdbc.update("DELETE FROM categories WHERE name = 'Test billing'");
	}

	private String book(Client owner, int people, String name) throws Exception {
		return created(owner.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":%d},
				 "customer":{"fullName":"%s","phone":"+33 6 12 34 56 78"}}"""
			.formatted(this.productId, this.optionId, this.day, people, name))).get("id").asString();
	}

	private int year() {
		return LocalDate.now(ZoneId.of("Africa/Casablanca")).getYear();
	}

	@Test
	void everyBookingGetsAReceiptAndTheOwnerAnInvoiceOnDemand() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String first = book(owner, 2, "Emma Laurent");
		String second = book(owner, 3, "Noah Smith");
		JsonNode booking = ok(owner.get("/api/bookings/" + first));
		assertThat(booking.get("billing").get("receipt").get("number").asString()).isEqualTo("R-" + year() + "-0001");
		assertThat(booking.get("billing").get("invoice").isNull()).isTrue();
		assertThat(ok(owner.get("/api/bookings/" + second)).get("billing").get("receipt").get("number").asString())
			.isEqualTo("R-" + year() + "-0002");

		// The invoice: its own counter; one per booking.
		HttpResponse<String> made = owner.post("/api/bookings/" + second + "/invoice", "{}");
		assertThat(made.statusCode()).as(made.body()).isEqualTo(201);
		assertThat(JSON.readTree(made.body()).get("number").asString()).isEqualTo("F-" + year() + "-0001");
		HttpResponse<String> again = owner.post("/api/bookings/" + second + "/invoice", "{}");
		assertThat(again.statusCode()).isEqualTo(409);
		assertThat(again.body()).contains("invoice_exists", "F-" + year() + "-0001");
		assertThat(owner.post("/api/bookings/" + UUID.randomUUID() + "/invoice", "{}").statusCode()).isEqualTo(404);

		// The list: one row per booking, the filters.
		JsonNode page = ok(owner.get("/api/billing"));
		assertThat(page.get("totalItems").asLong()).isEqualTo(2);
		assertThat(page.get("counts").get("withInvoice").asLong()).isEqualTo(1);
		assertThat(page.get("counts").get("withoutInvoice").asLong()).isEqualTo(1);
		assertThat(page.get("items").get(0).get("booking").get("customerName").asString()).isEqualTo("Noah Smith");
		assertThat(page.get("items").get(0).get("invoice").get("number").asString()).isEqualTo("F-" + year() + "-0001");
		assertThat(ok(owner.get("/api/billing?hasInvoice=false")).get("items").get(0).get("booking").get("customerName")
			.asString()).isEqualTo("Emma Laurent");
		assertThat(ok(owner.get("/api/billing?search=F-" + year())).get("totalItems").asLong()).isEqualTo(1);
		assertThat(ok(owner.get("/api/billing?search=emma")).get("totalItems").asLong()).isEqualTo(1);
		String today = LocalDate.now(ZoneId.of("Africa/Casablanca")).toString();
		assertThat(ok(owner.get("/api/billing?from=" + today + "&to=" + today)).get("totalItems").asLong()).isEqualTo(2);
		assertThat(ok(owner.get("/api/billing?dateField=trip&from=" + this.day.plusDays(1))).get("totalItems").asLong())
			.isZero();
		assertThat(owner.get("/api/billing?dateField=paid").statusCode()).isEqualTo(400);
		assertThat(owner.get("/api/billing?dateField=paid").body()).contains("dateField: issued, invoiceIssued or trip");
		// The invoice's issue date: only the booking with an invoice.
		JsonNode invoiced = ok(owner.get("/api/billing?dateField=invoiceIssued&from=" + today + "&to=" + today));
		assertThat(invoiced.get("totalItems").asLong()).isEqualTo(1);
		assertThat(invoiced.get("items").get(0).get("invoice").get("number").asString()).isEqualTo("F-" + year() + "-0001");
		assertThat(ok(owner.get("/api/billing?dateField=invoiceIssued&from=" + LocalDate.parse(today).plusDays(1)))
			.get("totalItems").asLong()).isZero();
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'BILLING_INVOICE_CREATED' "
				+ "AND target_id = ?", Integer.class, second)).isEqualTo(1);
	}

	@Test
	void aDocumentIsASnapshotAndAPdfAndNeverChanges() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = book(owner, 2, "Emma Laurent");
		JsonNode receipt = ok(owner.get("/api/bookings/" + id)).get("billing").get("receipt");
		String docId = receipt.get("id").asString();
		// The booking changes: the receipt keeps what it was.
		ok(owner.put("/api/bookings/" + id, """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"09:00","people":{"traveler":4},
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}"""
			.formatted(this.productId, this.optionId, this.day)));
		JsonNode snapshot = JSON.readTree(this.jdbc.queryForObject(
				"SELECT snapshot::text FROM billing_documents WHERE id = ?::uuid", String.class, docId));
		assertThat(snapshot.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(snapshot.get("lines").get(0).get("label").asString()).isEqualTo("Traveler × 2");
		assertThat(snapshot.get("customer").get("name").asString()).isEqualTo("Emma Laurent");

		// The PDF: inline, or a download named by its number.
		HttpResponse<byte[]> pdf = owner.getBytes("/api/billing/documents/" + docId + "/pdf");
		assertThat(pdf.statusCode()).isEqualTo(200);
		assertThat(pdf.headers().firstValue("Content-Type").orElse("")).startsWith("application/pdf");
		assertThat(new String(pdf.body(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
		assertThat(pdf.headers().firstValue("Content-Disposition").orElse("")).startsWith("inline")
			.contains("R-" + year() + "-0001.pdf");
		assertThat(owner.getBytes("/api/billing/documents/" + docId + "/pdf?download=1").headers()
			.firstValue("Content-Disposition").orElse("")).startsWith("attachment");
		assertThat(owner.getBytes("/api/billing/documents/" + UUID.randomUUID() + "/pdf").statusCode()).isEqualTo(404);
		// A name Helvetica can't draw does not break it.
		this.jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE id = ?::uuid", id);
		String arabic = book(owner, 1, "محمد علي");
		String arabicDoc = ok(owner.get("/api/bookings/" + arabic)).get("billing").get("receipt").get("id").asString();
		assertThat(owner.getBytes("/api/billing/documents/" + arabicDoc + "/pdf").statusCode()).isEqualTo(200);
		assertThat(owner.getBytes("/api/billing/documents/" + docId + "/pdf").statusCode()).isEqualTo(200);

		// Never changed or deleted.
		assertThatThrownBy(() -> this.jdbc.update("UPDATE billing_documents SET number = 'X' WHERE id = ?::uuid", docId))
			.hasMessageContaining("never changed or deleted");
		assertThatThrownBy(() -> this.jdbc.update("DELETE FROM billing_documents WHERE id = ?::uuid", docId))
			.hasMessageContaining("never changed or deleted");
	}

	@Test
	void aDocumentShowsItsStoredSnapshotAsDetails() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = book(owner, 2, "Emma Laurent");
		String docId = ok(owner.get("/api/bookings/" + id)).get("billing").get("receipt").get("id").asString();
		// Changed after issue: the details keep the snapshot; only booking.status is live.
		this.jdbc.update("UPDATE bookings SET customer_name = 'Someone Else', status = 'CANCELLED' WHERE id = ?::uuid", id);
		JsonNode d = ok(owner.get("/api/billing/documents/" + docId));
		assertThat(d.get("type").asString()).isEqualTo("RECEIPT");
		assertThat(d.get("number").asString()).isEqualTo("R-" + year() + "-0001");
		assertThat(d.get("issuedBy").get("name").isNull()).isFalse();
		assertThat(d.get("booking").get("id").asString()).isEqualTo(id);
		assertThat(d.get("booking").get("status").asString()).isEqualTo("CANCELLED");
		assertThat(d.get("customer").get("name").asString()).isEqualTo("Emma Laurent");
		assertThat(d.get("customer").get("address").isNull()).isTrue();
		assertThat(d.get("issuer").isNull()).isTrue();
		assertThat(d.get("trip").get("product").asString()).isEqualTo("Billing tour");
		assertThat(d.get("trip").get("date").asString()).isEqualTo(this.day.toString());
		assertThat(d.get("trip").get("people").get(0).get("count").asInt()).isEqualTo(2);
		JsonNode line = d.get("lines").get(0);
		assertThat(line.get("label").asString()).isEqualTo("Traveler");
		assertThat(line.get("quantity").asInt()).isEqualTo(2);
		assertThat(line.get("unitPrice").decimalValue()).isEqualByComparingTo("20");
		assertThat(line.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(d.get("subtotal").decimalValue()).isEqualByComparingTo("40");
		assertThat(d.get("discount").isNull()).isTrue();
		assertThat(d.get("currency").asString()).isEqualTo("EUR");
		assertThat(d.get("taxRate").decimalValue()).isEqualByComparingTo("10");
		assertThat(d.get("tax").decimalValue()).isEqualByComparingTo("3.64");
		assertThat(d.get("total").decimalValue()).isEqualByComparingTo("40");
		assertThat(d.get("paid").decimalValue()).isEqualByComparingTo("0");
		assertThat(d.get("due").decimalValue()).isEqualByComparingTo("40");
		assertThat(d.get("payments").size()).isZero();
		assertThat(owner.get("/api/billing/documents/" + UUID.randomUUID()).body()).contains("document_not_found");

		// A snapshot with a promo, a "× N" detail and its own fields (as a future draft may store them); its booking is gone.
		UUID other = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO billing_documents (id, type, number, year, seq, booking_id, issued_at, issued_by, snapshot)
				VALUES (?, 'INVOICE', 'F-2000-0001', 2000, 1, ?, now(), NULL, ?::jsonb)""", other, UUID.randomUUID(), """
				{"source":"booking","booking":{"reference":"AW-OLD"},"brand":null,
				 "customer":{"name":"Old","email":null,"phone":null,"address":"1 rue X","country":"FR"},
				 "issuer":{"name":"Atlas Wings SARL AU"},"taxRate":20,
				 "trip":{"product":"Transfer","option":null,"date":"2000-01-02","time":null,"people":[]},
				 "lines":[{"label":"Water","detail":"× 3","amount":9},{"label":"Promo SPRING","detail":null,"amount":-4}],
				 "total":5,"paid":5,"leftToPay":0,"currency":"MAD",
				 "payments":[{"at":"2000-01-01T10:00:00Z","method":"CASH","amount":5}]}""");
		JsonNode o = ok(owner.get("/api/billing/documents/" + other));
		assertThat(o.get("booking").get("status").isNull()).isTrue();
		assertThat(o.get("issuedBy").isNull()).isTrue();
		assertThat(o.get("issuer").get("name").asString()).isEqualTo("Atlas Wings SARL AU");
		assertThat(o.get("customer").get("country").asString()).isEqualTo("FR");
		assertThat(o.get("lines").size()).isEqualTo(1);
		assertThat(o.get("lines").get(0).get("quantity").asInt()).isEqualTo(3);
		assertThat(o.get("lines").get(0).get("detail").isNull()).isTrue();
		assertThat(o.get("lines").get(0).get("unitPrice").decimalValue()).isEqualByComparingTo("3");
		assertThat(o.get("subtotal").decimalValue()).isEqualByComparingTo("9");
		assertThat(o.get("discount").get("code").asString()).isEqualTo("SPRING");
		assertThat(o.get("discount").get("amount").decimalValue()).isEqualByComparingTo("4");
		assertThat(o.get("taxRate").decimalValue()).isEqualByComparingTo("20");
		assertThat(o.get("tax").decimalValue()).isEqualByComparingTo("0.83");
		assertThat(o.get("currency").asString()).isEqualTo("MAD");
		assertThat(o.get("payments").get(0).get("method").asString()).isEqualTo("CASH");
	}

	@Test
	void numbersAreGapFreeUnderConcurrencyAndPerTypeAndYear() throws Exception {
		Client owner = loggedIn("owner@example.com");
		List<String> ids = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			ids.add(book(owner, 1, "Client " + i));
		}
		// 6 invoices at once (2 for the same booking): 5 distinct numbers 1..5, one 409.
		List<CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
		for (String id : List.of(ids.get(0), ids.get(1), ids.get(2), ids.get(3), ids.get(4), ids.get(4))) {
			calls.add(CompletableFuture.supplyAsync(() -> {
				try {
					return owner.post("/api/bookings/" + id + "/invoice", "{}");
				}
				catch (Exception ex) {
					throw new IllegalStateException(ex);
				}
			}));
		}
		Set<String> numbers = new HashSet<>();
		int conflicts = 0;
		for (CompletableFuture<HttpResponse<String>> call : calls) {
			HttpResponse<String> r = call.get();
			if (r.statusCode() == 409) {
				conflicts++;
			}
			else {
				assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
				numbers.add(JSON.readTree(r.body()).get("number").asString());
			}
		}
		assertThat(conflicts).isEqualTo(1);
		Set<String> expected = new HashSet<>();
		for (int n = 1; n <= 5; n++) {
			expected.add("F-" + year() + "-000" + n);
		}
		assertThat(numbers).isEqualTo(expected);
		// The receipts kept their own counter, and the counters are per year.
		assertThat(this.jdbc.queryForObject("SELECT last_seq FROM billing_counters WHERE type = 'RECEIPT' AND year = ?",
				Integer.class, year())).isEqualTo(6);
		assertThat(this.jdbc.queryForObject("SELECT last_seq FROM billing_counters WHERE type = 'INVOICE' AND year = ?",
				Integer.class, year())).isEqualTo(5);
	}

	@Test
	void theBackfillNumbersExistingBookingsOldestFirstPerYear() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String a = book(owner, 1, "Old one");
		String b = book(owner, 1, "Older one");
		String c = book(owner, 1, "Last year");
		// As before batch 23: no documents; different creation times and years.
		clean2();
		this.jdbc.update("UPDATE bookings SET created_at = now() - interval '2 days' WHERE id = ?::uuid", a);
		this.jdbc.update("UPDATE bookings SET created_at = now() - interval '3 days' WHERE id = ?::uuid", b);
		this.jdbc.update("UPDATE bookings SET created_at = make_timestamptz(?, 6, 1, 12, 0, 0, 'Africa/Casablanca') "
				+ "WHERE id = ?::uuid", year() - 1, c);
		backfill();
		backfill();
		assertThat(number(b)).isEqualTo("R-" + year() + "-0001");
		assertThat(number(a)).isEqualTo("R-" + year() + "-0002");
		assertThat(number(c)).isEqualTo("R-" + (year() - 1) + "-0001");
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM billing_documents", Integer.class)).isEqualTo(3);
		JsonNode snapshot = JSON.readTree(this.jdbc.queryForObject("SELECT snapshot::text FROM billing_documents "
				+ "WHERE booking_id = ?::uuid", String.class, a));
		assertThat(snapshot.get("source").asString()).isEqualTo("backfill");
		assertThat(snapshot.get("total").decimalValue()).isEqualByComparingTo("20");
		// New receipts continue after the backfill.
		String d = book(owner, 1, "New one");
		assertThat(number(d)).isEqualTo("R-" + year() + "-0003");
	}

	@Test
	void managersReadOnlyTheOwnerCreatesInvoices() throws Exception {
		Client owner = loggedIn("owner@example.com");
		String id = book(owner, 1, "Emma");
		ok(owner.put("/api/users/" + this.manager.getId() + "/permissions", "{\"permissions\":[\"bookings.view\"]}"));
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/billing").statusCode()).isEqualTo(200);
		String doc = ok(manager.get("/api/bookings/" + id)).get("billing").get("receipt").get("id").asString();
		assertThat(manager.getBytes("/api/billing/documents/" + doc + "/pdf").statusCode()).isEqualTo(200);
		assertThat(manager.get("/api/billing/documents/" + doc).statusCode()).isEqualTo(200);
		assertThat(manager.post("/api/bookings/" + id + "/invoice", "{}").statusCode()).isEqualTo(403);
		ok(owner.put("/api/users/" + this.manager.getId() + "/permissions", "{\"permissions\":[]}"));
		assertThat(manager.get("/api/billing").statusCode()).isEqualTo(403);
		assertThat(manager.get("/api/billing/documents/" + doc).statusCode()).isEqualTo(403);
	}

	private void clean2() {
		this.jdbc.execute("""
				DO $$ BEGIN PERFORM set_config('billing.allow_delete', 'on', true); DELETE FROM billing_documents; END $$""");
		this.jdbc.update("DELETE FROM billing_counters");
	}

	/** Runs V74's backfill part again (as on a database with bookings and no documents). */
	private void backfill() throws Exception {
		String sql = new String(new ClassPathResource("db/migration/V74__billing.sql").getInputStream().readAllBytes(),
				StandardCharsets.UTF_8);
		String part = sql.substring(sql.indexOf("-- Backfill:"));
		for (String statement : part.split(";\\s*\\n")) {
			if (!statement.strip().isEmpty() && !statement.strip().replaceAll("(?m)^--.*$", "").isBlank()) {
				this.jdbc.execute(statement);
			}
		}
	}

	private String number(String bookingId) {
		return this.jdbc.queryForObject("SELECT number FROM billing_documents WHERE type = 'RECEIPT' AND booking_id = ?::uuid",
				String.class, bookingId);
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

}
