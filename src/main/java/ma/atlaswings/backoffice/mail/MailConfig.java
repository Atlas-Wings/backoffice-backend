package ma.atlaswings.backoffice.mail;

import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.integration.IntegrationKeys;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class MailConfig {

	/**
	 * Resend with the active API key of Settings › Integrations (batch 15), else RESEND_API_KEY; with neither, emails
	 * are only logged (local dev).
	 */
	@Bean
	MailSender mailSender(AppProperties properties, IntegrationKeys keys, ResendUsageListener usage) {
		AppProperties.Mail mail = properties.mail();
		if (!mail.hasResendApiKey() && mail.requireResend()) {
			throw new IllegalStateException("RESEND_API_KEY must be set (app.mail.require-resend is true)");
		}
		return new KeyedMailSender(() -> keys.activeOr("resend", "api_key", mail.resendApiKey()), mail.from(), usage);
	}

}
