package ma.atlaswings.backoffice.mail.templates;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.mail.MailSender;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Batch 22: the owner's versions of the emails (subject + HTML, workspace-wide). No saved version = the built-in
 * email, exactly as before. A saved version that fails at send time falls back to the built-in one (logged): an email
 * never fails because of a template.
 */
@Service
public class EmailTemplateService {

	private static final Logger logger = LoggerFactory.getLogger(EmailTemplateService.class);

	private static final String TARGET = "EMAIL_TEMPLATE";

	static final int SUBJECT_MAX = 200;

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final AuditLog auditLog;

	private final MailSender mail;

	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.booking.BookingEmails> bookingEmails;

	public EmailTemplateService(JdbcTemplate jdbc, Clock clock, AuditLog auditLog, MailSender mail,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.booking.BookingEmails> bookingEmails) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.auditLog = auditLog;
		this.mail = mail;
		this.bookingEmails = bookingEmails;
	}

	/** 400 invalid_template {reasons, allowed} (the controller answers it). */
	public static final class InvalidTemplate extends RuntimeException {

		private final List<String> reasons;

		private final List<String> allowed;

		InvalidTemplate(List<String> reasons, List<String> allowed) {
			super("The template can't be used");
			this.reasons = List.copyOf(reasons);
			this.allowed = List.copyOf(allowed);
		}

		public List<String> reasons() {
			return this.reasons;
		}

		public List<String> allowed() {
			return this.allowed;
		}

	}

	/** An email ready to send. */
	public record Rendered(String subject, String html, String text) {
	}

	// ---------------------------------------------------------------- sending

	/**
	 * The owner's version of an email, filled; empty = send the built-in one (none saved, or it failed: logged).
	 * @param values the email's values (missing ones are empty)
	 */
	public Optional<Rendered> override(String key, Map<String, String> values, Map<String, String> blocks) {
		try {
			Optional<Stored> stored = stored(key);
			EmailTemplateCatalog.Definition def = EmailTemplateCatalog.find(key).orElse(null);
			if (stored.isEmpty() || def == null) {
				return Optional.empty();
			}
			return Optional.of(render(def, stored.get().subject(), stored.get().html(), values, blocks));
		}
		catch (RuntimeException ex) {
			logger.warn("Email template {}: the saved version could not be used, the built-in email is sent ({})", key,
					ex.getMessage());
			return Optional.empty();
		}
	}

	/** Fills a template: every variable of the email is there (empty when not given). */
	static Rendered render(EmailTemplateCatalog.Definition def, String subject, String html, Map<String, String> given,
			Map<String, String> blocks) {
		Map<String, String> values = new LinkedHashMap<>();
		def.variableNames().forEach((name) -> values.put(name, ""));
		given.forEach((name, value) -> {
			if (values.containsKey(name)) {
				values.put(name, (value != null) ? value : "");
			}
		});
		Map<String, String> allBlocks = new LinkedHashMap<>();
		def.blockNames().forEach((name) -> allBlocks.put(name, ""));
		blocks.forEach((name, value) -> {
			if (allBlocks.containsKey(name)) {
				allBlocks.put(name, (value != null) ? value : "");
			}
		});
		String filledSubject = TemplateSyntax.render(subject, values, Map.of(), (s) -> s).replaceAll("[\\r\\n]+", " ")
			.strip();
		String filledHtml = TemplateSyntax.render(html, values, allBlocks, def.escape());
		return new Rendered(filledSubject, filledHtml, text(filledHtml));
	}

	/** The plain-text part of an owner's email: the visible text, links as "text (url)". */
	static String text(String html) {
		org.jsoup.nodes.Document doc = Jsoup.parse(html);
		doc.select("head, style, script, title").remove();
		StringBuilder out = new StringBuilder();
		walk(doc.body(), out);
		return out.toString().replaceAll("[ \\t\\u00a0]+", " ").replaceAll(" *\\n *", "\n").replaceAll("\\n{3,}", "\n\n")
			.strip() + "\n";
	}

	private static void walk(Node node, StringBuilder out) {
		for (Node child : node.childNodes()) {
			if (child instanceof TextNode text) {
				out.append(text.text());
			}
			else if (child instanceof Element e) {
				String tag = e.normalName();
				if (tag.equals("br")) {
					out.append('\n');
					continue;
				}
				// A hidden inbox preview is not part of the text.
				if (e.attr("style").replace(" ", "").contains("display:none")) {
					continue;
				}
				boolean block = List.of("p", "div", "tr", "table", "h1", "h2", "h3", "h4", "li", "ul", "ol",
						"blockquote", "hr", "center").contains(tag);
				if (block) {
					out.append('\n');
				}
				walk(e, out);
				if (tag.equals("a") && !e.attr("href").isBlank() && !e.text().strip().equals(e.attr("href").strip())) {
					out.append(" (").append(e.attr("href").strip()).append(')');
				}
				if (tag.equals("td") || tag.equals("th")) {
					out.append(' ');
				}
				if (block) {
					out.append('\n');
				}
			}
		}
	}

	// ---------------------------------------------------------------- the owner's pages

	private record Stored(String subject, String html, Instant updatedAt, UUID updatedBy, String updatedByName) {
	}

	private Optional<Stored> stored(String key) {
		return this.jdbc.query("""
				SELECT t.subject, t.html, t.updated_at, t.updated_by, u.display_name
				FROM email_templates t LEFT JOIN users u ON u.id = t.updated_by WHERE t.key = ?""",
				(rs, n) -> new Stored(rs.getString("subject"), rs.getString("html"),
						rs.getTimestamp("updated_at").toInstant(), rs.getObject("updated_by", UUID.class),
						rs.getString("display_name")), key)
			.stream()
			.findFirst();
	}

	public record Ref(UUID id, String name) {
	}

	public record Summary(String key, String name, String audience, String trigger, boolean customised,
			Instant updatedAt, Ref updatedBy) {
	}

	public record Content(String subject, String html) {
	}

	public record Details(String key, String name, String audience, String trigger, Content defaults,
			Content override, List<EmailTemplateCatalog.Variable> variables, List<EmailTemplateCatalog.Block> blocks,
			Map<String, String> sample, Instant updatedAt, Ref updatedBy) {
	}

	/** The list, in the catalog's order. */
	@Transactional(readOnly = true)
	public List<Summary> list() {
		List<Summary> list = new ArrayList<>();
		for (EmailTemplateCatalog.Definition def : EmailTemplateCatalog.ALL) {
			Optional<Stored> s = stored(def.key());
			list.add(new Summary(def.key(), def.name(), def.audience(), def.trigger(), s.isPresent(),
					s.map(Stored::updatedAt).orElse(null),
					s.filter((x) -> x.updatedBy() != null).map((x) -> new Ref(x.updatedBy(), x.updatedByName())).orElse(null)));
		}
		return list;
	}

	/** @throws ApiException 404 email_template_not_found */
	@Transactional(readOnly = true)
	public Details get(String key) {
		EmailTemplateCatalog.Definition def = definition(key);
		Optional<Stored> s = stored(key);
		return new Details(def.key(), def.name(), def.audience(), def.trigger(),
				new Content(def.subject(), def.html()), s.map((x) -> new Content(x.subject(), x.html())).orElse(null),
				def.variables(), def.blocks(), def.sampleValues(), s.map(Stored::updatedAt).orElse(null),
				s.filter((x) -> x.updatedBy() != null).map((x) -> new Ref(x.updatedBy(), x.updatedByName())).orElse(null));
	}

	/**
	 * Saves the owner's version: checked, the HTML cleaned.
	 * @throws ApiException 400 invalid_template {reasons, allowed}, 404 email_template_not_found
	 */
	@Transactional
	public Details save(UUID actorId, String key, Content in) {
		EmailTemplateCatalog.Definition def = definition(key);
		Content clean = checked(def, in);
		Instant now = this.clock.instant();
		boolean existed = stored(key).isPresent();
		this.jdbc.update("""
				INSERT INTO email_templates (key, subject, html, updated_at, updated_by) VALUES (?, ?, ?, ?, ?)
				ON CONFLICT (key) DO UPDATE SET subject = EXCLUDED.subject, html = EXCLUDED.html,
				       updated_at = EXCLUDED.updated_at, updated_by = EXCLUDED.updated_by""", key, clean.subject(),
				clean.html(), Timestamp.from(now), actorId);
		this.auditLog.record(AuditAction.EMAIL_TEMPLATE_SAVED, actorId, TARGET, key, null,
				Map.of("subject", clean.subject(), "customised", true, "wasCustomised", existed));
		return get(key);
	}

	/** Back to the built-in email. @throws ApiException 404 email_template_not_found */
	@Transactional
	public void reset(UUID actorId, String key) {
		definition(key);
		if (this.jdbc.update("DELETE FROM email_templates WHERE key = ?", key) > 0) {
			this.auditLog.record(AuditAction.EMAIL_TEMPLATE_RESET, actorId, TARGET, key, null, null);
		}
	}

	/** @param bookingId booking_confirmed and booking_new_staff only: that booking's data instead of the sample */
	public record PreviewRequest(String subject, String html, UUID bookingId) {
	}

	/**
	 * The draft sent (or the saved version, else the default), filled with the sample data or a booking.
	 * @throws ApiException 400 invalid_template, 404 email_template_not_found / booking_not_found
	 */
	@Transactional(readOnly = true)
	public Rendered preview(String key, PreviewRequest in) {
		EmailTemplateCatalog.Definition def = definition(key);
		Content content;
		if (in != null && (in.subject() != null || in.html() != null)) {
			Optional<Stored> s = stored(key);
			Content base = s.map((x) -> new Content(x.subject(), x.html()))
				.orElse(new Content(def.subject(), def.html()));
			content = checked(def, new Content((in.subject() != null) ? in.subject() : base.subject(),
					(in.html() != null) ? in.html() : base.html()));
		}
		else {
			content = stored(key).map((x) -> new Content(x.subject(), x.html()))
				.orElse(new Content(def.subject(), def.html()));
		}
		Data data = data(def, (in != null) ? in.bookingId() : null);
		return render(def, content.subject(), content.html(), data.values(), data.blocks());
	}

	/** Sends the preview to the current user, the subject starting "[Test] ". */
	public void test(UUID actorId, String key, PreviewRequest in) {
		Rendered r = preview(key, in);
		String to = this.jdbc.queryForList("SELECT email FROM users WHERE id = ?", String.class, actorId)
			.stream()
			.findFirst()
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "User not found"));
		try {
			this.mail.send(new MailMessage(to, "[Test] " + r.subject(), r.html(), r.text()));
		}
		catch (RuntimeException ex) {
			logger.warn("Email template {}: the test email was not sent ({})", key, ex.getClass().getSimpleName());
			throw new ApiException(HttpStatus.BAD_GATEWAY, "mail_failed", "The test email could not be sent");
		}
	}

	/** The values and blocks of a preview. */
	public record Data(Map<String, String> values, Map<String, String> blocks) {
	}

	private Data data(EmailTemplateCatalog.Definition def, UUID bookingId) {
		boolean receipt = !def.blocks().isEmpty();
		if (!receipt) {
			return new Data(def.sampleValues(), Map.of());
		}
		boolean staff = "booking_new_staff".equals(def.key());
		boolean received = "booking_received".equals(def.key());
		if (bookingId != null) {
			ma.atlaswings.backoffice.booking.BookingEmails emails = this.bookingEmails.getObject();
			return emails.templateData(bookingId, staff, received);
		}
		return new Data(def.sampleValues(), ma.atlaswings.backoffice.booking.ReceiptEmail.blocks(received
				? EmailTemplateCatalog.sampleReceivedReceipt() : EmailTemplateCatalog.sampleReceipt(staff)));
	}

	private Content checked(EmailTemplateCatalog.Definition def, Content in) {
		List<String> reasons = new ArrayList<>();
		String subject = (in != null && in.subject() != null) ? in.subject().strip() : "";
		String html = (in != null && in.html() != null) ? in.html() : "";
		if (subject.isEmpty() || subject.length() > SUBJECT_MAX) {
			reasons.add("subject: 1 to " + SUBJECT_MAX + " characters");
		}
		if (html.isBlank() || html.getBytes(StandardCharsets.UTF_8).length > EmailHtmlCleaner.MAX_BYTES) {
			reasons.add("html: 1 to " + (EmailHtmlCleaner.MAX_BYTES / 1024) + " KB");
		}
		if (reasons.isEmpty()) {
			reasons.addAll(TemplateSyntax.check(subject, "subject", def.variableNames(), def.blockNames(), false));
			reasons.addAll(TemplateSyntax.check(html, "html", def.variableNames(), def.blockNames(), true));
		}
		String cleaned = null;
		if (reasons.isEmpty()) {
			cleaned = EmailHtmlCleaner.clean(html);
			// The cleaner keeps the tags; check again in case a tag sat inside a removed part.
			reasons.addAll(TemplateSyntax.check(cleaned, "html", def.variableNames(), def.blockNames(), true));
		}
		if (!reasons.isEmpty()) {
			List<String> allowed = new ArrayList<>(def.variableNames());
			allowed.addAll(def.blockNames());
			throw new InvalidTemplate(reasons, allowed);
		}
		return new Content(subject, cleaned);
	}

	private static EmailTemplateCatalog.Definition definition(String key) {
		return EmailTemplateCatalog.find(key)
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "email_template_not_found", "No such email"));
	}

}
