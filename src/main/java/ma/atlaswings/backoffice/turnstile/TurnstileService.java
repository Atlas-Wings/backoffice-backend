package ma.atlaswings.backoffice.turnstile;

import java.util.List;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.integration.IntegrationKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The Cloudflare Turnstile bot check on login (owner, 2026-12-11). The browser gets a token from
 * the Turnstile widget; the server checks it with Cloudflare before it looks at the email or the
 * password. Any problem, Cloudflare unreachable included, is a refusal (fail closed) with the
 * same 400 {@code captcha_failed}, which says nothing about the account.
 * <p>
 * Settings: {@code TURNSTILE_ENABLED} (default true) and {@code TURNSTILE_SECRET_KEY}. Local runs
 * and tests default to Cloudflare's public always-pass test secret; prod has no default (the
 * owner sets the real secret on the server; never in the repo).
 */
@Service
public class TurnstileService {

	private static final Logger logger = LoggerFactory.getLogger(TurnstileService.class);

	/** Cloudflare's public test secrets: always pass, always fail, "token already spent". */
	static final List<String> TEST_SECRETS = List.of("1x0000000000000000000000000000000AA",
			"2x0000000000000000000000000000000AA", "3x0000000000000000000000000000000AA");

	private final TurnstileClient client;

	private final boolean enabled;

	private final String secret;

	private final IntegrationKeys keys;

	public TurnstileService(TurnstileClient client, boolean enabled, String secret) {
		this(client, enabled, secret, null);
	}

	/** The active secret key of Settings › Integrations (batch 15) first; the env value when none is on. */
	@Autowired
	public TurnstileService(TurnstileClient client, @Value("${app.turnstile.enabled:true}") boolean enabled,
			@Value("${app.turnstile.secret-key:}") String secret, IntegrationKeys keys) {
		this.client = client;
		this.keys = keys;
		this.enabled = enabled;
		this.secret = (secret != null) ? secret.strip() : "";
		if (enabled && (this.secret.isEmpty() || this.secret.contains("${"))) {
			throw new IllegalStateException(
					"TURNSTILE_SECRET_KEY is not set (or set TURNSTILE_ENABLED=false to turn the login bot check off)");
		}
		if (!enabled) {
			logger.warn("Turnstile bot check on login is OFF (TURNSTILE_ENABLED=false)");
		}
		else if (TEST_SECRETS.contains(this.secret)) {
			logger.warn("Turnstile uses a Cloudflare TEST secret: fine locally, never in production");
		}
	}

	public boolean isEnabled() {
		return this.enabled;
	}

	/**
	 * @param token the widget's token (the login's turnstileToken)
	 * @param remoteIp the browser's IP, or null
	 * @throws ApiException 400 captcha_failed
	 */
	public void check(String token, String remoteIp) {
		if (!this.enabled) {
			return;
		}
		if (token == null || token.isBlank() || token.length() > 2048) {
			throw failed();
		}
		boolean ok;
		try {
			String secret = (this.keys != null) ? this.keys.activeOr("turnstile", "secret_key", this.secret)
					: this.secret;
			ok = this.client.verify(secret, token.strip(), remoteIp);
		}
		catch (RuntimeException ex) {
			// Fail closed: no login without the check. Logged, so an outage is visible.
			logger.warn("Turnstile check failed: Cloudflare could not be reached or answered badly ({})",
					ex.getClass().getSimpleName());
			throw failed();
		}
		if (!ok) {
			throw failed();
		}
	}

	static ApiException failed() {
		return new ApiException(HttpStatus.BAD_REQUEST, "captcha_failed",
				"The bot check failed. Please try again.");
	}

}
