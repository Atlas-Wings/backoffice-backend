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

	private final StripeGateway signatures = new StripeGateway("", WEBHOOK_SECRET);

	public volatile boolean available = true;

	public volatile boolean fail;

	public final List<Created> created = new CopyOnWriteArrayList<>();

	public final List<String> expired = new CopyOnWriteArrayList<>();

	public record Created(String sessionId, BigDecimal amount, String successUrl, String cancelUrl, Instant expiresAt,
			Map<String, String> metadata) {
	}

	public void reset() {
		this.available = true;
		this.fail = false;
		this.created.clear();
		this.expired.clear();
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
