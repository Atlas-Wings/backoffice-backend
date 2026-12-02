package ma.atlaswings.backoffice.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;

import ma.atlaswings.backoffice.common.ApiException;
import org.junit.jupiter.api.Test;

/** Pure rules: website addresses, logo files, the link builder, dev-only sample data. */
class ConfigRulesTests {

	@Test
	void websitesAreHttpsDomainsOnly() {
		assertThat(Websites.normalize("atlaswings.ma")).isEqualTo("https://atlaswings.ma");
		assertThat(Websites.normalize(" HTTPS://Www.AtlasWings.MA// ")).isEqualTo("https://www.atlaswings.ma");
		assertThat(Websites.normalize("book.xn--mgbc0a9azcg")).isEqualTo("https://book.xn--mgbc0a9azcg");
		for (String bad : new String[] { "", "http://atlaswings.ma", "ftp://atlaswings.ma", "atlaswings",
				"atlaswings.ma/page", "atlaswings.ma?x=1", "atlaswings.ma:8443", "user@atlaswings.ma", "-bad.ma",
				"atlas wings.ma", "atlaswings.m" }) {
			assertThatThrownBy(() -> Websites.normalize(bad)).as(bad)
				.isInstanceOfSatisfying(ApiException.class, (ex) -> assertThat(ex.getCode()).isEqualTo("invalid_website"));
		}
	}

	@Test
	void logosArePngWebpOrPlainSvg() {
		assertThat(LogoFiles.check(new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1 }))
			.isEqualTo("image/png");
		assertThat(LogoFiles.check("RIFF1234WEBPVP8 ".getBytes(StandardCharsets.US_ASCII))).isEqualTo("image/webp");
		assertThat(LogoFiles.check(new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0 })).isEqualTo("image/jpeg");
		assertThat(LogoFiles.check(new byte[] { 0, 0, 1, 0, 1, 0 })).isEqualTo("image/x-icon");
		assertThat(LogoFiles.check(bytes("<?xml version=\"1.0\"?><svg><use href=\"#a\"/></svg>")))
			.isEqualTo("image/svg+xml");
		for (String bad : new String[] { "<svg><script>x</script></svg>", "<svg onload=\"x()\"></svg>",
				"<svg><a href=\"https://evil.example\">x</a></svg>", "<svg><image xlink:href='http://x/a.png'/></svg>",
				"<svg><foreignObject></foreignObject></svg>", "<!DOCTYPE svg [<!ENTITY x \"y\">]><svg></svg>",
				"GIF89a", "<html></html>" }) {
			assertThatThrownBy(() -> LogoFiles.check(bytes(bad))).as(bad)
				.isInstanceOfSatisfying(ApiException.class, (ex) -> assertThat(ex.getCode()).isEqualTo("invalid_logo"));
		}
		assertThatThrownBy(() -> LogoFiles.check(new byte[LogoFiles.MAX_BYTES + 1]))
			.isInstanceOfSatisfying(ApiException.class, (ex) -> assertThat(ex.getCode()).isEqualTo("file_too_large"));
	}

	@Test
	void linkBuilder() {
		assertThat(TrackingLinks.build("https://atlas.ma", "/tours/marrakech", "ig", "summer-2026", "brand_ab12cd34"))
			.isEqualTo("https://atlas.ma/tours/marrakech?utm_source=ig&utm_medium=ig&utm_campaign=summer-2026"
					+ "&aw_brand=brand_ab12cd34");
		assertThat(TrackingLinks.build("https://atlas.ma", null, "fb", null, "brand_ab12cd34"))
			.isEqualTo("https://atlas.ma/?utm_source=fb&utm_medium=fb&aw_brand=brand_ab12cd34");
		assertThat(TrackingLinks.build("https://atlas.ma", "  ", "fb", " ", "brand_ab12cd34"))
			.isEqualTo("https://atlas.ma/?utm_source=fb&utm_medium=fb&aw_brand=brand_ab12cd34");
		assertThat(TrackingLinks.build("https://atlas.ma", "fr/excursions/", "fb", "x", "brand_ab12cd34"))
			.startsWith("https://atlas.ma/fr/excursions/?utm_source=fb");
		for (String bad : new String[] { "a?b", "a#b", "a b", "a//b", "<x>" }) {
			assertThatThrownBy(() -> TrackingLinks.build("https://atlas.ma", bad, "fb", null, "brand_x")).as(bad)
				.isInstanceOfSatisfying(ApiException.class, (ex) -> assertThat(ex.getCode()).isEqualTo("invalid_path"));
		}
		for (String bad : new String[] { "Summer", "summer 2026", "été", "x".repeat(61) }) {
			assertThatThrownBy(() -> TrackingLinks.build("https://atlas.ma", "", "fb", bad, "brand_x")).as(bad)
				.isInstanceOfSatisfying(ApiException.class,
						(ex) -> assertThat(ex.getCode()).isEqualTo("invalid_campaign"));
		}
	}

	@Test
	void sampleVisitsAreDevOnly() {
		assertThat(DevChannelVisits.class.getAnnotation(org.springframework.context.annotation.Profile.class).value())
			.containsExactly("dev");
	}

	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

}
