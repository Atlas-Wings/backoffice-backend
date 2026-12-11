package ma.atlaswings.backoffice.permission;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.Role;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who may do what. OWNER: every key, always. MANAGER: the keys stored for them (read on every
 * request, so a change works on their next click). FLEET: none (only "My trips", unchanged).
 */
@Service
public class PermissionService {

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	public PermissionService(JdbcTemplate jdbc, AuditLog auditLog) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
	}

	/** The keys of a user, in catalogue order. */
	@Transactional(readOnly = true)
	public List<String> keysOf(UUID userId, Role role) {
		return switch (role) {
			case OWNER -> PermissionCatalog.KEYS;
			case FLEET -> List.of();
			case MANAGER -> stored(userId);
		};
	}

	/**
	 * A check in code, when the key depends on the body (a calendar rule: STOP or a price).
	 * @throws ApiException 403 missing_permission
	 */
	public void require(UUID userId, Role role, String key) {
		if (!keysOf(userId, role).contains(key)) {
			throw PermissionInterceptor.missing(key);
		}
	}

	/**
	 * A manager's keys (the permissions page).
	 * @throws ApiException 404 user_not_found, 409 not_a_manager
	 */
	@Transactional(readOnly = true)
	public List<String> ofManager(UUID managerId) {
		manager(managerId);
		return stored(managerId);
	}

	/**
	 * Replaces a manager's keys (OWNER only, checked by the controller). View keys are added for
	 * every other key of a page. Writes PERMISSIONS_CHANGED when something changed.
	 * @throws ApiException 400 invalid_permissions, 404 user_not_found, 409 not_a_manager
	 */
	@Transactional
	public List<String> replace(UUID actorId, UUID managerId, List<String> keys) {
		manager(managerId);
		this.jdbc.queryForList("SELECT id FROM users WHERE id = ? FOR UPDATE", UUID.class, managerId);
		return write(actorId, managerId, checked(keys));
	}

	/**
	 * Sets the keys of a new manager (invite) or of a user who becomes a manager: the given keys,
	 * or the defaults when null.
	 * @throws ApiException 400 invalid_permissions
	 */
	@Transactional
	public List<String> setForNewManager(UUID actorId, UUID userId, List<String> keys) {
		return write(actorId, userId, (keys != null) ? checked(keys) : PermissionCatalog.MANAGER_DEFAULTS);
	}

	/** A user who is no longer a manager keeps no keys. */
	@Transactional
	public void clear(UUID userId) {
		this.jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", userId);
	}

	/**
	 * Known keys only, with the implied view keys.
	 * @throws ApiException 400 invalid_permissions
	 */
	public static List<String> checked(List<String> keys) {
		if (keys == null) {
			throw ApiException.badRequest("invalid_permissions", "The permissions are not valid",
					List.of("permissions: required (a list of keys, may be empty)"));
		}
		List<String> reasons = new ArrayList<>();
		for (String key : keys) {
			if (key == null || !PermissionCatalog.isKey(key)) {
				reasons.add("permissions: unknown key " + key);
			}
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_permissions", "The permissions are not valid", reasons);
		}
		return PermissionCatalog.withViews(keys);
	}

	private List<String> write(UUID actorId, UUID userId, List<String> next) {
		List<String> before = stored(userId);
		if (before.equals(next)) {
			return before;
		}
		this.jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", userId);
		for (String key : next) {
			this.jdbc.update("INSERT INTO user_permissions (user_id, permission_key) VALUES (?, ?)", userId, key);
		}
		Map<String, Object> change = new LinkedHashMap<>();
		change.put("permissions", next);
		change.put("added", next.stream().filter((key) -> !before.contains(key)).toList());
		change.put("removed", before.stream().filter((key) -> !next.contains(key)).toList());
		this.auditLog.record(AuditAction.PERMISSIONS_CHANGED, actorId, AuditLog.TARGET_USER, userId,
				Map.of("permissions", before), change);
		return next;
	}

	private List<String> stored(UUID userId) {
		List<String> found = this.jdbc.queryForList("SELECT permission_key FROM user_permissions WHERE user_id = ?",
				String.class, userId);
		return PermissionCatalog.KEYS.stream().filter(found::contains).toList();
	}

	private void manager(UUID userId) {
		List<String> role = this.jdbc.queryForList("SELECT role FROM users WHERE id = ?", String.class, userId);
		if (role.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "user_not_found", "User not found");
		}
		if (!Role.MANAGER.name().equals(role.get(0))) {
			throw new ApiException(HttpStatus.CONFLICT, "not_a_manager",
					"Only managers have permissions (the owner has all, fleet has My trips)");
		}
	}

}
