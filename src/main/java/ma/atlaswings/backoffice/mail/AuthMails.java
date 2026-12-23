package ma.atlaswings.backoffice.mail;

import java.time.Duration;
import java.util.Map;

import ma.atlaswings.backoffice.config.AppProperties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.HtmlUtils;

/**
 * Builds and sends the password reset and invite emails.
 * <p>
 * Sent after the database transaction commits, so a rolled back change never sends an
 * email. A failed send is logged (without the link) and does not fail the request: the
 * user can ask for a new link.
 */
@Component
public class AuthMails {

	private static final Logger logger = LoggerFactory.getLogger(AuthMails.class);

	private final MailSender sender;

	private final String baseUrl;

	private final Duration resetTokenTtl;

	private final Duration inviteTokenTtl;

	/** Batch 22: the owner's email templates (lazy: the templates service sends test emails too). */
	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.mail.templates.EmailTemplateService> templates;

	public AuthMails(MailSender sender, AppProperties properties,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.mail.templates.EmailTemplateService> templates) {
		this.templates = templates;
		this.sender = sender;
		this.baseUrl = stripTrailingSlash(properties.baseUrl());
		this.resetTokenTtl = properties.auth().resetTokenTtl();
		this.inviteTokenTtl = properties.auth().inviteTokenTtl();
	}

	public void sendPasswordReset(String to, String rawToken) {
		String link = resetLink(rawToken);
		String expires = timeLeft(this.resetTokenTtl);
		String subject = "Reset your Atlas Wings password";
		String text = """
				Hello,

				Someone asked to reset the password of your Atlas Wings back office account.
				Open this link to choose a new password (it works once and expires in %s):

				%s

				If you did not ask for this, you can ignore this email. Your password stays the same.
				""".formatted(expires, link);
		String html = resetHtml(link, expires);
		send("password_reset", Map.of("link.url", link, "link.expiresIn", expires), new MailMessage(to, subject, html, text));
	}

	/** The reset email's HTML (batch 22: also its default template, with {{link.url}} and {{link.expiresIn}}). */
	public static String resetHtml(String link, String expires) {
		return """
				<p>Hello,</p>
				<p>Someone asked to reset the password of your Atlas Wings back office account.</p>
				<p><a href="%s">Choose a new password</a></p>
				<p>This link works once and expires in %s.</p>
				<p>If you did not ask for this, you can ignore this email. Your password stays the same.</p>
				""".formatted(HtmlUtils.htmlEscape(link), expires);
	}

	/**
	 * @param displayName the invited person's name
	 * @param inviterName who invited them
	 */
	public void sendInvite(String to, String displayName, String inviterName, String rawToken) {
		String link = this.baseUrl + "/accept-invite?token=" + rawToken;
		String expires = timeLeft(this.inviteTokenTtl);
		String subject = "You're invited to the Atlas Wings back office";
		String text = """
				Hello %s,

				%s invited you to the Atlas Wings back office.
				Open this link to choose your password (it works once and expires in %s):

				%s

				If you did not expect this email, you can ignore it.
				""".formatted(displayName, inviterName, expires, link);
		String html = inviteHtml(displayName, inviterName, link, expires);
		send("user_invite", Map.of("user.name", displayName, "inviter.name", inviterName, "link.url", link,
				"link.expiresIn", expires), new MailMessage(to, subject, html, text));
	}

	/** The invite's HTML (batch 22: also its default template). */
	public static String inviteHtml(String displayName, String inviterName, String link, String expires) {
		return """
				<p>Hello %s,</p>
				<p>%s invited you to the Atlas Wings back office.</p>
				<p><a href="%s">Choose your password</a></p>
				<p>This link works once and expires in %s.</p>
				<p>If you did not expect this email, you can ignore it.</p>
				""".formatted(HtmlUtils.htmlEscape(displayName), HtmlUtils.htmlEscape(inviterName),
				HtmlUtils.htmlEscape(link), expires);
	}

	String resetLink(String rawToken) {
		return this.baseUrl + "/reset-password?token=" + rawToken;
	}

	/**
	 * Batch 7: the OWNER changed this account's email. Sent to the old and the new address; best effort
	 * (a failed or switched-off mail service changes nothing).
	 */
	public void sendEmailChanged(String to, String displayName, String oldEmail, String newEmail) {
		String subject = "Your Atlas Wings login email changed";
		String text = """
				Hello %s,

				The owner changed the email you use to log in to the Atlas Wings back office
				from %s to %s. You were signed out; log in again with the new email.

				If you did not expect this, contact the owner.
				""".formatted(displayName, oldEmail, newEmail);
		String html = emailChangedHtml(displayName, oldEmail, newEmail);
		send("login_email_changed", Map.of("user.name", displayName, "email.old", oldEmail, "email.new", newEmail),
				new MailMessage(to, subject, html, text));
	}

	/** The email-changed HTML (batch 22: also its default template). */
	public static String emailChangedHtml(String displayName, String oldEmail, String newEmail) {
		return """
				<p>Hello %s,</p>
				<p>The owner changed the email you use to log in to the Atlas Wings back office
				from <b>%s</b> to <b>%s</b>. You were signed out; log in again with the new email.</p>
				<p>If you did not expect this, contact the owner.</p>
				""".formatted(HtmlUtils.htmlEscape(displayName), HtmlUtils.htmlEscape(oldEmail),
				HtmlUtils.htmlEscape(newEmail));
	}

	/** Batch 22: the owner's version of the email when there is one (it never stops the email). */
	private void send(String key, Map<String, String> values, MailMessage standard) {
		MailMessage message = standard;
		ma.atlaswings.backoffice.mail.templates.EmailTemplateService templates = this.templates.getIfAvailable();
		if (templates != null) {
			message = templates.override(key, values, Map.of())
				.map((r) -> new MailMessage(standard.to(), r.subject(), r.html(), r.text()))
				.orElse(standard);
		}
		sendAfterCommit(message);
	}

	private void sendAfterCommit(MailMessage message) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					sendNow(message);
				}
			});
		}
		else {
			sendNow(message);
		}
	}

	private void sendNow(MailMessage message) {
		try {
			this.sender.send(message);
		}
		catch (RuntimeException ex) {
			// Do not log the message body: it holds the token.
			logger.error("Could not send email '{}' to {}: {}", message.subject(), message.to(), ex.getMessage());
		}
	}

	/** "1 hour", "12 hours", "3 days". */
	static String timeLeft(Duration ttl) {
		long hours = Math.max(1, ttl.toHours());
		if (hours % 24 == 0) {
			long days = hours / 24;
			return days + ((days == 1) ? " day" : " days");
		}
		return hours + ((hours == 1) ? " hour" : " hours");
	}

	private static String stripTrailingSlash(String url) {
		return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
	}

}
