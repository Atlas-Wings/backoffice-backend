package ma.atlaswings.backoffice.turnstile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ma.atlaswings.backoffice.FakeTurnstile;
import ma.atlaswings.backoffice.common.ApiException;
import org.junit.jupiter.api.Test;

/** The login bot check, without Spring or the network. */
class TurnstileServiceTests {

	private static final String PASS = "1x0000000000000000000000000000000AA";

	private static final String FAIL = "2x0000000000000000000000000000000AA";

	@Test
	void theAlwaysPassTestSecretLetsAGoodTokenThrough() {
		FakeTurnstile cloudflare = new FakeTurnstile();
		new TurnstileService(cloudflare, true, PASS).check("token", "203.0.113.7");
		assertThat(cloudflare.calls).hasValue(1);
		assertThat(cloudflare.lastRemoteIp).isEqualTo("203.0.113.7");
	}

	@Test
	void theAlwaysFailTestSecretRefuses() {
		assertCaptchaFailed(new TurnstileService(new FakeTurnstile(), true, FAIL), "token");
	}

	@Test
	void aMissingOrBadTokenIsRefusedWithoutCallingCloudflareForMissingOnes() {
		FakeTurnstile cloudflare = new FakeTurnstile();
		TurnstileService service = new TurnstileService(cloudflare, true, PASS);
		assertCaptchaFailed(service, null);
		assertCaptchaFailed(service, "  ");
		assertCaptchaFailed(service, "x".repeat(2049));
		assertThat(cloudflare.calls).hasValue(0);
		assertCaptchaFailed(service, "fail-token");
	}

	@Test
	void cloudflareUnreachableFailsClosed() {
		assertCaptchaFailed(new TurnstileService(new FakeTurnstile(), true, PASS), "unreachable");
	}

	@Test
	void turnedOffItChecksNothing() {
		FakeTurnstile cloudflare = new FakeTurnstile();
		TurnstileService service = new TurnstileService(cloudflare, false, "");
		service.check(null, null);
		assertThat(service.isEnabled()).isFalse();
		assertThat(cloudflare.calls).hasValue(0);
	}

	@Test
	void onWithoutASecretTheAppDoesNotStart() {
		assertThatThrownBy(() -> new TurnstileService(new FakeTurnstile(), true, "")).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("TURNSTILE_SECRET_KEY");
		assertThatThrownBy(() -> new TurnstileService(new FakeTurnstile(), true, "${TURNSTILE_SECRET_KEY}"))
			.isInstanceOf(IllegalStateException.class);
	}

	private static void assertCaptchaFailed(TurnstileService service, String token) {
		assertThatThrownBy(() -> service.check(token, null)).isInstanceOfSatisfying(ApiException.class, (ex) -> {
			assertThat(ex.getCode()).isEqualTo("captcha_failed");
			assertThat(ex.getStatus().value()).isEqualTo(400);
		});
	}

}
