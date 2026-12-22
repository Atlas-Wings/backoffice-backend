package ma.atlaswings.backoffice.integration;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The real tests (design/batch-15/integrations-contract.md). Keys that can't be tried online (Stripe webhook secret
 * and publishable key, Turnstile site key) only had their format checked on save. Never logs a key.
 */
@Component
class HttpKeyChecker implements KeyChecker {

	private static final Logger logger = LoggerFactory.getLogger(HttpKeyChecker.class);

	private static final Duration TIMEOUT = Duration.ofSeconds(8);

	/** A fixed place for the Maps tests (Marrakech Menara airport → Jemaa el-Fna). */
	private static final String ADDRESS = "Jemaa el-Fna, Marrakech, Morocco";

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

	private final JsonMapper json = JsonMapper.builder().build();

	/** Graph API version for the WhatsApp test (app.integrations.graph-version). */
	private final String graphVersion;

	HttpKeyChecker(@org.springframework.beans.factory.annotation.Value("${app.integrations.graph-version:v23.0}")
			String graphVersion) {
		this.graphVersion = graphVersion;
	}

	@Override
	public Result check(String service, String kind, String value, java.util.function.Function<String, String> other) {
		try {
			return switch (service + "." + kind) {
				case "whatsapp.access_token" -> whatsapp(value, other.apply("phone_number_id"));
				case "whatsapp.phone_number_id" -> whatsapp(other.apply("access_token"), value);
				case "stripe.secret_key" -> stripe(value);
				case "resend.api_key" -> resend(value);
				case "maps.browser_key" -> geocode(value);
				case "maps.server_key" -> routes(value);
				case "turnstile.secret_key" -> turnstile(value);
				case "stripe.webhook_secret" -> new Result(true,
						"Format checked. Stripe uses it to sign events, so it can't be tested online.");
				default -> new Result(true, "Format checked. This key can't be tested online.");
			};
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new Result(false, "The test was stopped. Try again.");
		}
		catch (Exception ex) {
			logger.warn("Integrations: the {} {} test could not reach the service ({})", service, kind,
					ex.getClass().getSimpleName());
			return new Result(false, "Could not reach the service. Try again in a moment.");
		}
	}

	private Result stripe(String key) throws Exception {
		HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/balance"))
			.header("Authorization", "Bearer " + key)
			.GET());
		String mode = key.contains("_live_") ? "live" : "test";
		if (answer.statusCode() == 200) {
			return new Result(true, "Stripe accepted the key (" + mode + " mode).");
		}
		return new Result(false, "Stripe refused the key: " + error(answer, "/error/message"));
	}

	private Result resend(String key) throws Exception {
		HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create("https://api.resend.com/domains"))
			.header("Authorization", "Bearer " + key)
			.GET());
		if (answer.statusCode() == 200) {
			return new Result(true, "Resend accepted the key.");
		}
		String name = text(answer, "/name");
		if ("restricted_api_key".equals(name)) {
			return new Result(true, "Resend accepted the key (sending only).");
		}
		return new Result(false, "Resend refused the key: " + error(answer, "/message"));
	}

	private Result geocode(String key) throws Exception {
		HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create(
				"https://maps.googleapis.com/maps/api/geocode/json?address=" + enc(ADDRESS) + "&key=" + enc(key)))
			.GET());
		String status = text(answer, "/status");
		String message = text(answer, "/error_message");
		if ("OK".equals(status)) {
			return new Result(true, "Google accepted the key.");
		}
		if (message != null && message.toLowerCase(java.util.Locale.ROOT).contains("referer restrictions")) {
			return new Result(true, "Google knows the key; it is limited to your websites (good for a browser key).");
		}
		return new Result(false, "Google refused the key: " + ((message != null) ? cut(message) : status));
	}

	private Result routes(String key) throws Exception {
		String body = """
				{"origin":{"location":{"latLng":{"latitude":31.6069,"longitude":-8.0363}}},
				 "destination":{"location":{"latLng":{"latitude":31.6258,"longitude":-7.9891}}},
				 "travelMode":"DRIVE"}""";
		HttpResponse<String> answer = send(HttpRequest.newBuilder(
				URI.create("https://routes.googleapis.com/directions/v2:computeRoutes"))
			.header("Content-Type", "application/json")
			.header("X-Goog-Api-Key", key)
			.header("X-Goog-FieldMask", "routes.distanceMeters")
			.POST(HttpRequest.BodyPublishers.ofString(body)));
		if (answer.statusCode() == 200) {
			return new Result(true, "Google accepted the key (Routes API).");
		}
		return new Result(false, "Google refused the key: " + error(answer, "/error/message"));
	}

	private Result turnstile(String secret) throws Exception {
		String form = "secret=" + enc(secret) + "&response=" + enc("atlaswings-key-test");
		HttpResponse<String> answer = send(HttpRequest.newBuilder(
				URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify"))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(form)));
		JsonNode codes = this.json.readTree(answer.body()).path("error-codes");
		boolean badSecret = false;
		boolean badToken = false;
		for (JsonNode code : codes) {
			badSecret |= code.asString("").contains("secret");
			badToken |= "invalid-input-response".equals(code.asString(""));
		}
		if (badSecret) {
			return new Result(false, "Cloudflare refused the secret key.");
		}
		if (badToken || this.json.readTree(answer.body()).path("success").asBoolean(false)) {
			return new Result(true, "Cloudflare accepted the secret key.");
		}
		return new Result(false, "Cloudflare gave an unexpected answer: " + cut(codes.toString()));
	}

	/** The phone number with this token: its number, verified name and quality. */
	private Result whatsapp(String token, String phoneNumberId) throws Exception {
		if (token == null) {
			return new Result(false, "Add and turn on the access token first, then test again.");
		}
		if (phoneNumberId == null) {
			return new Result(false, "Add and turn on the phone number ID first, then test again.");
		}
		HttpResponse<String> answer = send(HttpRequest.newBuilder(URI.create("https://graph.facebook.com/"
				+ this.graphVersion + "/" + enc(phoneNumberId)
				+ "?fields=display_phone_number,verified_name,quality_rating"))
			.header("Authorization", "Bearer " + token)
			.GET());
		if (answer.statusCode() == 200) {
			String number = text(answer, "/display_phone_number");
			String name = text(answer, "/verified_name");
			String quality = text(answer, "/quality_rating");
			return new Result(true, cut("WhatsApp accepted it: " + ((number != null) ? number : "?") + " · "
					+ ((name != null) ? name : "no verified name") + ((quality != null) ? " · quality " + quality : "")));
		}
		return new Result(false, "WhatsApp refused it: " + error(answer, "/error/message"));
	}

	private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
		return this.http.send(request.timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
	}

	private String text(HttpResponse<String> answer, String pointer) {
		try {
			JsonNode node = this.json.readTree(answer.body()).at(pointer);
			return node.isString() ? node.asString() : null;
		}
		catch (RuntimeException ex) {
			return null;
		}
	}

	private String error(HttpResponse<String> answer, String pointer) {
		String message = text(answer, pointer);
		return (message != null) ? cut(message) : "HTTP " + answer.statusCode();
	}

	/** Short, and without anything that looks like a key (services sometimes repeat part of it). */
	static String cut(String message) {
		String clean = message.replaceAll("(sk|rk|pk)_(test|live)_[A-Za-z0-9*]+", "$1_$2_…")
			.replaceAll("re_[A-Za-z0-9_*]{6,}", "re_…")
			.replaceAll("AIza[A-Za-z0-9_\\-*]+", "AIza…")
			.replaceAll("whsec_[A-Za-z0-9*]+", "whsec_…")
			.replaceAll("EAA[A-Za-z0-9]{10,}", "EAA…");
		return (clean.length() > 200) ? clean.substring(0, 199) + "…" : clean;
	}

	private static String enc(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}

}
