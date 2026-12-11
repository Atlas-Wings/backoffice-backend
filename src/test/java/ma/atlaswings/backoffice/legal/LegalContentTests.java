package ma.atlaswings.backoffice.legal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The Tiptap JSON allow-list and its HTML: nothing outside the list passes, every text is escaped. */
class LegalContentTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void everyAllowedBlockAndMarkBecomesItsTag() {
		String html = html("""
				{"type":"doc","content":[
				 {"type":"heading","attrs":{"level":1},"content":[{"type":"text","text":"Privacy"}]},
				 {"type":"heading","attrs":{"level":2},"content":[{"type":"text","text":"Data"}]},
				 {"type":"heading","attrs":{"level":3},"content":[{"type":"text","text":"Cookies"}]},
				 {"type":"paragraph","content":[
				   {"type":"text","text":"Bold","marks":[{"type":"bold"}]},
				   {"type":"text","text":" all ","marks":[{"type":"italic"},{"type":"underline"},{"type":"bold"}]},
				   {"type":"hardBreak"},
				   {"type":"text","text":"mail us","marks":[{"type":"link","attrs":{"href":"mailto:hi@example.com","target":"_blank"}}]}]},
				 {"type":"bulletList","content":[{"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"a"}]}]}]},
				 {"type":"orderedList","attrs":{"start":3},"content":[{"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"b"}]}]}]},
				 {"type":"blockquote","content":[{"type":"paragraph","content":[{"type":"text","text":"q"}]}]},
				 {"type":"horizontalRule"}]}""");
		assertThat(html).isEqualTo("<h1>Privacy</h1><h2>Data</h2><h3>Cookies</h3>"
				+ "<p><strong>Bold</strong><strong><em><u> all </u></em></strong><br>"
				+ "<a href=\"mailto:hi@example.com\" rel=\"noopener noreferrer nofollow\">mail us</a></p>" + "<ul><li><p>a</p></li></ul>"
				+ "<ol><li><p>b</p></li></ol>" + "<blockquote><p>q</p></blockquote><hr>");
	}

	@Test
	void scriptsAttributesAndBadLinksNeverPass() {
		String html = html("""
				{"type":"doc","content":[
				 {"type":"paragraph","attrs":{"style":"x","onclick":"alert(1)"},"content":[
				   {"type":"text","text":"<script>alert('x')</script> & \\"q\\""},
				   {"type":"text","text":"js","marks":[{"type":"link","attrs":{"href":"javascript:alert(1)"}}]},
				   {"type":"text","text":"data","marks":[{"type":"link","attrs":{"href":"data:text/html,<b>"}}]},
				   {"type":"text","text":"sp","marks":[{"type":"link","attrs":{"href":"https://a.example/x\\" onmouseover=\\"y"}}]},
				   {"type":"text","text":"ok","marks":[{"type":"link","attrs":{"href":"https://a.example/?a=1&b=2"}},{"type":"code"},{"type":"textStyle","attrs":{"color":"red"}}]}]},
				 {"type":"image","attrs":{"src":"ftp://evil.example/x.png"}},
				 {"type":"codeBlock","content":[{"type":"text","text":"hidden"}]},
				 {"type":"heading","attrs":{"level":6},"content":[{"type":"text","text":"Six"}]},
				 {"type":"paragraph","content":[{"type":"text","text":"x","marks":[{"type":"bold"},{"type":"bold"}]}]}]}""");
		assertThat(html).isEqualTo("<p>&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;q&quot;"
				+ "jsdatasp<a href=\"https://a.example/?a=1&amp;b=2\" rel=\"noopener noreferrer nofollow\"><code>ok</code></a></p><h3>Six</h3><p><strong>x</strong></p>");
		assertThat(html).doesNotContain("<script", "javascript:", "onclick", "onmouseover", "style", "img", "hidden");
	}

	@Test
	void theCleanJsonKeepsOnlyTheAllowList() {
		JsonNode clean = LegalContent.clean(JSON.readTree("""
				{"type":"doc","attrs":{"x":1},"content":[
				 {"type":"paragraph","attrs":{"textAlign":"center"},"content":[
				   {"type":"text","text":"a","marks":[{"type":"link","attrs":{"href":" https://a.example ","rel":"x"}},{"type":"strike"},{"type":"spellcheck"}]},
				   {"type":"text","text":""}, {"type":"mention","attrs":{"id":"u1"}}]}]}"""));
		assertThat(clean.toString()).isEqualTo("{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"attrs\":{\"textAlign\":\"center\"},\"content\":["
				+ "{\"type\":\"text\",\"text\":\"a\",\"marks\":[{\"type\":\"link\",\"attrs\":{\"href\":\"https://a.example\"}},{\"type\":\"strike\"}]}]}]}");
		assertThat(LegalContent.html(LegalContent.clean(JSON.readTree("{\"type\":\"doc\"}")))).isEmpty();
	}

	@Test
	void notADocumentOrTooDeepIsRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> LegalContent.clean(JSON.readTree("\"<p>hi</p>\"")))
			.withMessageStartingWith("content: a Tiptap document");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> LegalContent.clean(JSON.readTree("{\"type\":\"paragraph\"}")));
		String deep = "{\"type\":\"text\",\"text\":\"x\"}";
		for (int i = 0; i < 50; i++) {
			deep = "{\"type\":\"blockquote\",\"content\":[" + deep + "]}";
		}
		String doc = "{\"type\":\"doc\",\"content\":[" + deep + "]}";
		assertThatIllegalArgumentException().isThrownBy(() -> LegalContent.clean(JSON.readTree(doc)))
			.withMessage("content: nested 40 levels at most");
	}

	@Test
	void tablesWithHeaderRowsAndMergedCells() {
		String html = html("""
				{"type":"doc","content":[{"type":"table","attrs":{"style":"x"},"content":[
				 {"type":"tableRow","content":[
				   {"type":"tableHeader","attrs":{"colspan":2,"rowspan":1,"colwidth":[100]},"content":[{"type":"paragraph","content":[{"type":"text","text":"Data"}]}]},
				   {"type":"tableHeader","content":[{"type":"paragraph","content":[{"type":"text","text":"Kept"}]}]}]},
				 {"type":"tableRow","content":[
				   {"type":"tableCell","attrs":{"rowspan":2,"colspan":999},"content":[{"type":"paragraph","content":[{"type":"text","text":"Name"}]}]},
				   {"type":"tableHeader","content":[]},
				   {"type":"tableCell","attrs":{"colspan":"3\\" onclick=\\"x"},"content":[]}]},
				 {"type":"paragraph","content":[{"type":"text","text":"not a row"}]}]}]}""");
		assertThat(html).isEqualTo("<table><colgroup><col style=\"min-width:25px\"><col style=\"min-width:25px\"><col style=\"min-width:25px\"></colgroup><thead><tr><th colspan=\"2\"><p>Data</p></th><th><p>Kept</p></th></tr></thead>"
				+ "<tbody><tr><td rowspan=\"2\"><p>Name</p></td><th></th><td></td></tr></tbody></table>");
	}

	@Test
	void columnWidthsBecomeColgroupAndCellWidthsInPxOnly() {
		String json = """
				{"type":"doc","content":[{"type":"table","content":[
				 {"type":"tableRow","content":[
				   {"type":"tableCell","attrs":{"colspan":2,"colwidth":[120,80]},"content":[]},
				   {"type":"tableCell","attrs":{"colwidth":null},"content":[]},
				   {"type":"tableCell","attrs":{"colwidth":["90px"]},"content":[]},
				   {"type":"tableCell","attrs":{"colwidth":[5000]},"content":[]}]},
				 {"type":"tableRow","content":[
				   {"type":"tableCell","attrs":{"colwidth":[120],"style":"width:1px;background:url(x)"},"content":[]}]}]}]}""";
		assertThat(html(json)).isEqualTo("<table><colgroup><col style=\"width:120px\"><col style=\"width:80px\">"
				+ "<col style=\"min-width:25px\"><col style=\"min-width:25px\"><col style=\"min-width:25px\"></colgroup>"
				+ "<tbody><tr><td colspan=\"2\" style=\"width:200px\"></td><td></td><td></td><td></td></tr>"
				+ "<tr><td style=\"width:120px\"></td></tr></tbody></table>");
		// The JSON keeps the widths, so the editor gets them back.
		JsonNode clean = LegalContent.clean(JSON.readTree(json));
		JsonNode first = clean.get("content").get(0).get("content").get(0).get("content").get(0);
		assertThat(first.get("attrs").toString()).isEqualTo("{\"colspan\":2,\"rowspan\":1,\"colwidth\":[120,80]}");
	}

	@Test
	void everyLinkGetsTheForcedRel() {
		assertThat(html("""
				{"type":"doc","content":[{"type":"paragraph","content":[
				 {"type":"text","text":"site","marks":[{"type":"link","attrs":{"href":"https://a.example","rel":"opener","target":"_blank"}}]}]}]}"""))
			.isEqualTo("<p><a href=\"https://a.example\" rel=\"noopener noreferrer nofollow\">site</a></p>");
	}

	@Test
	void textAlignOnHeadingsAndParagraphsOnly() {
		assertThat(html("""
				{"type":"doc","content":[
				 {"type":"heading","attrs":{"level":2,"textAlign":"center"},"content":[{"type":"text","text":"a"}]},
				 {"type":"paragraph","attrs":{"textAlign":"justify"},"content":[{"type":"text","text":"b"}]},
				 {"type":"paragraph","attrs":{"textAlign":"right;background:url(https://evil.example/x)"},"content":[{"type":"text","text":"c"}]},
				 {"type":"blockquote","attrs":{"textAlign":"center"},"content":[]}]}"""))
			.isEqualTo("<h2 style=\"text-align:center\">a</h2><p style=\"text-align:justify\">b</p><p>c</p>"
					+ "<blockquote></blockquote>");
	}

	@Test
	void colourAndHighlightAreHexOrRgbOnly() {
		assertThat(html("""
				{"type":"doc","content":[{"type":"paragraph","content":[
				 {"type":"text","text":"a","marks":[{"type":"textStyle","attrs":{"color":"#E11D48","fontFamily":"Comic"}}]},
				 {"type":"text","text":"b","marks":[{"type":"textStyle","attrs":{"color":"rgb(10, 20,30)"}}]},
				 {"type":"text","text":"c","marks":[{"type":"highlight","attrs":{"color":"rgba(250,204,21,0.5)"}}]},
				 {"type":"text","text":"d","marks":[{"type":"highlight"}]},
				 {"type":"text","text":"e","marks":[{"type":"textStyle","attrs":{"color":"red"}}]},
				 {"type":"text","text":"f","marks":[{"type":"textStyle","attrs":{"color":"rgb(300,0,0)"}}]},
				 {"type":"text","text":"g","marks":[{"type":"highlight","attrs":{"color":"url(https://evil.example/x)"}}]},
				 {"type":"text","text":"h","marks":[{"type":"textStyle","attrs":{"color":"#fff;background-image:url(x)"}}]}]}]}"""))
			.isEqualTo("<p><span style=\"color:#e11d48\">a</span><span style=\"color:rgb(10, 20, 30)\">b</span>"
					+ "<mark style=\"background-color:rgba(250, 204, 21, 0.5)\">c</mark><mark>d</mark>ef<mark>g</mark>h</p>");
	}

	@Test
	void strikeSupSubAndCode() {
		assertThat(html("""
				{"type":"doc","content":[{"type":"paragraph","content":[
				 {"type":"text","text":"old","marks":[{"type":"strike"}]},
				 {"type":"text","text":"2","marks":[{"type":"superscript"}]},
				 {"type":"text","text":"0","marks":[{"type":"subscript"}]},
				 {"type":"text","text":"x<y","marks":[{"type":"code"},{"type":"bold"}]}]}]}"""))
			.isEqualTo("<p><s>old</s><sup>2</sup><sub>0</sub><strong><code>x&lt;y</code></strong></p>");
	}

	@Test
	void listsNest() {
		assertThat(html("""
				{"type":"doc","content":[{"type":"bulletList","content":[{"type":"listItem","content":[
				 {"type":"paragraph","content":[{"type":"text","text":"a"}]},
				 {"type":"orderedList","content":[{"type":"listItem","content":[
				   {"type":"paragraph","content":[{"type":"text","text":"a.1"}]},
				   {"type":"bulletList","content":[{"type":"listItem","content":[{"type":"paragraph","content":[{"type":"text","text":"deep"}]}]}]}]}]}]}]}]}"""))
			.isEqualTo("<ul><li><p>a</p><ol><li><p>a.1</p><ul><li><p>deep</p></li></ul></li></ol></li></ul>");
	}

	@Test
	void imagesByHttpUrlWithAltWidthAndAlign() {
		assertThat(html("""
				{"type":"doc","content":[
				 {"type":"image","attrs":{"src":"https://cdn.example/map.png","alt":"Our \\"office\\"","width":"medium","align":"center","title":"t","onerror":"alert(1)"}},
				 {"type":"image","attrs":{"src":"http://cdn.example/a.png","width":"300px","align":"middle"}},
				 {"type":"image","attrs":{"src":"javascript:alert(1)","alt":"x"}},
				 {"type":"image","attrs":{"src":"data:image/png;base64,AAAA"}},
				 {"type":"image","attrs":{"src":"https://cdn.example/x.png\\" onerror=\\"alert(1)"}},
				 {"type":"image"}]}"""))
			.isEqualTo("<img src=\"https://cdn.example/map.png\" alt=\"Our &quot;office&quot;\" width=\"medium\" "
					+ "align=\"center\"><img src=\"http://cdn.example/a.png\" alt=\"\">");
	}

	@Test
	void xssTriesAreStripped() {
		String html = html("""
				{"type":"doc","content":[{"type":"paragraph","content":[
				 {"type":"text","text":"a","marks":[{"type":"link","attrs":{"href":"JavaScript:alert(document.cookie)"}}]},
				 {"type":"text","text":"b","marks":[{"type":"link","attrs":{"href":" javascript:alert(1)"}}]},
				 {"type":"text","text":"c","marks":[{"type":"link","attrs":{"href":"https://x.example\\" onclick=\\"alert(1)"}}]},
				 {"type":"text","text":"<img src=x onerror=alert(1)>"},
				 {"type":"text","text":"d","marks":[{"type":"textStyle","attrs":{"color":"expression(alert(1))","style":"background:url(javascript:alert(1))"}}]},
				 {"type":"text","text":"e","marks":[{"type":"highlight","attrs":{"color":"#000\\" onmouseover=\\"x"}}]}]},
				 {"type":"image","attrs":{"src":"https://cdn.example/x.png","onerror":"alert(1)","style":"background:url(javascript:alert(1))"}},
				 {"type":"html","content":"<script>alert(1)</script>"},
				 {"type":"iframe","attrs":{"src":"https://evil.example"}}]}""");
		assertThat(html).isEqualTo("<p>abc&lt;img src=x onerror=alert(1)&gt;d<mark>e</mark></p>"
				+ "<img src=\"https://cdn.example/x.png\" alt=\"\">");
		assertThat(html).doesNotContainIgnoringCase("javascript").doesNotContain("onerror=\"", "url(", "<script",
				"iframe", "onclick", "onmouseover");
	}

	private static String html(String json) {
		return LegalContent.html(LegalContent.clean(JSON.readTree(json)));
	}

}
