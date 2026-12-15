package ma.atlaswings.backoffice.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stripe Checkout (batch 11), EUR, locale auto. STRIPE_SECRET_KEY and STRIPE_WEBHOOK_SECRET come from the server env
 * only (never in git). No secret key: online payment is unavailable and the forms keep "Send request".
 */
@Component
public class StripeGateway implements PaymentGateway {

	/** Stripe's default webhook tolerance. */
	private static final long TOLERANCE_SECONDS = 300;

	private final String secretKey;

	private final String webhookSecret;

	public StripeGateway(@Value("${app.payments.stripe.secret-key:}") String secretKey,
			@Value("${app.payments.stripe.webhook-secret:}") String webhookSecret) {
		this.secretKey = (secretKey != null) ? secretKey.strip() : "";
		this.webhookSecret = (webhookSecret != null) ? webhookSecret.strip() : "";
	}

	@Override
	public boolean available() {
		return !this.secretKey.isEmpty();
	}

	@Override
	public boolean webhookReady() {
		return !this.webhookSecret.isEmpty();
	}

	@Override
	public Checkout createCheckout(BigDecimal amount, String description, String customerEmail, String clientReference,
			String successUrl, String cancelUrl, Instant expiresAt, Map<String, String> metadata) {
		SessionCreateParams.Builder params = SessionCreateParams.builder()
			.setMode(SessionCreateParams.Mode.PAYMENT)
			.setSuccessUrl(successUrl)
			.setCancelUrl(cancelUrl)
			.setLocale(SessionCreateParams.Locale.AUTO)
			.setClientReferenceId(clientReference)
			.setExpiresAt(expiresAt.getEpochSecond())
			.putAllMetadata(metadata)
			.setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder().putAllMetadata(metadata).build())
			.addLineItem(SessionCreateParams.LineItem.builder()
				.setQuantity(1L)
				.setPriceData(SessionCreateParams.LineItem.PriceData.builder()
					.setCurrency("eur")
					.setUnitAmount(amount.movePointRight(2).longValueExact())
					.setProductData(
							SessionCreateParams.LineItem.PriceData.ProductData.builder().setName(description).build())
					.build())
				.build());
		if (customerEmail != null && !customerEmail.isBlank()) {
			params.setCustomerEmail(customerEmail);
		}
		try {
			Session session = Session.create(params.build(), options());
			return new Checkout(session.getId(), session.getUrl());
		}
		catch (StripeException ex) {
			throw new PaymentException("Stripe did not create the payment page", ex);
		}
	}

	@Override
	public void expire(String sessionId) {
		try {
			Session.retrieve(sessionId, options()).expire(options());
		}
		catch (StripeException ex) {
			// Best effort: an already completed or expired session can't be expired again.
		}
	}

	@Override
	public String verifyWebhook(String payload, String signatureHeader) {
		try {
			Webhook.Signature.verifyHeader(payload, signatureHeader, this.webhookSecret, TOLERANCE_SECONDS);
			return payload;
		}
		catch (SignatureVerificationException ex) {
			throw new PaymentException("Invalid Stripe signature", ex);
		}
	}

	@Override
	public String dashboardUrl(String paymentIntent) {
		if (paymentIntent == null || paymentIntent.isBlank()) {
			return null;
		}
		return "https://dashboard.stripe.com/" + (this.secretKey.startsWith("sk_live_") ? "" : "test/") + "payments/"
				+ paymentIntent;
	}

	private RequestOptions options() {
		return RequestOptions.builder().setApiKey(this.secretKey).build();
	}

}
