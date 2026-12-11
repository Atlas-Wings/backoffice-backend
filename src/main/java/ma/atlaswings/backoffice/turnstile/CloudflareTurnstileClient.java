package ma.atlaswings.backoffice.turnstile;

import java.net.http.HttpClient;
import java.time.Duration;

import tools.jackson.databind.JsonNode;

import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/** POST https://challenges.cloudflare.com/turnstile/v0/siteverify, 5 seconds at most. */
@Component
public class CloudflareTurnstileClient implements TurnstileClient {

	static final String URL = "https://challenges.cloudflare.com/turnstile/v0/siteverify";

	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	private final RestClient client;

	public CloudflareTurnstileClient() {
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(TIMEOUT);
		this.client = RestClient.builder().requestFactory(requestFactory).build();
	}

	@Override
	public boolean verify(String secret, String token, String remoteIp) {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("secret", secret);
		form.add("response", token);
		if (remoteIp != null) {
			form.add("remoteip", remoteIp);
		}
		JsonNode answer = this.client.post()
			.uri(URL)
			.contentType(MediaType.APPLICATION_FORM_URLENCODED)
			.body(form)
			.retrieve()
			.body(JsonNode.class);
		if (answer == null || !answer.has("success")) {
			throw new IllegalStateException("Turnstile siteverify gave no answer");
		}
		return answer.get("success").asBoolean(false);
	}

}
