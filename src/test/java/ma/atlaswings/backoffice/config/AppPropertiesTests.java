package ma.atlaswings.backoffice.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;

/**
 * A missing env var (e.g. RESEND_API_KEY in prod) must stop the app at startup, not
 * start it with the text "${RESEND_API_KEY}" as the value.
 */
class AppPropertiesTests {

	@Test
	void unresolvedEnvVarIsAStartupError() {
		assertThatIllegalStateException().isThrownBy(() -> new AppProperties.Mail("x@y", "${RESEND_API_KEY}", true))
			.withMessageContaining("RESEND_API_KEY");
	}

	@Test
	void prodSettingsWithoutResendKeyDoNotStart() {
		SpringApplication app = new SpringApplication(PropertiesOnly.class);
		app.setDefaultProperties(java.util.Map.of("spring.main.web-application-type", "none"));
		Throwable failure = null;
		try (ConfigurableApplicationContext context = app.run("--app.base-url=https://app.example.test",
				"--app.mail.from=x@example.test", "--app.mail.resend-api-key=${MISSING_TEST_ENV_VAR}",
				"--app.bootstrap.owner-email=a@example.test", "--app.bootstrap.password-file=target/x.txt",
				"--app.auth.max-failed-attempts=5", "--app.auth.lock-time=15m", "--app.auth.reset-token-ttl=1h", "--app.auth.invite-token-ttl=7d",
				"--app.auth.session-max-age=12h", "--app.auth.forgot-password-max-requests=3",
				"--app.auth.forgot-password-window=15m", "--app.two-factor.issuer=Atlas Wings",
				"--app.two-factor.pending-timeout=10m")) {
			// should not get here
		}
		catch (RuntimeException ex) {
			failure = ex;
		}
		assertThat(failure).isNotNull();
		assertThat(rootMessages(failure)).contains("RESEND_API_KEY");
	}

	private static String rootMessages(Throwable ex) {
		StringBuilder messages = new StringBuilder();
		for (Throwable t = ex; t != null; t = t.getCause()) {
			messages.append(t.getMessage()).append('\n');
		}
		return messages.toString();
	}

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties(AppProperties.class)
	static class PropertiesOnly {

	}

}
