package ma.atlaswings.backoffice.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import ma.atlaswings.backoffice.payment.StripeGateway;
import org.junit.jupiter.api.Test;

/** Stripe takes the active slot's keys first, the env values only when that slot is empty (made-up values). */
class StripeGatewayKeysTests {

	/** Active keys without a database. */
	static final class Keys extends IntegrationKeys {

		final Map<String, String> active = new HashMap<>();

		Keys() {
			super(null, null);
		}

		@Override
		public String active(String service, String kind) {
			return this.active.get(service + "." + kind);
		}

		@Override
		protected boolean slotEmpty(String service) {
			return this.active.keySet().stream().noneMatch((k) -> k.startsWith(service + "."));
		}

	}

	@Test
	void activeKeysFirstThenTheEnv() {
		Keys keys = new Keys();
		StripeGateway gateway = new StripeGateway("sk_test_envMadeUp", "", "pk_test_envMadeUp", keys);
		assertThat(gateway.available()).isTrue();
		assertThat(gateway.webhookReady()).isFalse();
		assertThat(gateway.publishableKey()).isEqualTo("pk_test_envMadeUp");
		assertThat(gateway.mode()).isEqualTo("test");

		keys.active.put("stripe.secret_key", "sk_live_dbMadeUp");
		keys.active.put("stripe.webhook_secret", "whsec_dbMadeUp");
		keys.active.put("stripe.publishable_key", "pk_live_dbMadeUp");
		assertThat(gateway.mode()).isEqualTo("live");
		assertThat(gateway.webhookReady()).isTrue();
		assertThat(gateway.publishableKey()).isEqualTo("pk_live_dbMadeUp");
		assertThat(gateway.dashboardUrl("pi_1")).isEqualTo("https://dashboard.stripe.com/payments/pi_1");

		// A slot with some keys: no env value for the missing kind.
		Keys partial = new Keys();
		partial.active.put("stripe.secret_key", "sk_live_dbMadeUp");
		StripeGateway mixed = new StripeGateway("sk_test_envMadeUp", "whsec_envMadeUp", "pk_test_envMadeUp", partial);
		assertThat(mixed.webhookReady()).isFalse();
		assertThat(mixed.publishableKey()).isNull();

		// No env and no key: not available.
		StripeGateway empty = new StripeGateway("", "", "", new Keys());
		assertThat(empty.available()).isFalse();
		assertThat(empty.publishableKey()).isNull();
	}

	@Test
	void keysThatLookLikeSecretsAreCutFromTestMessages() {
		assertThat(HttpKeyChecker.cut("Invalid API Key provided: sk_live_abc123XYZ"))
			.isEqualTo("Invalid API Key provided: sk_live_…");
		assertThat(HttpKeyChecker.cut("bad key AIzaSyMadeUp-123")).isEqualTo("bad key AIza…");
	}

}
