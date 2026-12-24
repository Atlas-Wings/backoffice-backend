package ma.atlaswings.backoffice.integration;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Batch 24: on startup, the server's env keys (Stripe, Resend, Turnstile) go once into their slots, encrypted, when
 * the slot is empty. Stripe by prefix (sk_test_ → Test, sk_live_ → Live; the webhook secret with the secret key);
 * Resend and Turnstile to Live (Cloudflare's public always-pass test keys to Test). Once per service (a flag row);
 * a service with no env value is tried again on the next start. The values are never logged, printed or returned:
 * only "imported stripe.live.secret_key".
 */
@Component
public class EnvKeyImport implements ApplicationRunner {

	private static final Logger logger = LoggerFactory.getLogger(EnvKeyImport.class);

	/** Cloudflare's documented dummy Turnstile keys (1x/2x/3x…). */
	private static final Pattern TURNSTILE_DUMMY = Pattern.compile("[123]x0+[A-Z]{2}");

	private final JdbcTemplate jdbc;

	private final TransactionTemplate tx;

	private final IntegrationKeys keys;

	private final AuditLog auditLog;

	private final Clock clock;

	private final Map<String, String> env = new LinkedHashMap<>();

	public EnvKeyImport(JdbcTemplate jdbc, TransactionTemplate tx, IntegrationKeys keys, AuditLog auditLog, Clock clock,
			@Value("${app.mail.resend-api-key:}") String resendKey,
			@Value("${app.payments.stripe.secret-key:}") String stripeSecret,
			@Value("${app.payments.stripe.webhook-secret:}") String stripeWebhook,
			@Value("${app.payments.stripe.publishable-key:}") String stripePublishable,
			@Value("${app.turnstile.secret-key:}") String turnstileSecret,
			@Value("${app.turnstile.site-key:}") String turnstileSite) {
		this.jdbc = jdbc;
		this.tx = tx;
		this.keys = keys;
		this.auditLog = auditLog;
		this.clock = clock;
		this.env.put("stripe.secret_key", stripeSecret);
		this.env.put("stripe.webhook_secret", stripeWebhook);
		this.env.put("stripe.publishable_key", stripePublishable);
		this.env.put("resend.api_key", resendKey);
		this.env.put("turnstile.secret_key", turnstileSecret);
		this.env.put("turnstile.site_key", turnstileSite);
	}

	@Override
	public void run(ApplicationArguments args) {
		for (String service : List.of("stripe", "resend", "turnstile")) {
			try {
				this.tx.executeWithoutResult((status) -> importService(service));
			}
			catch (RuntimeException ex) {
				logger.warn("Integrations: the {} env keys could not be imported ({})", service,
						ex.getClass().getSimpleName());
			}
		}
		this.keys.changed();
	}

	/** A value to import: kind, slot, value. */
	private record Item(String kind, String slot, String value) {
	}

	void importService(String service) {
		List<Item> items = items(service);
		if (items.isEmpty()) {
			return;
		}
		int flagged = this.jdbc.update(
				"INSERT INTO integration_env_imports (service, imported_at) VALUES (?, ?) ON CONFLICT DO NOTHING", service,
				Timestamp.from(this.clock.instant()));
		if (flagged == 0) {
			return;
		}
		Timestamp now = Timestamp.from(this.clock.instant());
		String first = null;
		for (Item item : items) {
			UUID id = UUID.randomUUID();
			int added = this.jdbc.update("""
					INSERT INTO integration_keys (id, service, kind, name, value_enc, last4, mode, active, slot,
					                              created_at, updated_at)
					VALUES (?, ?, ?, ?, ?, ?, ?, false, ?, ?, ?)
					ON CONFLICT (service, kind, slot) WHERE slot IS NOT NULL DO NOTHING""", id, service, item.kind(),
					IntegrationCatalog.TEST.equals(item.slot()) ? "Test" : "Live", this.keys.encrypt(item.value()),
					IntegrationKeyService.last4(item.value()),
					IntegrationCatalog.mode(service, item.kind(), item.value()), item.slot(), now, now);
			if (added == 1) {
				first = (first != null) ? first : item.slot();
				logger.info("Integrations: imported {}.{}.{} from the server env", service, item.slot(), item.kind());
				Map<String, Object> trace = new LinkedHashMap<>();
				trace.put("service", service);
				trace.put("kind", item.kind());
				trace.put("slot", item.slot());
				trace.put("last4", IntegrationKeyService.last4(item.value()));
				trace.put("source", "env");
				this.auditLog.record(AuditAction.INTEGRATION_KEY_ADDED, null, "INTEGRATION_KEY", id, null, trace);
			}
		}
		if (first != null) {
			// The switch follows the env keys, unless someone already chose (or the batch-15 keys did).
			this.jdbc.update("""
					INSERT INTO integration_modes (service, active_slot, updated_at) VALUES (?, ?, ?)
					ON CONFLICT (service) DO NOTHING""", service, first, now);
		}
	}

	/** The valid env values of a service and their slots (invalid ones are skipped; logged without the value). */
	private List<Item> items(String service) {
		IntegrationCatalog.Service def = IntegrationCatalog.service(service).orElseThrow();
		List<Item> out = new ArrayList<>();
		String stripeSlot = null;
		for (IntegrationCatalog.Kind kind : def.kinds()) {
			String raw = this.env.get(service + "." + kind.kind());
			if (raw == null || raw.isBlank()) {
				continue;
			}
			List<String> reasons = new ArrayList<>();
			String value = IntegrationKeyService.value(raw, kind, reasons);
			if (value == null) {
				logger.warn("Integrations: skipped {}.{} from the server env (not a valid value)", service, kind.kind());
				continue;
			}
			String slot = switch (service) {
				case "stripe" -> IntegrationCatalog.mode(service, kind.kind(), value);
				case "turnstile" -> TURNSTILE_DUMMY.matcher(value).matches() ? IntegrationCatalog.TEST
						: IntegrationCatalog.LIVE;
				default -> IntegrationCatalog.LIVE;
			};
			if ("stripe".equals(service) && slot != null && stripeSlot == null) {
				stripeSlot = slot;
			}
			out.add(new Item(kind.kind(), slot, value));
		}
		// The Stripe webhook secret has no mode: it goes with the secret key (else the publishable key, else Test).
		String webhookSlot = (stripeSlot != null) ? stripeSlot : IntegrationCatalog.TEST;
		List<Item> sorted = new ArrayList<>();
		for (Item item : out) {
			sorted.add((item.slot() == null) ? new Item(item.kind(), webhookSlot, item.value()) : item);
		}
		// The secret key first: its slot is the one the switch follows.
		sorted.sort((a, b) -> Boolean.compare(!"secret_key".equals(a.kind()), !"secret_key".equals(b.kind())));
		return sorted;
	}

}
