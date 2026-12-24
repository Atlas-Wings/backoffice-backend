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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Billing", description = "Batch 23: receipts (R-YYYY-NNNN, one per booking, automatic) and invoices "
		+ "(F-YYYY-NNNN, on demand). Never changed or deleted. Contract: design/batch-23/billing-contract.md.")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class BillingController {

	private final Billing billing;

	private final BillingPdf pdf;

	private final BillingDocuments documents;

	public BillingController(Billing billing, BillingPdf pdf, BillingDocuments documents) {
		this.billing = billing;
		this.pdf = pdf;
		this.documents = documents;
	}

	@Operation(summary = "The Billing page", description = "One row per booking, newest first. search (reference, "
			+ "customer, product, R-/F- number), from/to (dates) on dateField = issued (the receipt's issue date, "
			+ "default) or trip, hasInvoice, page, size (25). counts: all, withInvoice, withoutInvoice (hasInvoice "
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
