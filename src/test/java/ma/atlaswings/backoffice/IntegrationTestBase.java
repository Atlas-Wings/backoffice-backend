package ma.atlaswings.backoffice;

import java.io.IOException;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.auth.AuthService;
import ma.atlaswings.backoffice.mail.MailMessage;
import ma.atlaswings.backoffice.mail.MailSender;
import ma.atlaswings.backoffice.user.FleetType;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Full app on a random port + real Postgres (Testcontainers, needs Docker). Emails are
 * captured instead of sent, the clock can be moved. Each test starts with no users, no
 * sessions and no counters.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "app.bootstrap.password-file=target/test-bootstrap/owner-password.txt",
			"app.storage.local-dir=target/test-uploads", "app.billing.rates.enabled=false",
		"app.routing.repair-enabled=false" })
@Import({ TestcontainersConfiguration.class, IntegrationTestBase.TestBeans.class })
public abstract class IntegrationTestBase {

	protected static final String PASSWORD = "correct-horse-battery";

	protected static final Path BOOTSTRAP_FILE = Path.of("target/test-bootstrap/owner-password.txt");

	private static final Pattern TOKEN_IN_LINK = Pattern.compile("/reset-password\\?token=([A-Za-z0-9_-]+)");

	private static final Pattern INVITE_LINK = Pattern.compile("/accept-invite\\?token=([A-Za-z0-9_-]+)");

	@LocalServerPort
	protected int port;

	@Autowired
	protected JdbcTemplate jdbc;

	@Autowired
	protected UserRepository users;

	@Autowired
	protected PasswordEncoder passwordEncoder;

	@Autowired
	protected MutableClock clock;

	@Autowired
	protected CapturingMailSender mails;

	@Autowired
	protected FakePaymentGateway paymentGateway;

	@Autowired
	protected FakeKeyChecker keyChecker;

	@Autowired
	protected ma.atlaswings.backoffice.integration.IntegrationKeys integrationKeys;

	@Autowired
	private AuthService authService;

	@Autowired
	private ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	/**
	 * Batch 10: a product save needs at least one label and one destination. Tests that don't care about them
	 * leave them out; {@link Client#post} and {@link Client#put} then add these defaults to a product save.
	 */
	public static final String DEFAULT_LABEL_ID = "6c000000-0000-4000-8000-0000000000aa";

	public static final String DEFAULT_DESTINATION_ID = "6d000000-0000-4000-8000-0000000000aa";

	private static final java.util.regex.Pattern PRODUCT_SAVE = java.util.regex.Pattern
		.compile("^/api/products(/[0-9a-fA-F-]{36})?$");

	private static volatile JdbcTemplate tagsJdbc;

	/** The body with the default label and destination added when it has none (product saves only). */
	static String withDefaultTags(String path, String json) {
		JdbcTemplate jdbc = tagsJdbc;
		if (json == null || jdbc == null || !PRODUCT_SAVE.matcher(path).matches()) {
			return json;
		}
		String body = json.strip();
		boolean labels = body.contains("\"labelIds\"");
		boolean destinations = body.contains("\"destinationIds\"");
		if (!body.startsWith("{") || !body.endsWith("}") || (labels && destinations)) {
			return json;
		}
		jdbc.update("""
				INSERT INTO labels (id, name, colour, active, created_at, updated_at)
				VALUES (?::uuid, 'Test default label', 'gray', true, now(), now()) ON CONFLICT (id) DO NOTHING""",
				DEFAULT_LABEL_ID);
		jdbc.update("""
				INSERT INTO destinations (id, name, colour, active, created_at, updated_at)
				VALUES (?::uuid, 'Test default destination', 'gray', true, now(), now()) ON CONFLICT (id) DO NOTHING""",
				DEFAULT_DESTINATION_ID);
		StringBuilder extra = new StringBuilder();
		if (!labels) {
			extra.append(",\"labelIds\":[\"").append(DEFAULT_LABEL_ID).append("\"]");
		}
		if (!destinations) {
			extra.append(",\"destinationIds\":[\"").append(DEFAULT_DESTINATION_ID).append("\"]");
		}
		return body.substring(0, body.length() - 1) + extra + "}";
	}

	/** The Forms table's on/off switches before the test (shared by every class: put back after each test). */
	private java.util.Map<String, Boolean> formSwitchesBefore = java.util.Map.of();

	@BeforeEach
	void cleanState() throws IOException {
		tagsJdbc = this.jdbc;
		java.util.Map<String, Boolean> switches = new java.util.HashMap<>();
		this.jdbc.query("SELECT key, active FROM booking_forms",
				(rs) -> { switches.put(rs.getString("key"), rs.getBoolean("active")); });
		this.formSwitchesBefore = switches;
		// Booking emails of the last test still on their way: let them land before the mails are cleared.
		this.bookingEmails.awaitSent(java.time.Duration.ofSeconds(10));
		this.mails.delayMillis = 0;
		this.paymentGateway.reset();
		this.keyChecker.reset();
		// Keys kept in Settings › Integrations would change Stripe, Resend, Maps and Turnstile for every test.
		this.jdbc.update("DELETE FROM integration_keys");
		this.jdbc.update("DELETE FROM integration_modes");
		this.integrationKeys.changed();
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM calendar_rules");
		this.jdbc.update("DELETE FROM spring_session");
		this.jdbc.update("DELETE FROM password_reset_tokens");
		this.jdbc.update("DELETE FROM invitation_tokens");
		this.jdbc.update("DELETE FROM users");
		Files.deleteIfExists(BOOTSTRAP_FILE);
		this.authService.clearLimits();
		this.clock.reset();
		this.mails.clear();
	}

	/**
	 * An active user with {@link #PASSWORD}. FLEET users are DRIVERs. MANAGERs get the default
	 * permission keys, like every manager on day one.
	 */
	protected User user(String email, Role role) {
		User user = this.users.saveAndFlush(User.active(email, this.passwordEncoder.encode(PASSWORD),
				email.split("@")[0], role, (role == Role.FLEET) ? FleetType.DRIVER : null, this.clock.instant()));
		if (role == Role.MANAGER) {
			for (String key : ma.atlaswings.backoffice.permission.PermissionCatalog.MANAGER_DEFAULTS) {
				this.jdbc.update("INSERT INTO user_permissions (user_id, permission_key) VALUES (?, ?)", user.getId(),
						key);
			}
		}
		return user;
	}

	protected Client client() {
		return new Client(this.port);
	}

	protected Client loggedIn(String email) throws Exception {
		Client client = client();
		HttpResponse<String> response = client.login(email, PASSWORD);
		if (response.statusCode() != 200) {
			throw new AssertionError("Login failed for " + email + ": " + response.statusCode() + " " + response.body());
		}
		return client;
	}

	protected int sessionCount(User user) {
		return this.jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE principal_name = ?", Integer.class,
				user.getId().toString());
	}

	protected List<String> events(User user) {
		return this.jdbc.queryForList(
				"SELECT action FROM audit_log WHERE actor_id = ? OR (target_type = 'USER' AND target_id = ?) ORDER BY id",
				String.class, user.getId(), user.getId().toString());
	}

	/** Token from the invite link in the last email sent to this address. */
	protected String inviteTokenFromLastMailTo(String email) {
		List<MailMessage> sent = this.mails.to(email);
		if (sent.isEmpty()) {
			throw new AssertionError("No email sent to " + email);
		}
		Matcher matcher = INVITE_LINK.matcher(sent.get(sent.size() - 1).text());
		if (!matcher.find()) {
			throw new AssertionError("No invite link in email to " + email);
		}
		return matcher.group(1);
	}

	/** Token from the link in the last email sent to this address. */
	protected String tokenFromLastMailTo(String email) {
		List<MailMessage> sent = this.mails.to(email);
		if (sent.isEmpty()) {
			throw new AssertionError("No email sent to " + email);
		}
		Matcher matcher = TOKEN_IN_LINK.matcher(sent.get(sent.size() - 1).text());
		if (!matcher.find()) {
			throw new AssertionError("No reset link in email to " + email);
		}
		return matcher.group(1);
	}

	protected static String json(String... keysAndValues) {
		StringBuilder json = new StringBuilder("{");
		for (int i = 0; i < keysAndValues.length; i += 2) {
			if (i > 0) {
				json.append(',');
			}
			json.append('"').append(keysAndValues[i]).append("\":\"").append(keysAndValues[i + 1]).append('"');
		}
		return json.append('}').toString();
	}

	/**
	 * A browser-like client: keeps cookies and sends the XSRF-TOKEN cookie back as the
	 * X-XSRF-TOKEN header on POST, like the frontend does.
	 */
	public static final class Client {

		private final int port;

		private final CookieManager cookies = new CookieManager();

		private final java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();

		private final HttpClient http;

		Client(int port) {
			this.port = port;
			this.http = HttpClient.newBuilder().cookieHandler(this.cookies).build();
		}

		public HttpResponse<String> get(String path) throws Exception {
			return send(HttpRequest.newBuilder(uri(path)).GET());
		}

		public HttpResponse<String> post(String path, String json) throws Exception {
			if (cookie("XSRF-TOKEN") == null) {
				get("/api/auth/csrf");
			}
			return postWithoutCsrf(path, withDefaultTags(path, json), cookie("XSRF-TOKEN"));
		}

		public HttpResponse<String> put(String path, String json) throws Exception {
			return withCsrf(path, withDefaultTags(path, json), "PUT");
		}

		/** PUT multipart/form-data with one file part named "file". */
		public HttpResponse<String> putFile(String path, String fileName, byte[] bytes) throws Exception {
			return sendFile("PUT", path, fileName, bytes);
		}

		/** POST multipart/form-data with one file part named "file". */
		public HttpResponse<String> postFile(String path, String fileName, byte[] bytes) throws Exception {
			return sendFile("POST", path, fileName, bytes);
		}

		private HttpResponse<String> sendFile(String method, String path, String fileName, byte[] bytes)
				throws Exception {
			if (cookie("XSRF-TOKEN") == null) {
				get("/api/auth/csrf");
			}
			String boundary = "----test" + System.nanoTime();
			java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
			body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + fileName
					+ "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
				.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			body.write(bytes);
			body.write(("\r\n--" + boundary + "--\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return send(HttpRequest.newBuilder(uri(path))
				.header("Content-Type", "multipart/form-data; boundary=" + boundary)
				.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"))
				.method(method, HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())));
		}

		/** POST multipart/form-data with one part per file, each named {@code name}. */
		public HttpResponse<String> postFiles(String path, String name, java.util.List<byte[]> files) throws Exception {
			if (cookie("XSRF-TOKEN") == null) {
				get("/api/auth/csrf");
			}
			String boundary = "----test" + System.nanoTime();
			java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
			for (int i = 0; i < files.size(); i++) {
				body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"; filename=\"f" + i
						+ "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
					.getBytes(java.nio.charset.StandardCharsets.UTF_8));
				body.write(files.get(i));
				body.write("\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			}
			body.write(("--" + boundary + "--\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return send(HttpRequest.newBuilder(uri(path))
				.header("Content-Type", "multipart/form-data; boundary=" + boundary)
				.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"))
				.method("POST", HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())));
		}

		/** GET returning the raw bytes (images). */
		public HttpResponse<byte[]> getBytes(String path) throws Exception {
			HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
			this.headers.forEach(request::header);
			return this.http.send(request.header("User-Agent", "test-browser").build(),
					HttpResponse.BodyHandlers.ofByteArray());
		}

		public HttpResponse<String> putWithoutCsrf(String path, String json) throws Exception {
			return send(HttpRequest.newBuilder(uri(path))
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(json)));
		}

		public HttpResponse<String> patch(String path, String json) throws Exception {
			return withCsrf(path, json, "PATCH");
		}

		public HttpResponse<String> delete(String path) throws Exception {
			return withCsrf(path, null, "DELETE");
		}

		/** DELETE with a JSON body. */
		public HttpResponse<String> delete(String path, String json) throws Exception {
			return withCsrf(path, json, "DELETE");
		}

		private HttpResponse<String> withCsrf(String path, String json, String method) throws Exception {
			if (cookie("XSRF-TOKEN") == null) {
				get("/api/auth/csrf");
			}
			return send(HttpRequest.newBuilder(uri(path))
				.header("Content-Type", "application/json")
				.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"))
				.method(method, (json != null) ? HttpRequest.BodyPublishers.ofString(json)
						: HttpRequest.BodyPublishers.noBody()));
		}

		public HttpResponse<String> postWithoutCsrf(String path, String json) throws Exception {
			return postWithoutCsrf(path, json, null);
		}

		private HttpResponse<String> postWithoutCsrf(String path, String json, String csrf) throws Exception {
			HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
				.header("Content-Type", "application/json")
				.POST((json != null) ? HttpRequest.BodyPublishers.ofString(json) : HttpRequest.BodyPublishers.noBody());
			if (csrf != null) {
				request.header("X-XSRF-TOKEN", csrf);
			}
			return send(request);
		}

		public HttpResponse<String> login(String email, String password) throws Exception {
			return post("/api/auth/login", json("email", email, "password", password, "turnstileToken", "test-token"));
		}

		/** Sends this header on every request (e.g. X-Forwarded-For). */
		public Client header(String name, String value) {
			this.headers.put(name, value);
			return this;
		}

		public String cookie(String name) {
			return this.cookies.getCookieStore()
				.getCookies()
				.stream()
				.filter((cookie) -> cookie.getName().equals(name))
				.map(HttpCookie::getValue)
				.findFirst()
				.orElse(null);
		}

		private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
			this.headers.forEach(request::header);
			return this.http.send(request.header("User-Agent", "test-browser").build(),
					HttpResponse.BodyHandlers.ofString());
		}

		private URI uri(String path) {
			return URI.create("http://localhost:" + this.port + path);
		}

	}

	public static final class CapturingMailSender implements MailSender {

		private final List<MailMessage> sent = Collections.synchronizedList(new ArrayList<>());

		/** A slow mail service (ms per email), to check that requests don't wait for it. */
		public volatile long delayMillis;

		/** A mail service that is down: every send fails (nothing is kept). */
		public volatile boolean failing;

		@Override
		public void send(MailMessage message) {
			if (this.failing) {
				throw new IllegalStateException("mail service down (test)");
			}
			if (this.delayMillis > 0) {
				try {
					Thread.sleep(this.delayMillis);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
			}
			this.sent.add(message);
		}

		/** The emails to this address, once at least `count` arrived (booking emails are sent in the background). */
		public List<MailMessage> awaitTo(String email, int count) throws InterruptedException {
			long end = System.currentTimeMillis() + 10_000;
			while (to(email).size() < count && System.currentTimeMillis() < end) {
				Thread.sleep(20);
			}
			return to(email);
		}

		public List<MailMessage> to(String email) {
			return List.copyOf(this.sent).stream().filter((message) -> message.to().equals(email)).toList();
		}

		public int count() {
			return this.sent.size();
		}

		public void clear() {
			this.sent.clear();
		}

	}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestBeans {

		@Bean
		@Primary
		CapturingMailSender capturingMailSender() {
			return new CapturingMailSender();
		}

		@Bean
		@Primary
		MutableClock mutableClock() {
			return new MutableClock();
		}

		/** No network: Cloudflare's siteverify, faked (see FakeTurnstile). */
		@Bean
		@Primary
		FakeTurnstile fakeTurnstile() {
			return new FakeTurnstile();
		}

		/** No network: Stripe faked (see FakePaymentGateway); webhook signatures use the real Stripe code. */
		@Bean
		@Primary
		FakePaymentGateway fakePaymentGateway() {
			return new FakePaymentGateway();
		}

		/** No network: the key tests of Settings › Integrations, faked (see FakeKeyChecker). */
		@Bean
		@Primary
		FakeKeyChecker fakeKeyChecker() {
			return new FakeKeyChecker();
		}

		/** No network: OSRM faked (see FakeRouteClient); tests never call the real router. */
		@Bean
		@Primary
		FakeRouteClient fakeRouteClient() {
			return new FakeRouteClient();
		}

	}

	/**
	 * The shared form switches as they were before the test: a class that turns a form off (or copies an old
	 * settings value into the transfer one with {@link #matchTransferSwitch}) never leaves it off for the classes
	 * after it. Runs after the class's own clean-up.
	 */
	@org.junit.jupiter.api.AfterEach
	void putBackTheFormSwitches() {
		this.formSwitchesBefore.forEach((key, active) -> this.jdbc
			.update("UPDATE booking_forms SET active = ? WHERE key = ?", active, key));
	}

	/**
	 * Form-off (2026-12-30): the Forms table's "transfer" row is the transfer form's one on/off value. A test that
	 * writes transfer_settings.general.active straight into the database calls this so both agree.
	 */
	protected void matchTransferSwitch() {
		this.jdbc.update("""
				UPDATE booking_forms SET active = coalesce((SELECT (settings -> 'general' ->> 'active')::boolean
				  FROM transfer_settings WHERE id = 1), active) WHERE key = 'transfer'""");
	}

}
