package ma.atlaswings.backoffice.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.checkout.SessionCreateParams;

import ma.atlaswings.backoffice.integration.IntegrationKeys;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stripe Checkout (batch 11: payment links, the transfer form) and PaymentIntents (batch 14: the booking form's
 * own card fields), EUR, locale auto. STRIPE_SECRET_KEY and STRIPE_WEBHOOK_SECRET come from the server env
 * only (never in git). No secret key: online payment is unavailable and the forms keep "Send request".
 */
@Component
public class StripeGateway implements PaymentGateway {

	/** Stripe's default webhook tolerance. */
	private static final long TOLERANCE_SECONDS = 300;

	private final String secretKey;

	private final String webhookSecret;

	private final String publishableKey;

	private final IntegrationKeys keys;

	/** Keys from the env only (tests, tools). */
	public StripeGateway(String secretKey, String webhookSecret, String publishableKey) {
		this(secretKey, webhookSecret, publishableKey, null);
	}

	/**
	 * The keys of the active slot of Settings › Integrations (batch 24); the env values only when that slot is empty.
	 */
	@Autowired
	public StripeGateway(@Value("${app.payments.stripe.secret-key:}") String secretKey,
			@Value("${app.payments.stripe.webhook-secret:}") String webhookSecret,
			@Value("${app.payments.stripe.publishable-key:}") String publishableKey, IntegrationKeys keys) {
		this.secretKey = (secretKey != null) ? secretKey.strip() : "";
		this.webhookSecret = (webhookSecret != null) ? webhookSecret.strip() : "";
		this.publishableKey = (publishableKey != null) ? publishableKey.strip() : "";
		this.keys = keys;
	}

	private String secret() {
		return key("secret_key", this.secretKey);
	}

	private String webhook() {
		return key("webhook_secret", this.webhookSecret);
	}

	private String key(String kind, String env) {
		String key = (this.keys != null) ? this.keys.activeOr("stripe", kind, env) : env;
		return (key != null) ? key : "";
	}

	@Override
	public String publishableKey() {
		String key = key("publishable_key", this.publishableKey);
		return key.isEmpty() ? null : key;
	}

	@Override
	public String mode() {
		String secret = secret();
		return (secret.startsWith("sk_live_") || secret.startsWith("rk_live_")) ? "live" : "test";
	}

	@Override
	public Intent createIntent(BigDecimal amount, String description, String customerEmail,
			Map<String, String> metadata) {
		PaymentIntentCreateParams.Builder params = PaymentIntentCreateParams.builder()
			.setAmount(amount.movePointRight(2).longValueExact())
			.setCurrency("eur")
			.addAllowedPaymentMethodType(PaymentIntentCreateParams.AllowedPaymentMethodType.CARD)
			.setDescription(description)
			.putAllMetadata(metadata);
		if (customerEmail != null && !customerEmail.isBlank()) {
			params.setReceiptEmail(customerEmail);
		}
		try {
			PaymentIntent intent = PaymentIntent.create(params.build(), options());
			return new Intent(intent.getId(), intent.getClientSecret());
		}
		catch (StripeException ex) {
			throw new PaymentException("Stripe did not create the payment", ex);
		}
	}

	@Override
	public String intentStatus(String intentId) {
		try {
			return PaymentIntent.retrieve(intentId, options()).getStatus();
		}
		catch (StripeException ex) {
			return null;
		}
	}

	@Override
	public PaymentDetails paymentDetails(String intentId) {
		try {
			PaymentIntent intent = PaymentIntent.retrieve(intentId,
					com.stripe.param.PaymentIntentRetrieveParams.builder().addExpand("latest_charge").build(), options());
			com.stripe.model.Charge charge = intent.getLatestChargeObject();
			if (charge == null || charge.getPaymentMethodDetails() == null) {
				return null;
			}
			com.stripe.model.Charge.PaymentMethodDetails details = charge.getPaymentMethodDetails();
			com.stripe.model.Charge.PaymentMethodDetails.Card card = details.getCard();
			String wallet = (card != null && card.getWallet() != null) ? card.getWallet().getType() : null;
			return new PaymentDetails(PaymentMethod.fromStripe(details.getType(), wallet),
					(card != null) ? card.getBrand() : null, (card != null) ? card.getLast4() : null);
		}
		catch (StripeException | RuntimeException ex) {
			return null;
		}
	}

	@Override
	public boolean refund(String intentId) {
		try {
			com.stripe.model.Refund.create(com.stripe.param.RefundCreateParams.builder().setPaymentIntent(intentId).build(),
					options());
			return true;
		}
		catch (StripeException ex) {
			return false;
		}
	}

	@Override
	public void cancelIntent(String intentId) {
		try {
			PaymentIntent.retrieve(intentId, options()).cancel(options());
		}
		catch (StripeException ex) {
			// Best effort: a paid or already cancelled PaymentIntent can't be cancelled.
		}
	}

	@Override
	public boolean available() {
		return !secret().isEmpty();
	}

	@Override
	public boolean webhookReady() {
		return !webhook().isEmpty();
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
			Webhook.Signature.verifyHeader(payload, signatureHeader, webhook(), TOLERANCE_SECONDS);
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
		return "https://dashboard.stripe.com/" + ("live".equals(mode()) ? "" : "test/") + "payments/"
				+ paymentIntent;
	}

	private RequestOptions options() {
		return RequestOptions.builder().setApiKey(secret()).build();
	}

}
