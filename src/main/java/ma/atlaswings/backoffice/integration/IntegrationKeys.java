package ma.atlaswings.backoffice.integration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import ma.atlaswings.backoffice.twofactor.SecretCipher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The active key of each kind, for the services that use them (Stripe, Resend, Maps, Turnstile). Null = no key of
 * that kind is on: the caller falls back to its env value. Kept in memory; every change clears it (after commit).
 */
@Component
public class IntegrationKeys {

	private static final Logger logger = LoggerFactory.getLogger(IntegrationKeys.class);

	private final JdbcTemplate jdbc;

	private final SecretCipher cipher;

	private final Map<String, Optional<String>> cache = new ConcurrentHashMap<>();

	public IntegrationKeys(JdbcTemplate jdbc, SecretCipher cipher) {
		this.jdbc = jdbc;
		this.cipher = cipher;
	}

	/** The active key of this kind, or null. */
	public String active(String service, String kind) {
		return this.cache.computeIfAbsent(service + "." + kind, (k) -> load(service, kind)).orElse(null);
	}

	/** The active key of this kind, else the fallback (an env value; blank = null). */
	public String activeOr(String service, String kind, String fallback) {
		String key = active(service, kind);
		if (key != null) {
			return key;
		}
		return (fallback != null && !fallback.isBlank()) ? fallback.strip() : null;
	}

	/**
	 * After a change: forget now, and again when the transaction ends (a read in between saw the old row). Tests
	 * call it after cleaning the table.
	 */
	public void changed() {
		this.cache.clear();
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCompletion(int status) {
					IntegrationKeys.this.cache.clear();
				}
			});
		}
	}

	String decrypt(String stored) {
		return new String(this.cipher.decrypt(stored), StandardCharsets.UTF_8);
	}

	String encrypt(String value) {
		return this.cipher.encrypt(value.getBytes(StandardCharsets.UTF_8));
	}

	private Optional<String> load(String service, String kind) {
		try {
			List<String> rows = this.jdbc.queryForList(
					"SELECT value_enc FROM integration_keys WHERE service = ? AND kind = ? AND active", String.class,
					service, kind);
			return rows.isEmpty() ? Optional.empty() : Optional.of(decrypt(rows.get(0)));
		}
		catch (RuntimeException ex) {
			// Never the value: only that it could not be read (e.g. the encryption key changed). Env fallback.
			logger.warn("Integrations: the active {} {} key could not be read ({}); using the env value", service, kind,
					ex.getClass().getSimpleName());
			return Optional.empty();
		}
	}

}
