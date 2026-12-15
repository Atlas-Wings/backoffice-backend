package ma.atlaswings.backoffice.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * The online payment provider (batch 11: Stripe Checkout). Tests use a fake. Keys only from the server env.
 */
public interface PaymentGateway {

	/** A secret key is set: online payment can be offered. */
	boolean available();

	/** The webhook signature secret is set. */
	boolean webhookReady();

	/**
	 * A hosted payment page for one amount.
	 * @param amount EUR, 2 decimals
	 * @param description shown on the payment page
	 * @param metadata kept on the session (our ids)
	 * @throws PaymentException the provider refused or did not answer
	 */
	Checkout createCheckout(BigDecimal amount, String description, String customerEmail, String clientReference,
			String successUrl, String cancelUrl, Instant expiresAt, Map<String, String> metadata);

	/** Ends an open session (best effort). */
	void expire(String sessionId);

	/**
	 * Checks a webhook's signature. @return the payload to read
	 * @throws PaymentException invalid signature
	 */
	String verifyWebhook(String payload, String signatureHeader);

	/** The payment in the provider's dashboard (null when unknown). */
	String dashboardUrl(String paymentIntent);

	record Checkout(String sessionId, String url) {
	}

	class PaymentException extends RuntimeException {

		public PaymentException(String message, Throwable cause) {
			super(message, cause);
		}

	}

}
