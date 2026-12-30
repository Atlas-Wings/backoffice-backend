package ma.atlaswings.backoffice.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;

/** The public CORS rule always lets the back office in (its "Try a price" for transfers), prod-like settings. */
class PublicCorsTests {

	@Test
	void theBackOfficeIsAllowedOnPublicPathsWithProdSettings() {
		CorsConfiguration config = SecurityConfig
			.publicCors(List.of("https://book.atlaswings.ma", "https://transfer.atlaswings.ma"),
					"https://hub.atlaswings.ma/")
			.getCorsConfiguration(new MockHttpServletRequest("POST", "/api/public/transfer/quote"));
		assertThat(config).isNotNull();
		assertThat(config.checkOrigin("https://hub.atlaswings.ma")).isEqualTo("https://hub.atlaswings.ma");
		assertThat(config.checkOrigin("https://transfer.atlaswings.ma")).isEqualTo("https://transfer.atlaswings.ma");
		assertThat(config.checkOrigin("https://evil.example")).isNull();
		assertThat(config.getAllowCredentials()).isFalse();
		assertThat(SecurityConfig.origin("http://localhost:3000/x")).isEqualTo("http://localhost:3000");
		assertThat(SecurityConfig.origin("not a url")).isNull();
	}

	@Test
	void brandSitesMayReadTheCatalogOnly() {
		var source = SecurityConfig.publicCors(List.of("https://book.atlaswings.ma"), "https://hub.atlaswings.ma",
				List.of("https://daytrip.ma", "https://www.daytrip.ma", "https://*.vercel.app"));
		CorsConfiguration catalog = source.getCorsConfiguration(new MockHttpServletRequest("GET", "/api/public/catalog"));
		assertThat(catalog.checkOrigin("https://daytrip.ma")).isEqualTo("https://daytrip.ma");
		assertThat(catalog.checkOrigin("https://www.daytrip.ma")).isEqualTo("https://www.daytrip.ma");
		assertThat(catalog.checkOrigin("https://website-daytrip-git-main.vercel.app")).isNotNull();
		assertThat(catalog.checkOrigin("https://evil.example")).isNull();
		assertThat(catalog.checkHttpMethod(org.springframework.http.HttpMethod.GET)).isNotNull();
		assertThat(catalog.checkHttpMethod(org.springframework.http.HttpMethod.POST)).isNull();
		assertThat(source.getCorsConfiguration(new MockHttpServletRequest("GET", "/api/public/catalog/products/x"))
			.checkOrigin("https://daytrip.ma")).isNotNull();
		// The forms' paths stay closed to the brand sites.
		CorsConfiguration quote = source
			.getCorsConfiguration(new MockHttpServletRequest("POST", "/api/public/transfer/quote"));
		assertThat(quote.checkOrigin("https://daytrip.ma")).isNull();
		// "My booking" (owner, 2026-12-30): the brand sites may POST it, nothing else; Retry-After readable.
		CorsConfiguration mine = source.getCorsConfiguration(new MockHttpServletRequest("POST", "/api/public/my-booking"));
		assertThat(mine.checkOrigin("https://daytrip.ma")).isEqualTo("https://daytrip.ma");
		assertThat(mine.checkOrigin("https://www.daytrip.ma")).isEqualTo("https://www.daytrip.ma");
		assertThat(mine.checkOrigin("https://evil.example")).isNull();
		assertThat(mine.checkHttpMethod(org.springframework.http.HttpMethod.POST)).isNotNull();
		assertThat(mine.checkHttpMethod(org.springframework.http.HttpMethod.GET)).isNull();
		assertThat(mine.getExposedHeaders()).contains("Retry-After");
		assertThat(mine.getAllowCredentials()).isFalse();
	}

}
