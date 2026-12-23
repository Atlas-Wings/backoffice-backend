package ma.atlaswings.backoffice;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import ma.atlaswings.backoffice.payment.PaymentGateway;
import ma.atlaswings.backoffice.payment.StripeGateway;

/**
 * Tests never call Stripe: Checkout sessions are made up here; webhook signatures are checked with the real Stripe
 * code and a fake test secret ({@link #WEBHOOK_SECRET}, not a real key).
 */
public class FakePaymentGateway implements PaymentGateway {

	public static final String WEBHOOK_SECRET = "whsec_fake_secret_for_tests_only";

	private final StripeGateway signatures = new StripeGateway("", WEBHOOK_SECRET, "");

	public volatile boolean available = true;

	public volatile boolean fail;

	public final List<Created> created = new CopyOnWriteArrayList<>();

	public final List<String> expired = new CopyOnWriteArrayList<>();

	/** A made-up public key (not a real one); null = not set on the server. */
	public volatile String publishableKey = "pk_test_fake_for_tests_only";

	public final List<CreatedIntent> intents = new CopyOnWriteArrayList<>();

	public final List<String> cancelledIntents = new CopyOnWriteArrayList<>();

	/** Batch 16: what intentStatus answers per PaymentIntent (left out: requires_payment_method). */
	public final java.util.Map<String, String> intentStatuses = new java.util.concurrent.ConcurrentHashMap<>();

	public final List<String> refunds = new CopyOnWriteArrayList<>();

	/** Batch 16b: what paymentDetails answers per PaymentIntent (left out: null, Stripe not readable). */
	public final java.util.Map<String, PaymentDetails> details = new java.util.concurrent.ConcurrentHashMap<>();

	public record CreatedIntent(String id, String clientSecret, BigDecimal amount, String customerEmail,
			Map<String, String> metadata) {
	}

	public record Created(String sessionId, BigDecimal amount, String successUrl, String cancelUrl, Instant expiresAt,
			Map<String, String> metadata) {
	}

	public void reset() {
		this.available = true;
		this.fail = false;
		this.created.clear();
		this.expired.clear();
		this.publishableKey = "pk_test_fake_for_tests_only";
		this.intents.clear();
		this.cancelledIntents.clear();
		this.intentStatuses.clear();
		this.refunds.clear();
		this.details.clear();
	}

	@Override
	public String publishableKey() {
		return this.publishableKey;
	}

	@Override
	public String mode() {
		return "test";
	}

	@Override
	public Intent createIntent(BigDecimal amount, String description, String customerEmail,
			Map<String, String> metadata) {
		if (this.fail) {
			throw new PaymentException("fake failure", new IllegalStateException("fake"));
		}
		String id = "pi_test_" + UUID.randomUUID().toString().replace("-", "");
		String secret = id + "_secret_fake" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		this.intents.add(new CreatedIntent(id, secret, amount, customerEmail, Map.copyOf(metadata)));
		return new Intent(id, secret);
	}

	@Override
	public String intentStatus(String intentId) {
		return this.intentStatuses.getOrDefault(intentId, "requires_payment_method");
	}

	@Override
	public PaymentDetails paymentDetails(String intentId) {
		return (intentId != null) ? this.details.get(intentId) : null;
	}

	@Override
	public boolean refund(String intentId) {
		this.refunds.add(intentId);
		return true;
	}

	@Override
	public void cancelIntent(String intentId) {
		this.cancelledIntents.add(intentId);
	}

	@Override
	public boolean available() {
		return this.available;
	}

	@Override
	public boolean webhookReady() {
		return true;
	}

	@Override
	public Checkout createCheckout(BigDecimal amount, String description, String customerEmail, String clientReference,
			String successUrl, String cancelUrl, Instant expiresAt, Map<String, String> metadata) {
		if (this.fail) {
			throw new PaymentException("fake failure", new IllegalStateException("fake"));
		}
		String id = "cs_test_" + UUID.randomUUID().toString().replace("-", "");
		this.created.add(new Created(id, amount, successUrl, cancelUrl, expiresAt, Map.copyOf(metadata)));
		return new Checkout(id, "https://checkout.stripe.test/c/pay/" + id);
	}

	@Override
	public void expire(String sessionId) {
		this.expired.add(sessionId);
	}

	@Override
	public String verifyWebhook(String payload, String signatureHeader) {
		return this.signatures.verifyWebhook(payload, signatureHeader);
	}

	@Override
	public String dashboardUrl(String paymentIntent) {
		return (paymentIntent != null) ? "https://dashboard.stripe.com/test/payments/" + paymentIntent : null;
	}

}
