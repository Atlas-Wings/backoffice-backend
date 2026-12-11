package ma.atlaswings.backoffice.legal;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The legal page body: the editor's Tiptap JSON, cleaned with an allow-list, and the HTML made
 * from it on the server. Client HTML is never used.
 * <p>
 * Nodes kept: doc, heading (level 1-3, textAlign), paragraph (textAlign), bulletList, orderedList,
 * listItem (lists nest), blockquote, horizontalRule, hardBreak, text, table, tableRow, tableHeader
 * and tableCell (colspan, rowspan), image (src http/https, alt, width small|medium|full, align
 * left|center|right). Marks kept: bold, italic, underline, strike, superscript, subscript, code,
 * link (href http, https or mailto), textStyle (color) and highlight (color), colours as hex or
 * rgb()/rgba() only. Everything else (other nodes with their content, other marks, every other
 * attribute) is dropped, and every text is escaped.
 * <p>
 * HTML tags: h1 h2 h3 p ul ol li blockquote hr br table colgroup col thead tbody tr th td strong em
 * u s sup sub code a span mark img. Attributes: style="text-align:…" (h1-h3, p), colspan/rowspan and
 * style="width:Npx" (th, td), style="width:Npx" or "min-width:25px" (col), href and the forced
 * rel="noopener noreferrer nofollow" (a), style="color:…" (span), style="background-color:…" (mark),
 * src/alt/width/align (img). Cells keep Tiptap's colwidth (px) in the JSON.
 */
public final class LegalContent {

	/** The stored JSON, at most 500 KB. */
	public static final int MAX_BYTES = 500 * 1024;

	/** Nodes inside nodes, at most. */
	static final int MAX_DEPTH = 40;

	static final int URL_MAX = 2000;

	static final int ALT_MAX = 500;

	static final int SPAN_MAX = 50;

	/** A column width, in px. */
	static final int COL_WIDTH_MAX = 2000;

	/** The editor's minimum column width (Tiptap cellMinWidth), for columns without a width. */
	static final int CELL_MIN_WIDTH = 25;

	/** Forced on every link. */
	static final String LINK_REL = "noopener noreferrer nofollow";

	private static final List<String> NODE_TYPES = List.of("heading", "paragraph", "bulletList", "orderedList",
			"listItem", "blockquote", "horizontalRule", "hardBreak", "text", "table", "tableRow", "tableHeader",
			"tableCell", "image");

	/** Marks in the order they wrap the text (outside first), with their tag. */
	private static final Map<String, String> MARK_TAGS = linked("link", "a", "bold", "strong", "italic", "em",
			"underline", "u", "strike", "s", "superscript", "sup", "subscript", "sub", "code", "code", "textStyle",
			"span", "highlight", "mark");

	private static final List<String> TEXT_ALIGNS = List.of("left", "center", "right", "justify");

	private static final List<String> IMAGE_WIDTHS = List.of("small", "medium", "full");

	private static final List<String> IMAGE_ALIGNS = List.of("left", "center", "right");

	private static final Pattern HREF = Pattern.compile("^(https?://|mailto:)[^\\s\\p{Cntrl}\"'<>\\\\]+$",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern IMAGE_SRC = Pattern.compile("^https?://[^\\s\\p{Cntrl}\"'<>\\\\]+$",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern HEX = Pattern.compile("^#([0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$");

	private static final Pattern RGB = Pattern.compile(
			"^rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*(?:,\\s*(0|1|0?\\.\\d{1,3}|1\\.0{1,3})\\s*)?\\)$");

	private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

	private LegalContent() {
	}

	/** An empty document. */
	public static ObjectNode empty() {
		ObjectNode doc = NODES.objectNode();
		doc.put("type", "doc");
		doc.putArray("content");
		return doc;
	}

	/**
	 * The clean document: only what the allow-list keeps.
	 * @throws IllegalArgumentException not a Tiptap document ({"type":"doc"}), or nested too deep
	 */
	public static ObjectNode clean(JsonNode doc) {
		if (doc == null || !doc.isObject() || !"doc".equals(text(doc.get("type")))) {
			throw new IllegalArgumentException("content: a Tiptap document ({\"type\":\"doc\",\"content\":[...]})");
		}
		ObjectNode clean = empty();
		children(doc, (ArrayNode) clean.get("content"), 1);
		return clean;
	}

	private static void children(JsonNode node, ArrayNode into, int depth) {
		if (depth > MAX_DEPTH) {
			throw new IllegalArgumentException("content: nested " + MAX_DEPTH + " levels at most");
		}
		JsonNode content = node.get("content");
		if (content == null || !content.isArray()) {
			return;
		}
		for (JsonNode child : content) {
			ObjectNode kept = node(child, depth + 1);
			if (kept != null) {
				into.add(kept);
			}
		}
	}

	private static ObjectNode node(JsonNode node, int depth) {
		String type = (node != null && node.isObject()) ? text(node.get("type")) : null;
		if (type == null || !NODE_TYPES.contains(type)) {
			return null;
		}
		JsonNode attrs = node.path("attrs");
		ObjectNode clean = NODES.objectNode();
		clean.put("type", type);
		switch (type) {
			case "text" -> {
				String value = text(node.get("text"));
				if (value == null || value.isEmpty()) {
					return null;
				}
				clean.put("text", value);
				ArrayNode marks = marks(node.get("marks"));
				if (!marks.isEmpty()) {
					clean.set("marks", marks);
				}
				return clean;
			}
			case "hardBreak", "horizontalRule" -> {
				return clean;
			}
			case "image" -> {
				String src = imageSrc(text(attrs.get("src")));
				if (src == null) {
					return null;
				}
				ObjectNode kept = clean.putObject("attrs");
				kept.put("src", src);
				String alt = text(attrs.get("alt"));
				if (alt != null && !alt.isBlank()) {
					alt = alt.strip();
					kept.put("alt", (alt.length() > ALT_MAX) ? alt.substring(0, ALT_MAX) : alt);
				}
				putIfIn(kept, "width", text(attrs.get("width")), IMAGE_WIDTHS);
				putIfIn(kept, "align", text(attrs.get("align")), IMAGE_ALIGNS);
				return clean;
			}
			case "heading" -> {
				int level = attrs.path("level").isNumber() ? attrs.get("level").asInt() : 1;
				ObjectNode kept = clean.putObject("attrs");
				kept.put("level", Math.max(1, Math.min(3, level)));
				putIfIn(kept, "textAlign", text(attrs.get("textAlign")), TEXT_ALIGNS);
			}
			case "paragraph" -> {
				String align = text(attrs.get("textAlign"));
				if (align != null && TEXT_ALIGNS.contains(align)) {
					clean.putObject("attrs").put("textAlign", align);
				}
			}
			case "tableHeader", "tableCell" -> {
				int colspan = span(attrs.get("colspan"));
				int rowspan = span(attrs.get("rowspan"));
				List<Integer> widths = colwidth(attrs.get("colwidth"), colspan);
				if (colspan > 1 || rowspan > 1 || widths != null) {
					ObjectNode kept = clean.putObject("attrs");
					kept.put("colspan", colspan);
					kept.put("rowspan", rowspan);
					if (widths != null) {
						ArrayNode list = kept.putArray("colwidth");
						widths.forEach(list::add);
					}
				}
			}
			default -> {
			}
		}
		children(node, clean.putArray("content"), depth);
		return clean;
	}

	/**
	 * Tiptap's column widths of a cell: one px number (1 to 2000) per spanned column, or null
	 * (no width) when missing or not valid.
	 */
	static List<Integer> colwidth(JsonNode value, int colspan) {
		if (value == null || !value.isArray() || value.size() != colspan) {
			return null;
		}
		List<Integer> widths = new ArrayList<>();
		for (JsonNode width : value) {
			if (!width.isIntegralNumber() || width.asInt() < 1 || width.asInt() > COL_WIDTH_MAX) {
				return null;
			}
			widths.add(width.asInt());
		}
		return widths;
	}

	private static void putIfIn(ObjectNode into, String key, String value, List<String> allowed) {
		if (value != null && allowed.contains(value)) {
			into.put(key, value);
		}
	}

	/** colspan / rowspan: 1 to 50, else 1. */
	private static int span(JsonNode value) {
		int n = (value != null && value.isNumber()) ? value.asInt() : 1;
		return (n >= 1 && n <= SPAN_MAX) ? n : 1;
	}

	private static ArrayNode marks(JsonNode marks) {
		ArrayNode clean = NODES.arrayNode();
		if (marks == null || !marks.isArray()) {
			return clean;
		}
		for (JsonNode mark : marks) {
			String type = (mark != null && mark.isObject()) ? text(mark.get("type")) : null;
			if (type == null || !MARK_TAGS.containsKey(type) || hasMark(clean, type)) {
				continue;
			}
			ObjectNode kept = NODES.objectNode();
			kept.put("type", type);
			JsonNode attrs = mark.path("attrs");
			if ("link".equals(type)) {
				String href = safeHref(text(attrs.get("href")));
				if (href == null) {
					continue;
				}
				kept.putObject("attrs").put("href", href);
			}
			else if ("textStyle".equals(type) || "highlight".equals(type)) {
				String color = safeColor(text(attrs.get("color")));
				if (color != null) {
					kept.putObject("attrs").put("color", color);
				}
				else if ("textStyle".equals(type)) {
					continue;
				}
			}
			clean.add(kept);
		}
		return clean;
	}

	private static boolean hasMark(ArrayNode marks, String type) {
		for (JsonNode mark : marks) {
			if (type.equals(text(mark.get("type")))) {
				return true;
			}
		}
		return false;
	}

	/** http, https or mailto, no spaces, quotes or control characters; else null. */
	static String safeHref(String href) {
		if (href == null) {
			return null;
		}
		String value = href.strip();
		return (value.length() <= URL_MAX && HREF.matcher(value).matches()) ? value : null;
	}

	/** http or https only (no data:, no javascript:); else null. */
	static String imageSrc(String src) {
		if (src == null) {
			return null;
		}
		String value = src.strip();
		return (value.length() <= URL_MAX && IMAGE_SRC.matcher(value).matches()) ? value : null;
	}

	/** #rgb, #rgba, #rrggbb, #rrggbbaa, rgb(r, g, b) or rgba(r, g, b, a); lower case; else null. */
	static String safeColor(String color) {
		if (color == null) {
			return null;
		}
		String value = color.strip().toLowerCase(Locale.ROOT);
		if (HEX.matcher(value).matches()) {
			return value;
		}
		Matcher rgb = RGB.matcher(value);
		if (!rgb.matches()) {
			return null;
		}
		for (int i = 1; i <= 3; i++) {
			if (Integer.parseInt(rgb.group(i)) > 255) {
				return null;
			}
		}
		return (rgb.group(4) != null)
				? "rgba(" + rgb.group(1) + ", " + rgb.group(2) + ", " + rgb.group(3) + ", " + rgb.group(4) + ")"
				: "rgb(" + rgb.group(1) + ", " + rgb.group(2) + ", " + rgb.group(3) + ")";
	}

	// ---------------------------------------------------------------- reduced mode (product additional info)

	private static final List<String> INFO_NODES = List.of("paragraph", "bulletList", "orderedList", "listItem",
			"table", "tableRow", "tableHeader", "tableCell", "text");

	private static final List<String> INFO_MARKS = List.of("bold", "italic", "link");

	/**
	 * The product "additional information" body: the Legal allow-list reduced to paragraph, lists,
	 * table, text with bold, italic and link. No attributes except the link's href.
	 * @throws IllegalArgumentException not a Tiptap document, or nested too deep
	 */
	public static ObjectNode cleanInfo(JsonNode doc) {
		ObjectNode full = clean(doc);
		ObjectNode reduced = empty();
		reduceChildren(full, (ArrayNode) reduced.get("content"));
		return reduced;
	}

	/** The HTML of a reduced document ({@link #cleanInfo}): p ul ol li table thead tbody tr th td strong em a. */
	public static String htmlInfo(JsonNode doc) {
		StringBuilder html = new StringBuilder();
		JsonNode content = doc.get("content");
		if (content != null && content.isArray()) {
			for (JsonNode child : content) {
				renderReduced(child, html);
			}
		}
		return html.toString();
	}

	private static void reduceChildren(JsonNode node, ArrayNode into) {
		JsonNode content = node.get("content");
		if (content == null || !content.isArray()) {
			return;
		}
		for (JsonNode child : content) {
			String type = text(child.get("type"));
			if (type == null || !INFO_NODES.contains(type)) {
				continue;
			}
			ObjectNode kept = NODES.objectNode();
			kept.put("type", type);
			if ("text".equals(type)) {
				kept.put("text", text(child.get("text")));
				ArrayNode marks = NODES.arrayNode();
				for (JsonNode mark : child.path("marks")) {
					if (INFO_MARKS.contains(text(mark.get("type")))) {
						marks.add(mark.deepCopy());
					}
				}
				if (!marks.isEmpty()) {
					kept.set("marks", marks);
				}
			}
			else {
				reduceChildren(child, kept.putArray("content"));
			}
			into.add(kept);
		}
	}

	/** Like {@link #render} without attributes, colgroup or the tags the reduced list leaves out. */
	private static void renderReduced(JsonNode node, StringBuilder html) {
		String type = text(node.get("type"));
		if (type == null) {
			return;
		}
		switch (type) {
			case "text" -> renderText(node, html);
			case "table" -> {
				List<JsonNode> head = new ArrayList<>();
				List<JsonNode> body = new ArrayList<>();
				for (JsonNode row : node.path("content")) {
					(body.isEmpty() && headerRow(row) ? head : body).add(row);
				}
				html.append("<table>");
				if (!head.isEmpty()) {
					html.append("<thead>");
					head.forEach((row) -> renderReduced(row, html));
					html.append("</thead>");
				}
				if (!body.isEmpty()) {
					html.append("<tbody>");
					body.forEach((row) -> renderReduced(row, html));
					html.append("</tbody>");
				}
				html.append("</table>");
			}
			default -> {
				String tag = switch (type) {
					case "paragraph" -> "p";
					case "bulletList" -> "ul";
					case "orderedList" -> "ol";
					case "listItem" -> "li";
					case "tableRow" -> "tr";
					case "tableHeader" -> "th";
					case "tableCell" -> "td";
					default -> null;
				};
				if (tag == null) {
					return;
				}
				html.append('<').append(tag).append('>');
				for (JsonNode child : node.path("content")) {
					renderReduced(child, html);
				}
				html.append("</").append(tag).append('>');
			}
		}
	}

	/** The size of a JSON value, in UTF-8 bytes. */
	public static int bytes(JsonNode value) {
		return value.toString().getBytes(StandardCharsets.UTF_8).length;
	}

	// ---------------------------------------------------------------- HTML

	/** The HTML of a clean document ({@link #clean}); the values are checked again here. */
	public static String html(JsonNode doc) {
		StringBuilder html = new StringBuilder();
		renderChildren(doc, html);
		return html.toString();
	}

	private static void renderChildren(JsonNode node, StringBuilder html) {
		JsonNode content = node.get("content");
		if (content != null && content.isArray()) {
			for (JsonNode child : content) {
				render(child, html);
			}
		}
	}

	private static void render(JsonNode node, StringBuilder html) {
		String type = text(node.get("type"));
		if (type == null) {
			return;
		}
		JsonNode attrs = node.path("attrs");
		switch (type) {
			case "text" -> renderText(node, html);
			case "hardBreak" -> html.append("<br>");
			case "horizontalRule" -> html.append("<hr>");
			case "heading" -> {
				int level = Math.max(1, Math.min(3, attrs.path("level").asInt(1)));
				wrap("h" + level, align(attrs), node, html);
			}
			case "paragraph" -> wrap("p", align(attrs), node, html);
			case "bulletList" -> wrap("ul", "", node, html);
			case "orderedList" -> wrap("ol", "", node, html);
			case "listItem" -> wrap("li", "", node, html);
			case "blockquote" -> wrap("blockquote", "", node, html);
			case "table" -> renderTable(node, html);
			case "tableRow" -> wrap("tr", "", node, html);
			case "tableHeader" -> wrap("th", cellAttributes(attrs), node, html);
			case "tableCell" -> wrap("td", cellAttributes(attrs), node, html);
			case "image" -> renderImage(attrs, html);
			default -> {
			}
		}
	}

	private static void wrap(String tag, String attributes, JsonNode node, StringBuilder html) {
		html.append('<').append(tag).append(attributes).append('>');
		renderChildren(node, html);
		html.append("</").append(tag).append('>');
	}

	private static String align(JsonNode attrs) {
		String align = text(attrs.get("textAlign"));
		return (align != null && TEXT_ALIGNS.contains(align)) ? " style=\"text-align:" + align + "\"" : "";
	}

	/** colspan, rowspan, and style="width:Npx" when the cell has its widths. */
	private static String cellAttributes(JsonNode attrs) {
		int colspan = span(attrs.get("colspan"));
		int rowspan = span(attrs.get("rowspan"));
		List<Integer> widths = colwidth(attrs.get("colwidth"), colspan);
		return ((colspan > 1) ? " colspan=\"" + colspan + "\"" : "") + ((rowspan > 1) ? " rowspan=\"" + rowspan + "\"" : "")
				+ ((widths != null) ? " style=\"width:" + widths.stream().mapToInt(Integer::intValue).sum() + "px\"" : "");
	}

	/**
	 * Like the editor: one col per column of the first row, style width:Npx when the cell has its
	 * width, else min-width:25px.
	 */
	private static void renderColgroup(JsonNode firstRow, StringBuilder html) {
		JsonNode cells = (firstRow != null) ? firstRow.get("content") : null;
		if (cells == null || !cells.isArray() || cells.isEmpty()) {
			return;
		}
		html.append("<colgroup>");
		for (JsonNode cell : cells) {
			JsonNode attrs = cell.path("attrs");
			int colspan = span(attrs.get("colspan"));
			List<Integer> widths = colwidth(attrs.get("colwidth"), colspan);
			for (int i = 0; i < colspan; i++) {
				html.append((widths != null) ? "<col style=\"width:" + widths.get(i) + "px\">"
						: "<col style=\"min-width:" + CELL_MIN_WIDTH + "px\">");
			}
		}
		html.append("</colgroup>");
	}

	/** The first rows made only of header cells go in thead, the rest in tbody. */
	private static void renderTable(JsonNode table, StringBuilder html) {
		List<JsonNode> head = new ArrayList<>();
		List<JsonNode> body = new ArrayList<>();
		JsonNode rows = table.get("content");
		if (rows != null && rows.isArray()) {
			for (JsonNode row : rows) {
				if (!"tableRow".equals(text(row.get("type")))) {
					continue;
				}
				(body.isEmpty() && headerRow(row) ? head : body).add(row);
			}
		}
		html.append("<table>");
		renderColgroup(!head.isEmpty() ? head.get(0) : (!body.isEmpty() ? body.get(0) : null), html);
		if (!head.isEmpty()) {
			html.append("<thead>");
			head.forEach((row) -> render(row, html));
			html.append("</thead>");
		}
		if (!body.isEmpty()) {
			html.append("<tbody>");
			body.forEach((row) -> render(row, html));
			html.append("</tbody>");
		}
		html.append("</table>");
	}

	private static boolean headerRow(JsonNode row) {
		JsonNode cells = row.get("content");
		if (cells == null || !cells.isArray() || cells.isEmpty()) {
			return false;
		}
		for (JsonNode cell : cells) {
			if (!"tableHeader".equals(text(cell.get("type")))) {
				return false;
			}
		}
		return true;
	}

	private static void renderImage(JsonNode attrs, StringBuilder html) {
		String src = imageSrc(text(attrs.get("src")));
		if (src == null) {
			return;
		}
		html.append("<img src=\"").append(escape(src)).append('"');
		String alt = text(attrs.get("alt"));
		html.append(" alt=\"").append(escape((alt != null) ? alt : "")).append('"');
		String width = text(attrs.get("width"));
		if (width != null && IMAGE_WIDTHS.contains(width)) {
			html.append(" width=\"").append(width).append('"');
		}
		String align = text(attrs.get("align"));
		if (align != null && IMAGE_ALIGNS.contains(align)) {
			html.append(" align=\"").append(align).append('"');
		}
		html.append('>');
	}

	/** Marks in the fixed {@link #MARK_TAGS} order. */
	private static void renderText(JsonNode node, StringBuilder html) {
		List<String> close = new ArrayList<>();
		JsonNode marks = node.get("marks");
		for (Map.Entry<String, String> entry : MARK_TAGS.entrySet()) {
			JsonNode mark = findMark(marks, entry.getKey());
			if (mark == null) {
				continue;
			}
			String tag = entry.getValue();
			String attributes = "";
			JsonNode attrs = mark.path("attrs");
			switch (entry.getKey()) {
				case "link" -> {
					String href = safeHref(text(attrs.get("href")));
					if (href == null) {
						continue;
					}
					attributes = " href=\"" + escape(href) + "\" rel=\"" + LINK_REL + "\"";
				}
				case "textStyle" -> {
					String color = safeColor(text(attrs.get("color")));
					if (color == null) {
						continue;
					}
					attributes = " style=\"color:" + color + "\"";
				}
				case "highlight" -> {
					String color = safeColor(text(attrs.get("color")));
					attributes = (color != null) ? " style=\"background-color:" + color + "\"" : "";
				}
				default -> {
				}
			}
			html.append('<').append(tag).append(attributes).append('>');
			close.add(0, tag);
		}
		html.append(escape(String.valueOf(text(node.get("text")))));
		close.forEach((tag) -> html.append("</").append(tag).append('>'));
	}

	private static JsonNode findMark(JsonNode marks, String type) {
		if (marks == null || !marks.isArray()) {
			return null;
		}
		for (JsonNode mark : marks) {
			if (type.equals(text(mark.get("type")))) {
				return mark;
			}
		}
		return null;
	}

	/** HTML text and attribute escaping. */
	static String escape(String value) {
		StringBuilder out = new StringBuilder(value.length());
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '&' -> out.append("&amp;");
				case '<' -> out.append("&lt;");
				case '>' -> out.append("&gt;");
				case '"' -> out.append("&quot;");
				case '\'' -> out.append("&#39;");
				default -> out.append(c);
			}
		}
		return out.toString();
	}

	private static String text(JsonNode value) {
		return (value != null && value.isString()) ? value.asString() : null;
	}

	private static Map<String, String> linked(String... pairs) {
		Map<String, String> map = new java.util.LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			map.put(pairs[i], pairs[i + 1]);
		}
		return java.util.Collections.unmodifiableMap(map);
	}

}
