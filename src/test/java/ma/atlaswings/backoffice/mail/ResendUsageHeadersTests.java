package ma.atlaswings.backoffice.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Batch 24: the sender reads Resend's used counts from the response headers and its 429 quota errors (fake API). */
class ResendUsageHeadersTests {

	private HttpServer server;

	private volatile int status = 200;

	private volatile String body = "{\"id\":\"made-up\"}";

	private volatile boolean headers = true;

	private final List<String> events = new ArrayList<>();

	private final ResendUsageListener listener = new ResendUsageListener() {
		@Override
		public void used(Integer daily, Integer monthly) {
			ResendUsageHeadersTests.this.events.add("used " + daily + " " + monthly);
		}

		@Override
		public void quotaReached(String which) {
			ResendUsageHeadersTests.this.events.add("reached " + which);
		}
	};

	@BeforeEach
	void start() throws Exception {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.createContext("/emails", (exchange) -> {
			exchange.getRequestBody().readAllBytes();
			if (this.headers) {
				exchange.getResponseHeaders().add("x-resend-daily-quota", "12");
				exchange.getResponseHeaders().add("x-resend-monthly-quota", "340");
			}
			byte[] bytes = this.body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(this.status, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		this.server.start();
	}

	@AfterEach
	void stop() {
		this.server.stop(0);
	}

	@Test
	void countsAndQuotaErrorsReachTheListener() {
		ResendMailSender sender = new ResendMailSender("http://127.0.0.1:" + this.server.getAddress().getPort(),
				"re_madeUpForTests", "Atlas Wings <no-reply@example.com>", this.listener);
		MailMessage message = new MailMessage("guest@example.com", "Hello", "<p>Hi</p>", "Hi");
		sender.send(message);
		assertThat(this.events).containsExactly("used 12 340");

		// No headers (e.g. an older answer): nothing to tell.
		this.headers = false;
		sender.send(message);
		assertThat(this.events).hasSize(1);

		// Quota full: told, and the send still fails.
		this.status = 429;
		this.body = "{\"statusCode\":429,\"name\":\"monthly_quota_exceeded\",\"message\":\"You have exceeded\"}";
		assertThatThrownBy(() -> sender.send(message)).isInstanceOf(RuntimeException.class);
		this.body = "{\"statusCode\":429,\"name\":\"daily_quota_exceeded\",\"message\":\"You have exceeded\"}";
		assertThatThrownBy(() -> sender.send(message)).isInstanceOf(RuntimeException.class);
		// Too many requests per second is not a quota.
		this.body = "{\"statusCode\":429,\"name\":\"rate_limit_exceeded\",\"message\":\"Too many requests\"}";
		assertThatThrownBy(() -> sender.send(message)).isInstanceOf(RuntimeException.class);
		assertThat(this.events).containsExactly("used 12 340", "reached monthly", "reached daily");

		assertThat(ResendMailSender.count(" 7 ")).isEqualTo(7);
		assertThat(ResendMailSender.count("x")).isNull();
		assertThat(ResendMailSender.count("-1")).isNull();
	}

}
