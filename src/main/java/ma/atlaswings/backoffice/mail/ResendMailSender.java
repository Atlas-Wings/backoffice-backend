package ma.atlaswings.backoffice.mail;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * Sends emails with the Resend HTTP API (https://resend.com/docs/api-reference/emails/send-email).
 */
public class ResendMailSender implements MailSender {

	static final String DEFAULT_BASE_URL = "https://api.resend.com";

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private final RestClient client;

	private final String from;

	private final ResendUsageListener usage;

	public ResendMailSender(String apiKey, String from) {
		this(DEFAULT_BASE_URL, apiKey, from, null);
	}

	ResendMailSender(String apiKey, String from, ResendUsageListener usage) {
		this(DEFAULT_BASE_URL, apiKey, from, usage);
	}

	ResendMailSender(String baseUrl, String apiKey, String from, ResendUsageListener usage) {
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(TIMEOUT);
		this.client = RestClient.builder()
			.baseUrl(baseUrl)
			.requestFactory(requestFactory)
			.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
			.build();
		this.from = from;
		this.usage = usage;
	}

	@Override
	public void send(MailMessage message) {
		Map<String, Object> body = Map.of("from", this.from, "to", List.of(message.to()), "subject",
				message.subject(), "html", message.html(), "text", message.text());
		ResponseEntity<Void> response;
		try {
			response = this.client.post()
				.uri("/emails")
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.retrieve()
				.toBodilessEntity();
		}
		catch (HttpClientErrorException ex) {
			if (this.usage != null && ex.getStatusCode().value() == 429) {
				String text = ex.getResponseBodyAsString();
				if (text.contains("daily_quota_exceeded")) {
					this.usage.quotaReached("daily");
				}
				else if (text.contains("monthly_quota_exceeded")) {
					this.usage.quotaReached("monthly");
				}
			}
			throw ex;
		}
		if (this.usage != null) {
			Integer daily = count(response.getHeaders().getFirst("x-resend-daily-quota"));
			Integer monthly = count(response.getHeaders().getFirst("x-resend-monthly-quota"));
			if (daily != null || monthly != null) {
				this.usage.used(daily, monthly);
			}
		}
	}

	static Integer count(String header) {
		if (header == null) {
			return null;
		}
		try {
			int n = Integer.parseInt(header.strip());
			return (n >= 0) ? n : null;
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

}
