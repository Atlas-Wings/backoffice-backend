package ma.atlaswings.backoffice.configuration.logo;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * One plain GET, replaceable in tests. The real one never follows redirects (the caller
 * checks every hop), sends no cookies and no credentials, and stops after 5 seconds.
 */
@FunctionalInterface
public interface HttpTransport {

	Duration TIMEOUT = Duration.ofSeconds(5);

	String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
			+ "Chrome/131.0.0.0 Safari/537.36 AtlasWingsBackoffice/1.0";

	/**
	 * @param maxBytes read at most maxBytes + 1 bytes of the body (more = too large)
	 */
	Response get(URI uri, int maxBytes) throws IOException;

	/**
	 * @param location the Location header (redirects), or null
	 * @param contentType the Content-Type header, or null
	 */
	record Response(int status, String location, String contentType, byte[] body) {
	}

	static HttpTransport system() {
		HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.connectTimeout(TIMEOUT)
			.build();
		return (uri, maxBytes) -> {
			HttpRequest request = HttpRequest.newBuilder(uri)
				.timeout(TIMEOUT)
				// A normal browser User-Agent: some hosts and bot filters (Cloudflare...) refuse unknown
				// ones with 403. The token at the end still says who we are.
				.header("User-Agent", USER_AGENT)
				.header("Accept", "text/html,application/xhtml+xml,image/avif,image/webp,image/*;q=0.9,*/*;q=0.8")
				.header("Accept-Language", "en,fr;q=0.9,ar;q=0.8")
				.GET()
				.build();
			try {
				HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
				try (InputStream body = response.body()) {
					byte[] bytes = body.readNBytes(maxBytes + 1);
					return new Response(response.statusCode(), response.headers().firstValue("Location").orElse(null),
							response.headers().firstValue("Content-Type").orElse(null), bytes);
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IOException("interrupted", ex);
			}
		};
	}

}
