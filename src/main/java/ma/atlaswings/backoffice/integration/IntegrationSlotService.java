package ma.atlaswings.backoffice.integration;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.integration.IntegrationKeyService.KindView;
import ma.atlaswings.backoffice.integration.IntegrationKeyService.LastTest;
import ma.atlaswings.backoffice.integration.IntegrationKeyService.UpdatedBy;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Settings › Integrations v2 (design/batch-24/integrations-v2-contract.md): one page, one card per service. Every
 * service but Google Maps has a Test and a Live slot (one value per kind each) and a Test | Live switch; the app uses
 * only the active slot. Saving, removing and switching need the owner's password. A value is never returned, logged
 * or audited (only its last 4 characters; ids like the WhatsApp phone number ID are shown in full).
 */
@Service
public class IntegrationSlotService {

	private static final String TARGET = "INTEGRATION_KEY";

	private final JdbcTemplate jdbc;

	private final IntegrationKeys keys;

	private final IntegrationKeyService keyService;

	private final KeyChecker checker;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ResendUsage resendUsage;

	/** Where a user's card order is kept (user_table_prefs.column_order, like a table's column order). */
	static final String ORDER_ID = "integrations";

	public IntegrationSlotService(JdbcTemplate jdbc, IntegrationKeys keys, IntegrationKeyService keyService,
			KeyChecker checker, AuditLog auditLog, Clock clock, ResendUsage resendUsage) {
		this.resendUsage = resendUsage;
		this.jdbc = jdbc;
		this.keys = keys;
		this.keyService = keyService;
		this.checker = checker;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	// ---------------------------------------------------------------- shapes

	/**
	 * One kind in a slot. Not set: set false, the rest null.
	 * @param value the whole value, only for ids (WhatsApp phone number ID, business account ID); never for keys
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record SlotValue(String kind, String kindLabel, boolean required, boolean set, String last4, String mode,
			String value, Instant updatedAt, UpdatedBy updatedBy, LastTest lastTest) {
	}

	/**
	 * @param complete every required kind is set (the switch may pick it)
	 * @param missing the required kinds not set
	 */
	public record Slot(String slot, boolean active, boolean complete, List<String> missing, List<SlotValue> values) {
	}

	/**
	 * A service's card. Slotted: activeSlot + slots {test, live}. Google Maps: keys (its list, as in batch 15).
	 * @param kinds each kind, with required (a slot needs it before it can be active)
	 * @param usage Resend only: emails left (see {@link ResendUsage.Usage})
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Card(String service, String label, String logoUrl, boolean slotted, String activeSlot,
			List<CardKind> kinds, Map<String, Slot> slots, List<IntegrationKeyService.Key> keys,
			ResendUsage.Usage usage) {
	}

	public record OrderRequest(List<String> services) {
	}

	public record Order(List<String> services) {
	}

	public record CardKind(String kind, String label, boolean secret, boolean showFull, boolean required) {
	}

	public record ValueRequest(String value, String password) {
	}

	public record ModeRequest(String slot, String password) {
	}

	// ---------------------------------------------------------------- reads

	/** Every card, in the user's order (services they never placed come after, in the default order). */
	@Transactional(readOnly = true)
	public List<Card> cards(UUID userId) {
		return order(userId).services().stream().map((code) -> card(IntegrationCatalog.service(code).orElseThrow()))
			.toList();
	}

	/** The user's card order: their saved codes still known, then the rest in the default order. */
	@Transactional(readOnly = true)
	public Order order(UUID userId) {
		List<String> saved = (userId == null) ? List.of() : this.jdbc.queryForList("""
				SELECT jsonb_array_elements_text(column_order) FROM user_table_prefs WHERE user_id = ? AND table_id = ?""",
				String.class, userId, ORDER_ID);
		List<String> out = new ArrayList<>();
		for (String code : saved) {
			if (IntegrationCatalog.service(code).isPresent() && !out.contains(code)) {
				out.add(code);
			}
		}
		for (IntegrationCatalog.Service s : IntegrationCatalog.SERVICES) {
			if (!out.contains(s.service())) {
				out.add(s.service());
			}
		}
		return new Order(List.copyOf(out));
	}

	/**
	 * Saves the user's card order (no password, not audited). Codes left out keep the default order after these.
	 * @throws ApiException 400 invalid_order
	 */
	@Transactional
	public Order saveOrder(UUID userId, OrderRequest body) {
		List<String> reasons = new ArrayList<>();
		List<String> services = (body != null) ? body.services() : null;
		if (services == null) {
			reasons.add("services: a list of service codes");
		}
		else {
			List<String> seen = new ArrayList<>();
			for (String code : services) {
				if (code == null || IntegrationCatalog.service(code).isEmpty()) {
					reasons.add("services: unknown service " + code);
				}
				else if (seen.contains(code)) {
					reasons.add("services: " + code + " is there twice");
				}
				else {
					seen.add(code);
				}
			}
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_order", "Some fields need a fix", reasons);
		}
		this.jdbc.update("""
				INSERT INTO user_table_prefs (user_id, table_id, column_order, hidden, updated_at)
				VALUES (?, ?, ?::jsonb, '[]', ?)
				ON CONFLICT (user_id, table_id) DO UPDATE SET column_order = EXCLUDED.column_order,
				                                              updated_at = EXCLUDED.updated_at""", userId, ORDER_ID,
				json(services), now());
		return order(userId);
	}

	private static String json(List<String> codes) {
		StringBuilder out = new StringBuilder("[");
		for (int i = 0; i < codes.size(); i++) {
			out.append((i > 0) ? "," : "").append('"').append(codes.get(i)).append('"');
		}
		return out.append(']').toString();
	}

	/** @throws ApiException 400 invalid_key (unknown service) */
	@Transactional(readOnly = true)
	public Card card(String service) {
		return card(service(service, false));
	}

	private Card card(IntegrationCatalog.Service s) {
		String logoUrl = this.keyService.services().stream().filter((v) -> v.service().equals(s.service()))
			.map(IntegrationKeyService.ServiceView::logoUrl).findFirst().orElse(null);
		List<CardKind> kinds = s.kinds().stream().map((k) -> new CardKind(k.kind(), k.label(), k.secret(),
				k.showFull(), s.required().contains(k.kind()))).toList();
		if (!s.slotted()) {
			return new Card(s.service(), s.label(), logoUrl, false, null, kinds, null,
					this.keyService.list(s.service()), null);
		}
		String active = activeSlot(s);
		Map<String, Slot> slots = new LinkedHashMap<>();
		for (String slot : List.of(IntegrationCatalog.TEST, IntegrationCatalog.LIVE)) {
			slots.put(slot, slot(s, slot, slot.equals(active)));
		}
		return new Card(s.service(), s.label(), logoUrl, true, active, kinds, slots, null,
				"resend".equals(s.service()) ? this.resendUsage.usage() : null);
	}

	private Slot slot(IntegrationCatalog.Service s, String slot, boolean active) {
		Map<String, SlotValue> stored = new LinkedHashMap<>();
		this.jdbc.query("""
				SELECT k.kind, k.last4, k.mode, k.value_enc, k.updated_at, k.updated_by, u.display_name AS by_name,
				       k.test_at, k.test_ok, k.test_message
				FROM integration_keys k LEFT JOIN users u ON u.id = k.updated_by
				WHERE k.service = ? AND k.slot = ?""", (rs) -> {
			String kind = rs.getString("kind");
			IntegrationCatalog.Kind def = s.kind(kind).orElse(null);
			if (def == null) {
				return;
			}
			String full = null;
			if (def.showFull()) {
				try {
					full = this.keys.decrypt(rs.getString("value_enc"));
				}
				catch (IllegalStateException ex) {
					full = null;
				}
			}
			UUID by = rs.getObject("updated_by", UUID.class);
			Timestamp testAt = rs.getTimestamp("test_at");
			stored.put(kind, new SlotValue(kind, def.label(), s.required().contains(kind), true, rs.getString("last4"),
					rs.getString("mode"), full, rs.getTimestamp("updated_at").toInstant(),
					(by != null) ? new UpdatedBy(by, rs.getString("by_name")) : null,
					(testAt != null) ? new LastTest(testAt.toInstant(), rs.getBoolean("test_ok"),
							rs.getString("test_message")) : null));
		}, s.service(), slot);
		List<SlotValue> values = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		for (IntegrationCatalog.Kind k : s.kinds()) {
			SlotValue v = stored.get(k.kind());
			boolean required = s.required().contains(k.kind());
			values.add((v != null) ? v
					: new SlotValue(k.kind(), k.label(), required, false, null, null, null, null, null, null));
			if (v == null && required) {
				missing.add(k.kind());
			}
		}
		return new Slot(slot, active, missing.isEmpty(), missing, values);
	}

	// ---------------------------------------------------------------- writes (owner's password)

	/**
	 * Sets or replaces a slot's value (also in the active slot: the app uses it right away).
	 * @throws ApiException 400 invalid_key, 403 invalid_password, 423 locked
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public void save(UUID actorId, String service, String slot, String kind, ValueRequest body) {
		IntegrationCatalog.Service s = service(service, true);
		List<String> reasons = new ArrayList<>();
		String cleanSlot = slot(slot, reasons);
		IntegrationCatalog.Kind def = kind(s, kind, reasons);
		String value = (def != null) ? IntegrationKeyService.value((body != null) ? body.value() : null, def, reasons)
				: null;
		if (value != null && cleanSlot != null) {
			String problem = IntegrationCatalog.slotProblem(s.service(), def.kind(), cleanSlot, value);
			if (problem != null) {
				reasons.add("value: " + problem);
			}
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		this.keyService.checkPassword(actorId, (body != null) ? body.password() : null);
		lock(s.service());
		Stored old = stored(s.service(), def.kind(), cleanSlot);
		Timestamp now = now();
		String last4 = IntegrationKeyService.last4(value);
		String mode = IntegrationCatalog.mode(s.service(), def.kind(), value);
		UUID id;
		if (old == null) {
			id = UUID.randomUUID();
			this.jdbc.update("""
					INSERT INTO integration_keys (id, service, kind, name, value_enc, last4, mode, active, slot,
					                              created_at, updated_at, updated_by)
					VALUES (?, ?, ?, ?, ?, ?, ?, false, ?, ?, ?, ?)""", id, s.service(), def.kind(), slotName(cleanSlot),
					this.keys.encrypt(value), last4, mode, cleanSlot, now, now, actorId);
			this.auditLog.record(AuditAction.INTEGRATION_KEY_ADDED, actorId, TARGET, id, null,
					trace(s.service(), def.kind(), cleanSlot, last4));
		}
		else {
			id = old.id();
			this.jdbc.update("""
					UPDATE integration_keys SET value_enc = ?, last4 = ?, mode = ?, updated_at = ?, updated_by = ?,
					       test_at = NULL, test_ok = NULL, test_message = NULL
					WHERE id = ?""", this.keys.encrypt(value), last4, mode, now, actorId, id);
			this.auditLog.record(AuditAction.INTEGRATION_KEY_REPLACED, actorId, TARGET, id,
					trace(s.service(), def.kind(), cleanSlot, old.last4()), trace(s.service(), def.kind(), cleanSlot, last4));
		}
		this.keys.changed();
	}

	/**
	 * Removes a slot's value; not from the active slot.
	 * @throws ApiException 400 invalid_key, 403, 404 key_not_found, 409 slot_active, 423
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public void remove(UUID actorId, String service, String slot, String kind, IntegrationKeyService.PasswordRequest body) {
		IntegrationCatalog.Service s = service(service, true);
		List<String> reasons = new ArrayList<>();
		String cleanSlot = slot(slot, reasons);
		IntegrationCatalog.Kind def = kind(s, kind, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		this.keyService.checkPassword(actorId, (body != null) ? body.password() : null);
		lock(s.service());
		if (cleanSlot.equals(activeSlot(s))) {
			throw new ApiException(HttpStatus.CONFLICT, "slot_active",
					"This slot is in use. Switch to the other slot first.");
		}
		Stored old = stored(s.service(), def.kind(), cleanSlot);
		if (old == null) {
			throw new ApiException(HttpStatus.NOT_FOUND, "key_not_found", "Key not found");
		}
		this.jdbc.update("DELETE FROM integration_keys WHERE id = ?", old.id());
		this.auditLog.record(AuditAction.INTEGRATION_KEY_REMOVED, actorId, TARGET, old.id(),
				trace(s.service(), def.kind(), cleanSlot, old.last4()), null);
		this.keys.changed();
	}

	/**
	 * Test | Live: the app uses the chosen slot right away. The slot must hold every required kind.
	 * @throws ApiException 400 invalid_key, 403, 409 slot_incomplete {reasons: ["kind: missing"]}, 423
	 */
	@Transactional(noRollbackFor = ApiException.class)
	public void switchTo(UUID actorId, String service, ModeRequest body) {
		IntegrationCatalog.Service s = service(service, true);
		List<String> reasons = new ArrayList<>();
		String slot = slot((body != null) ? body.slot() : null, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		this.keyService.checkPassword(actorId, body.password());
		lock(s.service());
		String before = activeSlot(s);
		Slot target = slot(s, slot, false);
		if (!target.complete()) {
			throw ApiException.withReasons(HttpStatus.CONFLICT, "slot_incomplete",
					"The " + slotName(slot) + " slot is missing a key", target.missing().stream()
						.map((k) -> k + ": missing").toList());
		}
		this.jdbc.update("""
				INSERT INTO integration_modes (service, active_slot, updated_at, updated_by) VALUES (?, ?, ?, ?)
				ON CONFLICT (service) DO UPDATE SET active_slot = EXCLUDED.active_slot, updated_at = EXCLUDED.updated_at,
				                                    updated_by = EXCLUDED.updated_by""", s.service(), slot, now(), actorId);
		if (!slot.equals(before)) {
			this.auditLog.record(AuditAction.INTEGRATION_MODE_SWITCHED, actorId, "INTEGRATION_SERVICE", s.service(),
					Map.of("service", s.service(), "slot", before), Map.of("service", s.service(), "slot", slot));
		}
		this.keys.changed();
	}

	/**
	 * Tries a slot's value with its service (no transaction: it may take a few seconds) and keeps the result.
	 * @throws ApiException 400 invalid_key, 404 key_not_found
	 */
	public void test(UUID actorId, String service, String slot, String kind) {
		IntegrationCatalog.Service s = service(service, true);
		List<String> reasons = new ArrayList<>();
		String cleanSlot = slot(slot, reasons);
		IntegrationCatalog.Kind def = kind(s, kind, reasons);
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		Stored row = stored(s.service(), def.kind(), cleanSlot);
		if (row == null) {
			throw new ApiException(HttpStatus.NOT_FOUND, "key_not_found", "Key not found");
		}
		KeyChecker.Result result;
		try {
			result = this.checker.check(s.service(), def.kind(), this.keys.decrypt(row.valueEnc()),
					(other) -> otherValue(s.service(), other, cleanSlot));
		}
		catch (IllegalStateException ex) {
			result = new KeyChecker.Result(false,
					"The key can't be read (the server's encryption key changed). Save it again.");
		}
		String message = (result.message() != null && result.message().length() > 300)
				? result.message().substring(0, 299) + "…" : result.message();
		this.jdbc.update("UPDATE integration_keys SET test_at = ?, test_ok = ?, test_message = ? WHERE id = ?", now(),
				result.ok(), message, row.id());
		Map<String, Object> trace = trace(s.service(), def.kind(), cleanSlot, row.last4());
		trace.put("ok", result.ok());
		this.auditLog.record(AuditAction.INTEGRATION_KEY_TESTED, actorId, TARGET, row.id(), null, trace);
	}

	// ---------------------------------------------------------------- helpers

	private record Stored(UUID id, String last4, String valueEnc) {
	}

	private Stored stored(String service, String kind, String slot) {
		return this.jdbc.query("""
				SELECT id, last4, value_enc FROM integration_keys WHERE service = ? AND kind = ? AND slot = ?""",
				(rs, n) -> new Stored(rs.getObject("id", UUID.class), rs.getString("last4"), rs.getString("value_enc")),
				service, kind, slot).stream().findFirst().orElse(null);
	}

	private String otherValue(String service, String kind, String slot) {
		Stored other = stored(service, kind, slot);
		try {
			return (other != null) ? this.keys.decrypt(other.valueEnc()) : null;
		}
		catch (IllegalStateException ex) {
			return null;
		}
	}

	private String activeSlot(IntegrationCatalog.Service s) {
		return this.jdbc.queryForList("SELECT active_slot FROM integration_modes WHERE service = ?", String.class,
				s.service()).stream().findFirst().orElse(s.defaultSlot());
	}

	/** One change at a time per service (slot values and the switch). */
	private void lock(String service) {
		this.jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", "integration:" + service);
	}

	private static IntegrationCatalog.Service service(String code, boolean slotted) {
		IntegrationCatalog.Service s = (code != null) ? IntegrationCatalog.service(code).orElse(null) : null;
		if (s == null) {
			throw invalid(List.of("service: one of " + String.join(", ",
					IntegrationCatalog.SERVICES.stream().map(IntegrationCatalog.Service::service).toList())));
		}
		if (slotted && !s.slotted()) {
			throw invalid(List.of("service: " + s.label() + " has no slots (its keys: /api/integrations/keys)"));
		}
		return s;
	}

	private static String slot(String value, List<String> reasons) {
		if (IntegrationCatalog.TEST.equals(value) || IntegrationCatalog.LIVE.equals(value)) {
			return value;
		}
		reasons.add("slot: test or live");
		return null;
	}

	private static IntegrationCatalog.Kind kind(IntegrationCatalog.Service s, String kind, List<String> reasons) {
		IntegrationCatalog.Kind def = (kind != null) ? s.kind(kind).orElse(null) : null;
		if (def == null) {
			reasons.add("kind: one of " + String.join(", ", s.kinds().stream().map(IntegrationCatalog.Kind::kind).toList()));
		}
		return def;
	}

	private static String slotName(String slot) {
		return IntegrationCatalog.TEST.equals(slot) ? "Test" : "Live";
	}

	/** What the audit log keeps: never the value. */
	private static Map<String, Object> trace(String service, String kind, String slot, String last4) {
		Map<String, Object> trace = new LinkedHashMap<>();
		trace.put("service", service);
		trace.put("kind", kind);
		trace.put("slot", slot);
		trace.put("last4", last4);
		return trace;
	}

	private Timestamp now() {
		return Timestamp.from(this.clock.instant());
	}

	private static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_key", "Some fields need a fix", reasons);
	}

}
