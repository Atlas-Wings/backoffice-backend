package ma.atlaswings.backoffice.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local dev only (no RESEND_API_KEY): logs the plain-text email, with its link, at DEBUG
 * instead of sending it. Never used in prod: there the app does not start without a key.
 */
public class LoggingMailSender implements MailSender {

	private static final Logger logger = LoggerFactory.getLogger(LoggingMailSender.class);

	@Override
	public void send(MailMessage message) {
		logger.debug("""

				----- EMAIL (not sent, RESEND_API_KEY is empty) -----
				To:      {}
				Subject: {}
				{}
				------------------------------------------------------""", message.to(), message.subject(),
				message.text());
	}

}
