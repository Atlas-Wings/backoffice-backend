package ma.atlaswings.backoffice.audit;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the action log (ACC-19). Every module uses this one service:
 *
 * <pre>
 * auditLog.record(AuditAction.ROLE_CHANGED, actorId, "USER", user.getId(), oldValues, newValues);
 * </pre>
 *
 * The row is written in the caller's transaction (no log without the change, no change
 * without the log). Client IP, proxy IP and browser come from the current HTTP request.
 * Old and new values are any objects (saved as JSON); never put passwords, tokens or
 * secrets in them. Rows can never be changed or deleted (database trigger, ACC-20).
 */
@Service
public class AuditLog {

	public static final String TARGET_USER = "USER";

	private static final int MAX_USER_AGENT_LENGTH = 512;

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final Clock clock;

	public AuditLog(JdbcTemplate jdbc, JsonMapper json, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.clock = clock;
	}

	/**
	 * @param actorId the user who did it, or null for SYSTEM
	 * @param targetType what it was done to, e.g. {@link #TARGET_USER} (or null)
	 * @param targetId id of the target (or null)
	 * @param oldValue before (or null)
	 * @param newValue after, or details like {@code {"reason":"wrong_password"}} (or null)
	 */
	public void record(AuditAction action, UUID actorId, String targetType, Object targetId, Object oldValue,
			Object newValue) {
		HttpServletRequest request = currentRequest();
		ClientIp ip = (request != null) ? ClientIp.of(request) : null;
		String userAgent = (request != null) ? request.getHeader(HttpHeaders.USER_AGENT) : null;
		if (userAgent != null && userAgent.length() > MAX_USER_AGENT_LENGTH) {
			userAgent = userAgent.substring(0, MAX_USER_AGENT_LENGTH);
		}
		String actorEmail = (actorId != null) ? actorEmail(actorId) : null;
		this.jdbc.update("""
				INSERT INTO audit_log (created_at, actor_type, actor_id, actor_email, action, category, target_type,
				                       target_id, old_value, new_value, client_ip, peer_ip, user_agent)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?)""", Timestamp.from(this.clock.instant()),
				(actorId != null) ? "USER" : "SYSTEM", actorId, actorEmail, action.name(), action.category().name(),
				targetType, (targetId != null) ? targetId.toString() : null, toJson(oldValue), toJson(newValue),
				(ip != null) ? ip.client() : null, (ip != null) ? ip.peer() : null, userAgent);
	}

	/** Shortcut: the user did something to their own account. */
	public void recordOwn(AuditAction action, UUID userId, Object newValue) {
		record(action, userId, TARGET_USER, userId, null, newValue);
	}

	private String actorEmail(UUID actorId) {
		List<String> found = this.jdbc.queryForList("SELECT email FROM users WHERE id = ?", String.class, actorId);
		return found.isEmpty() ? null : found.get(0);
	}

	private String toJson(Object value) {
		return (value != null) ? this.json.writeValueAsString(value) : null;
	}

	private static HttpServletRequest currentRequest() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		return (attributes instanceof ServletRequestAttributes servlet) ? servlet.getRequest() : null;
	}

}
