package ma.atlaswings.backoffice.payment;

import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import tools.jackson.databind.JsonNode;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Payment links for existing bookings (batch 11, PLAN section 7): staff send a Stripe link by phone / email. */
@Tag(name = "Bookings")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class PaymentLinkController {

	private final OnlinePaymentService payments;

	public PaymentLinkController(OnlinePaymentService payments) {
		this.payments = payments;
	}

	@Operation(summary = "Make a payment link (24 h)",
			description = "{amount: \"deposit\" | \"balance\" | a number of EUR}. A new link ends the open one. 201 {url, "
					+ "amount, currency, choice, expiresAt}. 400 invalid_payment_link / booking_cancelled / nothing_to_pay, "
					+ "404 booking_not_found, 502 payment_unavailable, 503 payments_unavailable.")
	@RequiresPermission("bookings.edit")
	@PostMapping("/api/bookings/{id}/payment-link")
	@ResponseStatus(HttpStatus.CREATED)
	public OnlinePaymentService.Link create(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) JsonNode body) {
		return this.payments.createLink(actor.id(), id, body);
	}

	@Operation(summary = "Cancel the open payment link", description = "204. 404 payment_link_not_found.")
	@RequiresPermission("bookings.edit")
	@DeleteMapping("/api/bookings/{id}/payment-link")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.payments.cancelLink(actor.id(), id);
	}

	@Operation(summary = "Email the open payment link to the client", description = "{sentTo}. 400 no_email, 404.")
	@RequiresPermission("bookings.edit")
	@PostMapping("/api/bookings/{id}/payment-link/send-email")
	public Map<String, Object> send(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.payments.sendLink(actor.id(), id);
	}

}
