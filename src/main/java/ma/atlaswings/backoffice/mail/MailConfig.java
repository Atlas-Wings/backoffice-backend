package ma.atlaswings.backoffice.mail;

import ma.atlaswings.backoffice.config.AppProperties;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class MailConfig {

	@Bean
	MailSender mailSender(AppProperties properties) {
		AppProperties.Mail mail = properties.mail();
		if (mail.hasResendApiKey()) {
			return new ResendMailSender(mail.resendApiKey(), mail.from());
		}
		if (mail.requireResend()) {
			throw new IllegalStateException("RESEND_API_KEY must be set (app.mail.require-resend is true)");
		}
		return new LoggingMailSender();
	}

}
