package ma.atlaswings.backoffice.integration;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonInclude;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.config.AppProperties;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Settings › Integrations (design/batch-15/integrations-contract.md): the owner's API keys, encrypted, one active per
 * kind. Add, replace, activate, deactivate and remove need the owner's password (a wrong one counts like a wrong
 * login). A value is never returned, logged or audited: only its last 4 characters.
 */
@Service
public class IntegrationKeyService {

	static final int NAME_MAX = 80;

	private static final Pattern VALUE = Pattern.compile("\\S{8,500}");

	private static final String TARGET = "INTEGRATION_KEY";

	private final JdbcTemplate jdbc;

	private final IntegrationKeys keys;

	private final KeyChecker checker;

	private final UserRepository users;

	private final PasswordEncoder passwordEncoder;

	private final AuditLog auditLog;

	private final AppProperties.Auth auth;

	private final Clock clock;

	private final ma.atlaswings.backoffice.configuration.logo.LiveLogos logos;

	public IntegrationKeyService(JdbcTemplate jdbc, IntegrationKeys keys, KeyChecker checker, UserRepository users,
			PasswordEncoder passwordEncoder, AuditLog auditLog, AppProperties properties, Clock clock,
			ma.atlaswings.backoffice.configuration.logo.LiveLogos logos) {
		this.logos = logos;
		this.jdbc = jdbc;
		this.keys = keys;
		this.checker = checker;
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.auditLog = auditLog;
		this.auth = properties.auth();
		this.clock = clock;
	}

	// ---------------------------------------------------------------- shapes

	public record KindView(String kind, String label, boolean secret, boolean showFull) {
	}

	/** @param logoUrl the service's logo (GET, owner only; 404 = none: show the name) */
	public record ServiceView(String service, String label, String logoUrl, List<KindView> kinds) {
	}

	public record UpdatedBy(UUID id, String name) {
	}

	public record LastTest(Instant at, boolean ok, String message) {
	}

	/** A key as the API shows it: never the value, only its last 4 characters. */
	/**
	 * @param value the whole value, only for ids (WhatsApp phone number ID and business account ID); never for keys
	 */
	public record Key(UUID id, String service, String kind, String kindLabel, String name, String last4,
			boolean active, @JsonInclude(JsonInclude.Include.NON_NULL) String mode, Instant createdAt,
			Instant updatedAt, UpdatedBy updatedBy, LastTest lastTest,
			@JsonInclude(JsonInclude.Include.NON_NULL) String value) {
	}

	public record AddRequest(String service, String kind, String name, String value, Boolean active, String password) {
	}

	public record ValueRequest(String value, String password) {
	}

	public record RenameRequest(String name) {
	}

	public record PasswordRequest(String password) {
	}

	// ---------------------------------------------------------------- reads

	/** The live logo cache's key of a service (logos are fetched like a brand's website logo, never stored). */
	static UUID logoId(String service) {
		return UUID.nameUUIDFromBytes(("integration-service:" + service).getBytes(java.nio.charset.StandardCharsets.UTF_8));
	}

	/**
	 * The service's logo from its website (kept in memory 12 h, like brand logos; nothing stored).
	 * @throws ApiException 404 logo_not_found (unknown service, or no logo found)
	 */
	public ma.atlaswings.backoffice.configuration.BrandService.ShownLogo logo(String service) {
		IntegrationCatalog.Service s = IntegrationCatalog.service(service)
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "logo_not_found", "No logo"));
		return this.logos.get(logoId(s.service()), s.website())
			.map((l) -> new ma.atlaswings.backoffice.configuration.BrandService.ShownLogo(l.contentType(), l.bytes(),
					"website"))
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "logo_not_found", "No logo"));
	}

	public List<ServiceView> services() {
		return IntegrationCatalog.SERVICES.stream()
			.map((s) -> new ServiceView(s.service(), s.label(),
					"/api/integrations/services/" + s.service() + "/logo?v=" + this.logos.version(logoId(s.service())),
					s.kinds().stream().map((k) -> new KindView(k.kind(), k.label(), k.secret(), k.showFull())).toList()))
			.toList();
	}

	/**
	 * Google Maps' keys (the other services have Test/Live slots since batch 24: IntegrationSlotService).
	 * @throws ApiException 400 invalid_key (unknown or slotted service)
	 */
	@Transactional(readOnly = true)
	public List<Key> list(String service) {
		if (listService(service) == null) {
			throw invalid(List.of("service: one of " + serviceCodes()));
		}
		return this.jdbc.query(SELECT + " WHERE k.service = ? AND k.slot IS NULL ORDER BY lower(k.name), k.created_at",
				this::key, service);
	}

	/** A service with a list of keys (not slotted), or null. */
	private static IntegrationCatalog.Service listService(String code) {
		return (code != null) ? IntegrationCatalog.service(code).filter((s) -> !s.slotted()).orElse(null) : null;
	}

	// ---------------------------------------------------------------- writes (owner's password)

	/**
	 * A new key. The first of its kind is turned on; later ones only with active true (the others go off).
	 * @throws ApiException 400 invalid_key, 403 invalid_password, 423 locked
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public UUID add(UUID actorId, AddRequest body) {
		if (body == null) {
			throw invalid(List.of("body: required"));
		}
		List<String> reasons = new ArrayList<>();
		IntegrationCatalog.Service service = listService(body.service());
		IntegrationCatalog.Kind kind = null;
		if (service == null) {
			reasons.add("service: one of " + serviceCodes());
		}
		else {
			kind = service.kind(body.kind()).orElse(null);
			if (kind == null) {
				reasons.add("kind: one of " + String.join(", ",
						service.kinds().stream().map(IntegrationCatalog.Kind::kind).toList()));
			}
		}
		String name = name(body.name(), reasons);
		String value = value(body.value(), kind, reasons);
		if (name != null && kind != null && nameUsed(service.service(), kind.kind(), name, null)) {
			reasons.add("name: already used for this kind");
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		checkPassword(actorId, body.password());
		lockKind(service.service(), kind.kind());
		Integer count = this.jdbc.queryForObject(
				"SELECT count(*) FROM integration_keys WHERE service = ? AND kind = ? AND slot IS NULL",
				Integer.class, service.service(), kind.kind());
		boolean active = (count == null || count == 0) || Boolean.TRUE.equals(body.active());
		if (active) {
			this.jdbc.update("UPDATE integration_keys SET active = false WHERE service = ? AND kind = ? AND active",
					service.service(), kind.kind());
		}
		UUID id = UUID.randomUUID();
		Timestamp now = now();
		this.jdbc.update("""
				INSERT INTO integration_keys (id, service, kind, name, value_enc, last4, mode, active, created_at,
				                              updated_at, updated_by)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, service.service(), kind.kind(), name,
				this.keys.encrypt(value), last4(value), IntegrationCatalog.mode(service.service(), kind.kind(), value),
				active, now, now, actorId);
		this.auditLog.record(AuditAction.INTEGRATION_KEY_ADDED, actorId, TARGET, id, null,
				trace(service.service(), kind.kind(), name, last4(value), active));
		this.keys.changed();
		return id;
	}

	/** A new value for the key (same name, same on/off). @throws ApiException 400, 403, 404, 423 */
	@Transactional(noRollbackFor = ApiException.class)
	public void replace(UUID actorId, UUID id, ValueRequest body) {
		Row row = row(id);
		IntegrationCatalog.Kind kind = IntegrationCatalog.service(row.service()).flatMap((s) -> s.kind(row.kind()))
			.orElse(null);
		List<String> reasons = new ArrayList<>();
		String value = value((body != null) ? body.value() : null, kind, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		checkPassword(actorId, (body != null) ? body.password() : null);
		this.jdbc.update("""
				UPDATE integration_keys SET value_enc = ?, last4 = ?, mode = ?, updated_at = ?, updated_by = ?,
				       test_at = NULL, test_ok = NULL, test_message = NULL
				WHERE id = ?""", this.keys.encrypt(value), last4(value),
				IntegrationCatalog.mode(row.service(), row.kind(), value), now(), actorId, id);
		this.auditLog.record(AuditAction.INTEGRATION_KEY_REPLACED, actorId, TARGET, id,
				trace(row.service(), row.kind(), row.name(), row.last4(), row.active()),
				trace(row.service(), row.kind(), row.name(), last4(value), row.active()));
		this.keys.changed();
	}

	/** A new name (no password: nothing a service uses changes). @throws ApiException 400, 404 */
	@Transactional
	public void rename(UUID actorId, UUID id, RenameRequest body) {
		Row row = row(id);
		List<String> reasons = new ArrayList<>();
		String name = name((body != null) ? body.name() : null, reasons);
		if (name != null && nameUsed(row.service(), row.kind(), name, id)) {
			reasons.add("name: already used for this kind");
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		this.jdbc.update("UPDATE integration_keys SET name = ?, updated_at = ?, updated_by = ? WHERE id = ?", name, now(),
				actorId, id);
		this.auditLog.record(AuditAction.INTEGRATION_KEY_RENAMED, actorId, TARGET, id,
				trace(row.service(), row.kind(), row.name(), row.last4(), row.active()),
				trace(row.service(), row.kind(), name, row.last4(), row.active()));
	}

	/** On: the other keys of its kind go off, in this transaction. @throws ApiException 403, 404, 423 */
	@Transactional(noRollbackFor = ApiException.class)
	public void activate(UUID actorId, UUID id, PasswordRequest body) {
		Row row = row(id);
		checkPassword(actorId, (body != null) ? body.password() : null);
		lockKind(row.service(), row.kind());
		this.jdbc.update("UPDATE integration_keys SET active = false WHERE service = ? AND kind = ? AND active AND id <> ?",
				row.service(), row.kind(), id);
		this.jdbc.update("UPDATE integration_keys SET active = true, updated_at = ?, updated_by = ? WHERE id = ?", now(),
				actorId, id);
		this.auditLog.record(AuditAction.INTEGRATION_KEY_ACTIVATED, actorId, TARGET, id, null,
				trace(row.service(), row.kind(), row.name(), row.last4(), true));
		this.keys.changed();
	}

	/** Off: with no key on, the service uses its env value. @throws ApiException 403, 404, 423 */
	@Transactional(noRollbackFor = ApiException.class)
	public void deactivate(UUID actorId, UUID id, PasswordRequest body) {
		Row row = row(id);
		checkPassword(actorId, (body != null) ? body.password() : null);
		this.jdbc.update("UPDATE integration_keys SET active = false, updated_at = ?, updated_by = ? WHERE id = ?", now(),
				actorId, id);
		this.auditLog.record(AuditAction.INTEGRATION_KEY_DEACTIVATED, actorId, TARGET, id, null,
				trace(row.service(), row.kind(), row.name(), row.last4(), false));
		this.keys.changed();
	}

	/** @throws ApiException 403, 404, 423 */
	@Transactional(noRollbackFor = ApiException.class)
	public void remove(UUID actorId, UUID id, PasswordRequest body) {
		Row row = row(id);
		checkPassword(actorId, (body != null) ? body.password() : null);
		this.jdbc.update("DELETE FROM integration_keys WHERE id = ?", id);
		this.auditLog.record(AuditAction.INTEGRATION_KEY_REMOVED, actorId, TARGET, id,
				trace(row.service(), row.kind(), row.name(), row.last4(), row.active()), null);
		this.keys.changed();
	}

	// ---------------------------------------------------------------- the test

	/**
	 * Tries the key with its service (no transaction: the call may take a few seconds) and keeps the result.
	 * @throws ApiException 404 key_not_found
	 */
	public Key test(UUID actorId, UUID id) {
		Row row = row(id);
		String value;
		KeyChecker.Result result;
		try {
			value = this.keys.decrypt(row.valueEnc());
			result = this.checker.check(row.service(), row.kind(), value,
					(otherKind) -> this.keys.active(row.service(), otherKind));
		}
		catch (IllegalStateException ex) {
			result = new KeyChecker.Result(false, "The key can't be read (the server's encryption key changed). Add it again.");
		}
		String message = (result.message() != null && result.message().length() > 300)
				? result.message().substring(0, 299) + "…" : result.message();
		this.jdbc.update("UPDATE integration_keys SET test_at = ?, test_ok = ?, test_message = ? WHERE id = ?", now(),
				result.ok(), message, id);
		Map<String, Object> trace = trace(row.service(), row.kind(), row.name(), row.last4(), row.active());
		trace.put("ok", result.ok());
		this.auditLog.record(AuditAction.INTEGRATION_KEY_TESTED, actorId, TARGET, id, null, trace);
		return get(id);
	}

	/** @throws ApiException 404 key_not_found */
	@Transactional(readOnly = true)
	public Key get(UUID id) {
		List<Key> found = this.jdbc.query(SELECT + " WHERE k.id = ? AND k.slot IS NULL", this::key, id);
		if (found.isEmpty()) {
			throw notFound();
		}
		return found.get(0);
	}

	// ---------------------------------------------------------------- helpers

	private static final String SELECT = """
			SELECT k.id, k.service, k.kind, k.name, k.last4, k.mode, k.active, k.created_at, k.updated_at,
			       k.updated_by, u.display_name AS updated_by_name, k.test_at, k.test_ok, k.test_message, k.value_enc
			FROM integration_keys k LEFT JOIN users u ON u.id = k.updated_by""";

	private record Row(String service, String kind, String name, String last4, boolean active, String valueEnc) {
	}

	private Row row(UUID id) {
		List<Row> rows = (id == null) ? List.of() : this.jdbc.query(
				"SELECT service, kind, name, last4, active, value_enc FROM integration_keys WHERE id = ? AND slot IS NULL",
				(rs, n) -> new Row(rs.getString("service"), rs.getString("kind"), rs.getString("name"),
						rs.getString("last4"), rs.getBoolean("active"), rs.getString("value_enc")), id);
		if (rows.isEmpty()) {
			throw notFound();
		}
		return rows.get(0);
	}

	private Key key(ResultSet rs, int n) throws SQLException {
		String service = rs.getString("service");
		String kind = rs.getString("kind");
		IntegrationCatalog.Kind def = IntegrationCatalog.service(service).flatMap((s) -> s.kind(kind)).orElse(null);
		String label = (def != null) ? def.label() : kind;
		String full = null;
		if (def != null && def.showFull()) {
			try {
				full = this.keys.decrypt(rs.getString("value_enc"));
			}
			catch (IllegalStateException ex) {
				full = null;
			}
		}
		UUID by = rs.getObject("updated_by", UUID.class);
		Timestamp testAt = rs.getTimestamp("test_at");
		return new Key(rs.getObject("id", UUID.class), service, kind, label, rs.getString("name"),
				rs.getString("last4"), rs.getBoolean("active"), rs.getString("mode"),
				rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
				(by != null) ? new UpdatedBy(by, rs.getString("updated_by_name")) : null,
				(testAt != null) ? new LastTest(testAt.toInstant(), rs.getBoolean("test_ok"), rs.getString("test_message"))
						: null,
				full);
	}

	/** The owner's current password; a wrong one counts like a wrong login (the 5th locks, as for 2FA). */
	void checkPassword(UUID actorId, String password) {
		User user = this.users.findByIdForUpdate(actorId).orElseThrow(ApiException::unauthorized);
		Instant now = this.clock.instant();
		if (user.isLocked(now)) {
			throw ApiException.locked(user.lockSecondsLeft(now));
		}
		if (password == null || user.getPasswordHash() == null
				|| !this.passwordEncoder.matches(password, user.getPasswordHash())) {
			boolean lockedNow = user.recordFailedLogin(this.auth.maxFailedAttempts(), this.auth.lockTime(), now);
			this.auditLog.recordOwn(lockedNow ? AuditAction.ACCOUNT_LOCKED : AuditAction.LOGIN_FAILED, user.getId(),
					Map.of("reason", "wrong_password"));
			throw lockedNow ? ApiException.locked(user.lockSecondsLeft(now))
					: new ApiException(HttpStatus.FORBIDDEN, "invalid_password", "Wrong password")
						.withAttemptsLeft(this.auth.maxFailedAttempts() - user.getFailedAttempts());
		}
		user.clearFailedLogins(now);
	}

	/** Serializes changes to one kind (one active at a time). */
	private void lockKind(String service, String kind) {
		this.jdbc.query("SELECT id FROM integration_keys WHERE service = ? AND kind = ? FOR UPDATE", (rs) -> {
		}, service, kind);
	}

	private boolean nameUsed(String service, String kind, String name, UUID except) {
		Integer count = this.jdbc.queryForObject("""
				SELECT count(*) FROM integration_keys WHERE service = ? AND kind = ? AND lower(name) = lower(?)
				  AND (?::uuid IS NULL OR id <> ?::uuid)""", Integer.class, service, kind, name, except, except);
		return count != null && count > 0;
	}

	private static String name(String value, List<String> reasons) {
		String name = (value != null) ? value.strip().replaceAll("\\s+", " ") : "";
		if (name.isEmpty() || name.length() > NAME_MAX) {
			reasons.add("name: 1 to " + NAME_MAX + " characters");
			return null;
		}
		return name;
	}

	static String value(String raw, IntegrationCatalog.Kind kind, List<String> reasons) {
		String value = (raw != null) ? raw.strip() : "";
		if (!VALUE.matcher(value).matches()) {
			reasons.add("value: 8 to 500 characters, no spaces");
			return null;
		}
		if (kind != null && !kind.prefixes().isEmpty() && kind.prefixes().stream().noneMatch(value::startsWith)) {
			reasons.add("value: " + kind.prefixHelp());
			return null;
		}
		if (kind != null && kind.pattern() != null && !value.matches(kind.pattern())) {
			reasons.add("value: " + kind.prefixHelp());
			return null;
		}
		return value;
	}

	static String last4(String value) {
		return value.substring(value.length() - 4);
	}

	/** What the audit log keeps: never the value. */
	private static Map<String, Object> trace(String service, String kind, String name, String last4, boolean active) {
		Map<String, Object> trace = new LinkedHashMap<>();
		trace.put("service", service);
		trace.put("kind", kind);
		trace.put("name", name);
		trace.put("last4", last4);
		trace.put("active", active);
		return trace;
	}

	private Timestamp now() {
		return Timestamp.from(this.clock.instant());
	}

	private static String serviceCodes() {
		return String.join(", ", IntegrationCatalog.SERVICES.stream().filter((s) -> !s.slotted())
			.map(IntegrationCatalog.Service::service).toList()) + " (the other services: /api/integrations/{service})";
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_key", "Some fields need a fix", reasons);
	}

	private static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "key_not_found", "Key not found");
	}

}
