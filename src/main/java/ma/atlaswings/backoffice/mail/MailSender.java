package ma.atlaswings.backoffice.mail;

/**
 * Sends emails. {@link ResendMailSender} when {@code RESEND_API_KEY} is set, otherwise
 * {@link LoggingMailSender} (local dev only: the email is logged at DEBUG).
 */
public interface MailSender {

	void send(MailMessage message);

}
