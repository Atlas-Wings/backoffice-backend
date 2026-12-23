package ma.atlaswings.backoffice.mail.templates;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

/**
 * Batch 22: cleans an email template's HTML with jsoup's parser and an allow-list. jsoup's own Safelist Cleaner
 * keeps the body only, and an email needs its head (title, meta, style) and its comments, so the same kind of list is
 * applied here node by node: tags not in the list are removed with what is inside; attributes not in the list, event
 * attributes (on…) and javascript:/vbscript:/data: links are dropped; CSS with expression(), javascript: or
 * behaviour: is dropped. The template tags ({{…}}) survive: outside tags they are kept as comments while parsing.
 */
public final class EmailHtmlCleaner {

	private EmailHtmlCleaner() {
	}

	/** At most this much HTML (UTF-8). */
	public static final int MAX_BYTES = 200 * 1024;

	static final Set<String> TAGS = Set.of("html", "head", "body", "title", "meta", "style", "table", "thead",
			"tbody", "tfoot", "tr", "td", "th", "caption", "colgroup", "col", "div", "span", "p", "a", "img", "br", "hr",
			"h1", "h2", "h3", "h4", "strong", "b", "em", "i", "u", "s", "small", "sup", "sub", "ul", "ol", "li",
			"center", "font", "blockquote", "pre", "code");

	static final Set<String> ATTRIBUTES = Set.of("style", "class", "id", "align", "valign", "width", "height",
			"bgcolor", "background", "border", "cellpadding", "cellspacing", "colspan", "rowspan", "href", "src", "alt",
			"title", "color", "face", "size", "target", "role", "lang", "dir", "name", "content", "charset",
			"http-equiv", "xmlns");

	private static final String MARK = "aw-tpl:";

	/** The cleaned HTML (a whole document), the template tags kept as they were. */
	public static String clean(String html) {
		// 1. Template tags outside <…> become comments, so the parser keeps them where they are (also in tables).
		List<String> tags = new ArrayList<>();
		StringBuilder marked = new StringBuilder(html.length());
		boolean inTag = false;
		int i = 0;
		while (i < html.length()) {
			char c = html.charAt(i);
			if (!inTag && c == '{' && html.startsWith("{{", i)) {
				int end = html.indexOf("}}", i + 2);
				if (end > 0) {
					tags.add(html.substring(i, end + 2));
					marked.append("<!--").append(MARK).append(tags.size() - 1).append("-->");
					i = end + 2;
					continue;
				}
			}
			if (c == '<') {
				inTag = !html.startsWith("<!--", i);
			}
			else if (c == '>') {
				inTag = false;
			}
			marked.append(c);
			i++;
		}
		Document doc = Jsoup.parse(marked.toString());
		doc.outputSettings().prettyPrint(false).escapeMode(Entities.EscapeMode.base).charset("UTF-8");
		clean(doc);
		String out = doc.outerHtml();
		if (!out.regionMatches(true, 0, "<!doctype", 0, 9)) {
			out = "<!DOCTYPE html>" + out;
		}
		// 2. The comments (and their escaped form in title or style) go back to the template tags.
		for (int n = 0; n < tags.size(); n++) {
			out = out.replace("<!--" + MARK + n + "-->", tags.get(n)).replace("&lt;!--" + MARK + n + "--&gt;", tags.get(n));
		}
		return out;
	}

	private static void clean(Node node) {
		for (Node child : new ArrayList<>(node.childNodes())) {
			if (child instanceof Element element) {
				String name = element.normalName();
				if (!TAGS.contains(name)) {
					element.remove();
					continue;
				}
				for (Attribute attribute : new ArrayList<>(element.attributes().asList())) {
					if (!allowed(attribute)) {
						element.removeAttr(attribute.getKey());
					}
				}
				if ("meta".equals(name) && "refresh".equalsIgnoreCase(element.attr("http-equiv"))) {
					element.remove();
					continue;
				}
				if ("style".equals(name)) {
					String css = element.data();
					if (badCss(css)) {
						element.remove();
						continue;
					}
				}
				clean(element);
			}
			else if (child instanceof Comment comment) {
				// Keep the template tags and conditional comments for Outlook; drop the rest.
				String data = comment.getData();
				if (!data.startsWith(MARK) && !data.startsWith("[if") && !data.startsWith("<![endif]")
						&& !data.startsWith("[endif]")) {
					comment.remove();
				}
			}
			else if (!(child instanceof TextNode) && !(child instanceof DataNode)
					&& !(child instanceof org.jsoup.nodes.DocumentType)) {
				child.remove();
			}
		}
	}

	private static boolean allowed(Attribute attribute) {
		String key = attribute.getKey().toLowerCase(Locale.ROOT);
		if (key.startsWith("on") || !ATTRIBUTES.contains(key)) {
			return false;
		}
		String value = attribute.getValue();
		if (key.equals("href") || key.equals("src") || key.equals("background")) {
			return safeUrl(value);
		}
		if (key.equals("style")) {
			return !badCss(value);
		}
		return true;
	}

	/** http, https, mailto, tel, a page anchor, or a template value ({{…}}). */
	static boolean safeUrl(String value) {
		String v = value.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s\\x00-\\x1f]", "");
		return v.isEmpty() || v.startsWith("http://") || v.startsWith("https://") || v.startsWith("mailto:")
				|| v.startsWith("tel:") || v.startsWith("#") || v.startsWith("{{");
	}

	static boolean badCss(String css) {
		String v = css.toLowerCase(Locale.ROOT).replaceAll("[\\s\\\\]", "");
		return v.contains("expression(") || v.contains("javascript:") || v.contains("vbscript:")
				|| v.contains("behavior:") || v.contains("behaviour:") || v.contains("-moz-binding")
				|| v.contains("@import");
	}

}
