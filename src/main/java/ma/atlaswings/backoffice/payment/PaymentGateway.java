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

	/** The public key for Stripe.js on the booking form (batch 14), or null when not set. */
	String publishableKey();

	/** "test" or "live" (from the keys). */
	String mode();

	/**
	 * A PaymentIntent the booking form confirms on its own page (card, Apple Pay, Google Pay).
	 * @param amount EUR, 2 decimals
	 * @param metadata kept on the PaymentIntent (our ids)
	 * @throws PaymentException the provider refused or did not answer
	 */
	Intent createIntent(BigDecimal amount, String description, String customerEmail, Map<String, String> metadata);

	/** Cancels a PaymentIntent not paid yet (best effort). */
	void cancelIntent(String intentId);

	/** Batch 16: the PaymentIntent's status at Stripe (processing, requires_action, succeeded, …); null = unknown. */
	String intentStatus(String intentId);

	/**
	 * Batch 16: refunds a PaymentIntent in full (paid after its booking could not be kept).
	 * @return false when Stripe refused or did not answer (staff must refund it in Stripe)
	 */
	boolean refund(String intentId);

	/** Batch 16b: how the PaymentIntent was paid (from its charge), or null when Stripe can't be read. */
	PaymentDetails paymentDetails(String intentId);

	/** @param method CARD, GOOGLE_PAY, APPLE_PAY, LINK, PAYPAL or OTHER; cardBrand and last4 for cards (else null) */
	record PaymentDetails(PaymentMethod method, String cardBrand, String last4) {
	}

	/**
	 * Checks a webhook's signature. @return the payload to read
	 * @throws PaymentException invalid signature
	 */
	String verifyWebhook(String payload, String signatureHeader);

	/** The payment in the provider's dashboard (null when unknown). */
	String dashboardUrl(String paymentIntent);

	record Checkout(String sessionId, String url) {
	}

	record Intent(String id, String clientSecret) {
	}

	class PaymentException extends RuntimeException {

		public PaymentException(String message, Throwable cause) {
			super(message, cause);
		}

	}

}
