package ma.atlaswings.backoffice.payment;

import static org.assertj.core.api.Assertions.assertThat;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.Test;

/** The payment providers' logos (fetched live: not called here, no network in tests). */
class PaymentLogoIntegrationTests extends IntegrationTestBase {

	@Test
	void logosNeedBookingsViewAndCashHasNone() throws Exception {
		user("manager@example.com", Role.MANAGER);
		user("driver@example.com", Role.FLEET);
		assertThat(client().get("/api/payment-methods/cash/logo").statusCode()).isEqualTo(401);
		assertThat(loggedIn("driver@example.com").get("/api/payment-methods/stripe/logo").statusCode()).isEqualTo(403);
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.get("/api/payment-methods/cash/logo").statusCode()).isEqualTo(404);
		assertThat(manager.get("/api/payment-methods/cash/logo").body()).contains("logo_not_found");
		assertThat(manager.get("/api/payment-methods/bitcoin/logo").statusCode()).isEqualTo(404);
		assertThat(PaymentLogoController.SITES).containsOnlyKeys("google-pay", "apple-pay", "stripe", "paypal");
	}

}
