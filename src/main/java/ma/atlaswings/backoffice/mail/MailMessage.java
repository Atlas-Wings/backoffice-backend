package ma.atlaswings.backoffice.mail;

/** One email to one person, with an HTML body and a plain-text body. */
public record MailMessage(String to, String subject, String html, String text) {
}
