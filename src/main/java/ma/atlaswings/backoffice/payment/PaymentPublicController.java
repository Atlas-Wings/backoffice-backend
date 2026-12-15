package ma.atlaswings.backoffice.payment;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.auth.AttemptLimiter;
import ma.atlaswings.backoffice.publicform.PublicFormException;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Online payment, public part (batch 11): the Stripe webhook, the client's cancel, the status for the "Booked" page. */
@Tag(name = "Public")
@RestController
@RequestMapping("/api/public/payments")
public class PaymentPublicController {

	private final OnlinePaymentService payments;

	private final AttemptLimiter reads;

	public PaymentPublicController(OnlinePaymentService payments, Clock clock) {
		this.payments = payments;
		this.reads = new AttemptLimiter(120, Duration.ofMinutes(10), clock);
	}

	@Operation(summary = "Stripe webhook", description = "Signed by Stripe (Stripe-Signature). 400 invalid_signature, "
			+ "503 payments_unavailable. Each event is handled once.")
	@PostMapping("/stripe/webhook")
	public Map<String, String> webhook(@RequestBody(required = false) String payload,
			@RequestHeader(value = "Stripe-Signature", required = false) String signature) {
		return Map.of("result", this.payments.webhook((payload != null) ? payload : "", signature));
	}

	@Operation(summary = "Cancel an unpaid booking", description = "{reference, token} from the cancel return URL. "
			+ "404 payment_not_found.")
	@PostMapping("/cancel")
	public Map<String, Object> cancel(@RequestBody(required = false) CancelRequest body, HttpServletRequest request) {
		limit(request);
		return this.payments.cancel((body != null) ? body.reference() : null, (body != null) ? body.token() : null);
	}

	@Operation(summary = "A booking's status", description = "{reference, status, paymentStatus}. 404 payment_not_found.")
	@GetMapping("/status")
	public Map<String, Object> status(@RequestParam(required = false) String reference, HttpServletRequest request) {
		limit(request);
		return this.payments.status(reference);
	}

	@ExceptionHandler(PublicFormException.class)
	ResponseEntity<Object> error(PublicFormException ex) {
		return ResponseEntity.status(ex.getStatus()).body(ex.body());
	}

	/** Forgets the counts (tests). */
	public void clearLimits() {
		this.reads.clear();
	}

	private void limit(HttpServletRequest request) {
		String ip = ClientIp.of(request).client();
		if (!this.reads.tryAcquire(ip)) {
			throw new PublicFormException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "too_many_requests",
					"Too many requests. Try again later");
		}
	}

	public record CancelRequest(String reference, String token) {
	}

}
