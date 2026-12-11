package ma.atlaswings.backoffice;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * The prod profile: API docs and Swagger UI must not be reachable, the owner bootstrap
 * works, and the cookies are Secure. The datasource variables are only there so the prod
 * config resolves; Testcontainers gives the real DB.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "SPRING_DATASOURCE_URL=jdbc:postgresql://unused:5432/unused",
				"SPRING_DATASOURCE_USERNAME=unused", "SPRING_DATASOURCE_PASSWORD=unused",
				"APP_BASE_URL=https://app.example.test", "RESEND_API_KEY=re_test_placeholder",
				"APP_TOTP_ENCRYPTION_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
				// No network in tests: the login bot check is off here (FakeTurnstile covers it elsewhere).
				"TURNSTILE_ENABLED=false",
				"app.bootstrap.password-file=" + ProdProfileIntegrationTests.BOOTSTRAP_FILE })
@ActiveProfiles("prod")
@Import(TestcontainersConfiguration.class)
class ProdProfileIntegrationTests {

	static final String BOOTSTRAP_FILE = "target/test-bootstrap-prod/owner-password.txt";

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	/** A file left by an earlier run would stop the bootstrap. */
	@BeforeAll
	static void removeOldBootstrapFile() throws Exception {
		Files.deleteIfExists(Path.of(BOOTSTRAP_FILE));
	}

	@ParameterizedTest
	@ValueSource(strings = { "/v3/api-docs", "/v3/api-docs/swagger-config", "/swagger-ui.html",
			"/swagger-ui/index.html" })
	void apiDocsAreOffInProd(String path) throws Exception {
		assertThat(send(HttpRequest.newBuilder(uri(path)).GET()).statusCode()).isIn(401, 403, 404);
	}

	@Test
	void bootstrapOwnerCanLogInAndCookiesAreSecure() throws Exception {
		Matcher password = Pattern.compile("password: (\\S+)").matcher(Files.readString(Path.of(BOOTSTRAP_FILE)));
		assertThat(password.find()).isTrue();

		// Secure cookies are not sent back over plain http, so pass the CSRF cookie by hand.
		HttpResponse<String> csrf = send(HttpRequest.newBuilder(uri("/api/auth/csrf")).GET());
		String xsrfCookie = cookie(csrf.headers().allValues("Set-Cookie"), "XSRF-TOKEN");
		assertThat(xsrfCookie).contains("Secure").contains("SameSite=Lax");
		String token = xsrfCookie.substring("XSRF-TOKEN=".length(), xsrfCookie.indexOf(';'));

		HttpResponse<String> login = send(HttpRequest.newBuilder(uri("/api/auth/login"))
			.header("Content-Type", "application/json")
			.header("Cookie", "XSRF-TOKEN=" + token)
			.header("X-XSRF-TOKEN", token)
			.POST(HttpRequest.BodyPublishers
				.ofString("{\"email\":\"admin@atlaswings.ma\",\"password\":\"" + password.group(1) + "\"}")));

		assertThat(login.statusCode()).isEqualTo(200);
		assertThat(login.body()).contains("\"role\":\"OWNER\"");
		assertThat(cookie(login.headers().allValues("Set-Cookie"), "SESSION")).contains("Secure")
			.contains("HttpOnly")
			.contains("SameSite=Lax");
	}

	private static String cookie(List<String> setCookies, String name) {
		return setCookies.stream().filter((c) -> c.startsWith(name + "=")).findFirst().orElseThrow();
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + this.port + path);
	}

}
