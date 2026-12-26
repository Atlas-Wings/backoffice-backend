package ma.atlaswings.backoffice.billing;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Billing", description = "Batch 23: receipts (R-YYYY-NNNN, one per booking, automatic) and invoices "
		+ "(F-YYYY-NNNN, on demand). The original is never changed or deleted; the owner can edit a new version "
		+ "(design/billing-edit/contract.md). Contract: design/batch-23/billing-contract.md.")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class BillingController {

	private final Billing billing;

	private final BillingPdf pdf;

	private final BillingDocuments documents;

	private final BillingEdits edits;

	private final ExchangeRates rates;

	public BillingController(Billing billing, BillingPdf pdf, BillingDocuments documents, BillingEdits edits,
			ExchangeRates rates) {
		this.billing = billing;
		this.pdf = pdf;
		this.documents = documents;
		this.edits = edits;
		this.rates = rates;
	}

	@Operation(summary = "Edit a receipt or an invoice after issue (OWNER)",
			description = "design/billing-edit/contract.md 3. The whole document {version, number, client, currency, "
					+ "lines, tax, notes, exchange}; a new version when something changed. 400 invalid_document "
					+ "{reasons}, 409 version_conflict, 404 document_not_found.")
	@PreAuthorize("hasRole('OWNER')")
	@RequiresPermission(ownerOnly = true)
	@PutMapping("/api/billing/documents/{id}")
	public BillingDocuments.View edit(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) BillingEdits.Request body) {
		this.edits.update(actor.id(), id, body);
		return this.documents.view(id);
	}

	@Operation(summary = "A document's change history", description = "Newest first: {items:[{version, at, by, "
			+ "changes:[{field, before, after}]}]}. 404 document_not_found.")
	@RequiresPermission("bookings.view")
	@GetMapping("/api/billing/documents/{id}/history")
	public BillingEdits.History history(@PathVariable UUID id) {
		return this.edits.history(id);
	}

	@Operation(summary = "The daily EUR to MAD rate (OWNER)", description = "{rate, rateDate, source, fetchedAt, "
			+ "stale, message, attribution:{text, url}} (show the attribution next to the rate). 503 rate_unavailable "
			+ "when no rate was ever stored (type the rate).")
	@PreAuthorize("hasRole('OWNER')")
	@RequiresPermission(ownerOnly = true)
	@GetMapping("/api/billing/exchange-rate")
	public ExchangeRates.Rate rate(@RequestParam(required = false) String from,
			@RequestParam(required = false) String to) {
		if ((from != null && !"EUR".equalsIgnoreCase(from)) || (to != null && !"MAD".equalsIgnoreCase(to))) {
			throw ma.atlaswings.backoffice.common.ApiException.badRequest("invalid_filter", "Only EUR to MAD",
					java.util.List.of("from: EUR", "to: MAD"));
		}
		return this.rates.eurToMad().orElseThrow(() -> new ma.atlaswings.backoffice.common.ApiException(
				HttpStatus.SERVICE_UNAVAILABLE, "rate_unavailable", "No exchange rate is available; type the rate"));
	}

	@Operation(summary = "The Billing page", description = "One row per booking, newest first. search (reference, "
			+ "customer, product, R-/F- number), from/to (dates) on dateField = issued (the receipt's issue date, "
			+ "default), invoiceIssued (the invoice's issue date: bookings without an invoice are left out) or trip, "
			+ "hasInvoice, page, size (25). counts: all, withInvoice, withoutInvoice (hasInvoice "
			+ "left out).")
	@RequiresPermission("bookings.view")
	@GetMapping("/api/billing")
	public Billing.Page list(@RequestParam(required = false) String search,
			@RequestParam(required = false) String from, @RequestParam(required = false) String to,
			@RequestParam(required = false) String dateField, @RequestParam(required = false) Boolean hasInvoice,
			@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
		return this.billing.list(search, from, to, dateField, hasInvoice, page, size);
	}

	@Operation(summary = "A document's details", description = "Read from the stored snapshot only: {id, type, "
			+ "number, issuedAt, issuedBy|null, source, booking:{id, reference, status|null}, brand|null, issuer|null, "
			+ "customer:{name, email, phone, address|null, country|null}, trip:{product, option, date, startTime, "
			+ "people:[{label,count}], pickup, dropoff}, lines:[{label, detail, quantity, unitPrice, total}] (TTC), "
			+ "currency, subtotal, discount:{code, amount}|null, taxRate|null, tax|null (included in total), total, "
			+ "paid, due, payments:[]}. 404 document_not_found.")
	@RequiresPermission("bookings.view")
	@GetMapping("/api/billing/documents/{id}")
	public BillingDocuments.View document(@PathVariable UUID id) {
		return this.documents.view(id);
	}

	@Operation(summary = "A document's PDF", description = "Inline; download=1 → attachment named by its number. "
			+ "404 document_not_found.")
	@RequiresPermission("bookings.view")
	@GetMapping("/api/billing/documents/{id}/pdf")
	public ResponseEntity<byte[]> pdf(@PathVariable UUID id, @RequestParam(required = false) String download) {
		Billing.Stored doc = this.billing.stored(id);
		boolean attachment = "1".equals(download) || "true".equalsIgnoreCase(download);
		ContentDisposition disposition = (attachment ? ContentDisposition.attachment() : ContentDisposition.inline())
			.filename(doc.number() + ".pdf")
			.build();
		return ResponseEntity.ok()
			.contentType(MediaType.APPLICATION_PDF)
			.header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
			.header(HttpHeaders.CACHE_CONTROL, "private, no-store")
			.body(this.pdf.pdf(doc));
	}

	@Operation(summary = "Create the invoice of a booking (OWNER)", description = "201 {id, type, number, issuedAt, "
			+ "issuedBy}. 409 invoice_exists (reasons: number), 404 booking_not_found.")
	@PreAuthorize("hasRole('OWNER')")
	@RequiresPermission(ownerOnly = true)
	@PostMapping("/api/bookings/{id}/invoice")
	public ResponseEntity<Billing.Doc> invoice(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.billing.createInvoice(actor.id(), id);
		return ResponseEntity.status(HttpStatus.CREATED).body(this.billing.documents(id).invoice());
	}

}
