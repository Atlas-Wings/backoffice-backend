package ma.atlaswings.backoffice.workspace;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.user.AppearancePreferences;
import tools.jackson.databind.JsonNode;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The workspace appearance (owner, 2026-12-11): Settings &gt; General is OWNER only and its values
 * are applied to every user. Same fields and rules as {@link AppearancePreferences}; stored in
 * {@code workspace_settings.appearance} (seeded from the owner's own settings by V26).
 */
@Service
public class AppearanceService {

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final Clock clock;

	public AppearanceService(JdbcTemplate jdbc, AuditLog auditLog, Clock clock) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/** The values every user sees (saved values merged over the defaults; never fails). */
	@Transactional(readOnly = true)
	public AppearancePreferences current() {
		return AppearancePreferences
			.fromStored(this.jdbc.queryForObject("SELECT appearance::text FROM workspace_settings WHERE id = 1",
					String.class));
	}

	/**
	 * Replaces the appearance (the full object, like PUT /api/me/preferences).
	 * @throws ma.atlaswings.backoffice.common.ApiException 400 invalid_preferences
	 */
	@Transactional
	public AppearancePreferences update(UUID actorId, JsonNode body) {
		this.jdbc.queryForList("SELECT id FROM workspace_settings WHERE id = 1 FOR UPDATE", Integer.class);
		AppearancePreferences before = current();
		AppearancePreferences next = AppearancePreferences.fromRequest(body, before);
		if (!next.equals(before)) {
			this.jdbc.update("UPDATE workspace_settings SET appearance = ?::jsonb, updated_at = ?, updated_by = ? "
					+ "WHERE id = 1", next.toJson(), Timestamp.from(this.clock.instant()), actorId);
			this.auditLog.record(AuditAction.APPEARANCE_CHANGED, actorId, FaviconService.TARGET, null, before, next);
		}
		return next;
	}

}
