package ma.atlaswings.backoffice.mail.templates;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Batch 22: the email templates' small syntax. {@code {{name}}} = a value, HTML-escaped (empty when missing);
 * {@code {{block.x}}} = a ready-made HTML block, as is; {@code {{#if name}} … {{/if}}} = shown when the value or block
 * is not empty (no else, no nesting). Nothing else: no loops, no expressions.
 */
public final class TemplateSyntax {

	private TemplateSyntax() {
	}

	/** Any {{…}} tag. */
	static final Pattern TAG = Pattern.compile("\\{\\{(.*?)\\}\\}", Pattern.DOTALL);

	private static final Pattern NAME = Pattern.compile("[a-zA-Z][a-zA-Z0-9]*(\\.[a-zA-Z][a-zA-Z0-9]*)*");

	/** A template that can't be used. */
	public static final class Invalid extends RuntimeException {

		private final List<String> reasons;

		Invalid(List<String> reasons) {
			super(String.join("; ", reasons));
			this.reasons = List.copyOf(reasons);
		}

		public List<String> reasons() {
			return this.reasons;
		}

	}

	/**
	 * The problems of a template: unknown names, bad tags, an {{#if}} without its {{/if}}.
	 * @param field the field the reasons start with (html, subject)
	 * @param allowBlocks false for the subject (values only, no blocks, no ifs)
	 */
	public static List<String> check(String template, String field, Set<String> variables, Set<String> blocks,
			boolean allowBlocks) {
		Set<String> reasons = new LinkedHashSet<>();
		boolean open = false;
		Matcher m = TAG.matcher(template);
		while (m.find()) {
			String inner = m.group(1).strip();
			if (inner.startsWith("#if ") || inner.equals("#if")) {
				if (!allowBlocks) {
					reasons.add(field + ": {{#if}} is not allowed here");
					continue;
				}
				if (open) {
					reasons.add(field + ": {{#if}} inside {{#if}} is not allowed");
				}
				open = true;
				String name = inner.substring(3).strip();
				if (!variables.contains(name) && !blocks.contains(name)) {
					reasons.add(field + ": unknown variable {{" + name + "}}");
				}
			}
			else if (inner.equals("/if")) {
				if (!allowBlocks) {
					continue;
				}
				if (!open) {
					reasons.add(field + ": {{/if}} without {{#if}}");
				}
				open = false;
			}
			else if (!NAME.matcher(inner).matches()) {
				reasons.add(field + ": bad tag {{" + inner + "}}");
			}
			else if (inner.startsWith("block.")) {
				if (!allowBlocks) {
					reasons.add(field + ": blocks are not allowed here");
				}
				else if (!blocks.contains(inner)) {
					reasons.add(field + ": unknown block {{" + inner + "}}");
				}
			}
			else if (!variables.contains(inner)) {
				reasons.add(field + ": unknown variable {{" + inner + "}}");
			}
		}
		if (open) {
			reasons.add(field + ": {{#if}} without {{/if}}");
		}
		return new ArrayList<>(reasons);
	}

	/**
	 * Fills a template. Values are escaped with {@code escape}; blocks are put in as they are.
	 * @throws Invalid when the template has a problem (see {@link #check})
	 */
	public static String render(String template, Map<String, String> values, Map<String, String> blocks,
			UnaryOperator<String> escape) {
		List<String> reasons = check(template, "template", values.keySet(), blocks.keySet(), true);
		if (!reasons.isEmpty()) {
			throw new Invalid(reasons);
		}
		StringBuilder out = new StringBuilder(template.length() + 1024);
		Matcher m = TAG.matcher(template);
		int at = 0;
		boolean skipping = false;
		while (m.find()) {
			if (!skipping) {
				out.append(template, at, m.start());
			}
			at = m.end();
			String inner = m.group(1).strip();
			if (inner.startsWith("#if")) {
				String name = inner.substring(3).strip();
				String value = blocks.containsKey(name) ? blocks.get(name) : values.get(name);
				skipping = value == null || value.isEmpty();
			}
			else if (inner.equals("/if")) {
				skipping = false;
			}
			else if (!skipping) {
				if (inner.startsWith("block.")) {
					String block = blocks.get(inner);
					out.append((block != null) ? block : "");
				}
				else {
					String value = values.get(inner);
					out.append((value != null) ? escape.apply(value) : "");
				}
			}
		}
		if (!skipping) {
			out.append(template, at, template.length());
		}
		return out.toString();
	}

}
