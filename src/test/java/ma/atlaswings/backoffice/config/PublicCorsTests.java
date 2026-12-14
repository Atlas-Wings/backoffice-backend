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

}
