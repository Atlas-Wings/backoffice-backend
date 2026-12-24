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
 * The key of each kind that the services use (Stripe, Resend, Maps, Turnstile, WhatsApp). Slotted services (batch 24):
 * the value in the active slot (Test | Live); the env value is used only when the active slot has no value at all
 * for that service (a warning is logged). Google Maps: its key that is on, else the env value. Kept in memory; every
 * change clears it (after commit).
 */
@Component
public class IntegrationKeys {

	private static final Logger logger = LoggerFactory.getLogger(IntegrationKeys.class);

	private final JdbcTemplate jdbc;

	private final SecretCipher cipher;

	private final Map<String, Optional<String>> cache = new ConcurrentHashMap<>();

	private final java.util.Set<String> warned = ConcurrentHashMap.newKeySet();

	/** Services whose stored value could not be decrypted (e.g. a new encryption key): the env value is used. */
	private final java.util.Set<String> unreadable = ConcurrentHashMap.newKeySet();

	public IntegrationKeys(JdbcTemplate jdbc, SecretCipher cipher) {
		this.jdbc = jdbc;
		this.cipher = cipher;
	}

	/** The key of this kind the service uses now (active slot, or Maps' key that is on), or null. */
	public String active(String service, String kind) {
		return this.cache.computeIfAbsent(service + "." + kind, (k) -> load(service, kind)).orElse(null);
	}

	/**
	 * The key of this kind, else the fallback (an env value; blank = null). Slotted services use the fallback only when
	 * their active slot holds no value at all.
	 */
	public String activeOr(String service, String kind, String fallback) {
		String key = active(service, kind);
		if (key != null) {
			return key;
		}
		String env = (fallback != null && !fallback.isBlank()) ? fallback.strip() : null;
		if (env == null) {
			return null;
		}
		boolean slotted = IntegrationCatalog.service(service).map(IntegrationCatalog.Service::slotted).orElse(false);
		if (slotted) {
			if (!slotEmpty(service) && !this.unreadable.contains(service)) {
				return null;
			}
			if (this.warned.add(service)) {
				logger.warn("Integrations: the active {} slot is empty; using the server's env value", service);
			}
		}
		return env;
	}

	/** The service's active slot (test or live); null for Google Maps. */
	public String activeSlot(String service) {
		IntegrationCatalog.Service def = IntegrationCatalog.service(service).orElse(null);
		if (def == null || !def.slotted()) {
			return null;
		}
		return this.cache.computeIfAbsent("mode." + service, (k) -> Optional.of(this.jdbc
			.queryForList("SELECT active_slot FROM integration_modes WHERE service = ?", String.class, service)
			.stream()
			.findFirst()
			.orElse(def.defaultSlot()))).orElse(def.defaultSlot());
	}

	/** Whether the service's active slot holds no value at all (then the env value may be used). */
	protected boolean slotEmpty(String service) {
		return this.cache.computeIfAbsent("empty." + service, (k) -> {
			Integer count = this.jdbc.queryForObject(
					"SELECT count(*) FROM integration_keys WHERE service = ? AND slot = ?", Integer.class, service,
					activeSlot(service));
			return (count == null || count == 0) ? Optional.of("empty") : Optional.empty();
		}).isPresent();
	}

	/**
	 * After a change: forget now, and again when the transaction ends (a read in between saw the old row). Tests
	 * call it after cleaning the table.
	 */
	public void changed() {
		this.cache.clear();
		this.warned.clear();
		this.unreadable.clear();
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
			String slot = activeSlot(service);
			List<String> rows = (slot != null)
					? this.jdbc.queryForList(
							"SELECT value_enc FROM integration_keys WHERE service = ? AND kind = ? AND slot = ?",
							String.class, service, kind, slot)
					: this.jdbc.queryForList(
							"SELECT value_enc FROM integration_keys WHERE service = ? AND kind = ? AND active AND slot IS NULL",
							String.class, service, kind);
			return rows.isEmpty() ? Optional.empty() : Optional.of(decrypt(rows.get(0)));
		}
		catch (RuntimeException ex) {
			// Never the value: only that it could not be read (e.g. the encryption key changed). Env fallback.
			this.unreadable.add(service);
			logger.warn("Integrations: the active {} {} key could not be read ({}); using the env value", service, kind,
					ex.getClass().getSimpleName());
			return Optional.empty();
		}
	}

}
