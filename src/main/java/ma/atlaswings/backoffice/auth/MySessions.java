package ma.atlaswings.backoffice.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;

/**
 * The logged-in user's own signed-in sessions (Security page). Built on the Spring
 * Session JDBC rows: what we show is stored as session attributes at sign-in
 * ({@link SessionLogin}), so it disappears with the session. Only full logins are listed
 * (not a half-done 2FA login). The session id (the cookie secret) never leaves the server.
 */
@Service
public class MySessions {

	private final FindByIndexNameSessionRepository<? extends Session> sessions;

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	public MySessions(FindByIndexNameSessionRepository<? extends Session> sessions, JdbcTemplate jdbc,
			AuditLog auditLog) {
		this.sessions = sessions;
		this.jdbc = jdbc;
		this.auditLog = auditLog;
	}

	/** Current session first, then the most recently used. Reads only (safe to call in parallel). */
	public List<MySession> list(UUID userId, String currentSessionId) {
		List<MySession> result = new ArrayList<>();
		for (SignedIn signedIn : signedIn(userId)) {
			result.add(view(signedIn, currentSessionId));
		}
		result.sort(Comparator.comparing(MySession::current)
			.reversed()
			.thenComparing(MySession::lastSeenAt, Comparator.reverseOrder()));
		return result;
	}

	/**
	 * Signs out one of the user's other sessions.
	 * @throws ApiException 404 {@code session_not_found}, 409 {@code current_session} (use
	 * logout for this one)
	 */
	public void revoke(UUID userId, String publicId, String currentSessionId) {
		SignedIn target = signedIn(userId).stream()
			.filter((signedIn) -> signedIn.publicId().equals(publicId))
			.findFirst()
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "session_not_found", "Session not found"));
		if (target.session().getId().equals(currentSessionId)) {
			throw new ApiException(HttpStatus.CONFLICT, "current_session",
					"This is the session you are using: log out instead");
		}
		MySession view = view(target, currentSessionId);
		this.sessions.deleteById(target.session().getId());
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("sessionId", view.id());
		details.put("ip", view.ip());
		details.put("userAgent", view.userAgent());
		this.auditLog.recordOwn(AuditAction.SESSION_REVOKED, userId, details);
	}

	/**
	 * Signs out every session of the user except the current one (half-done 2FA logins
	 * too), in one call, with one action log entry ({@code LOGOUT_OTHERS}, the count).
	 * @return how many sessions were signed out (0 is fine)
	 */
	public int revokeOthers(UUID userId, String currentSessionId) {
		int count = 0;
		for (String id : this.sessions.findByPrincipalName(userId.toString()).keySet()) {
			if (!id.equals(currentSessionId)) {
				this.sessions.deleteById(id);
				count++;
			}
		}
		this.auditLog.recordOwn(AuditAction.LOGOUT_OTHERS, userId, Map.of("count", count));
		return count;
	}

	/**
	 * The user's fully signed-in sessions. The public id is the one set at sign-in; a
	 * session signed in before this feature uses the random internal key of its Spring
	 * Session row instead (also never the cookie). Nothing is written here.
	 */
	private List<SignedIn> signedIn(UUID userId) {
		Map<String, String> rowKeys = new HashMap<>();
		this.jdbc.query("SELECT session_id, primary_id FROM spring_session WHERE principal_name = ?",
				(RowCallbackHandler) (row) -> rowKeys.put(row.getString("session_id"), row.getString("primary_id")),
				userId.toString());
		List<SignedIn> result = new ArrayList<>();
		// One session at a time: findByPrincipalName joins the attribute rows without an ORDER BY and can split a
		// session in two when its rows come back interleaved with another's (a session then went missing).
		rowKeys.keySet().stream().sorted().forEach((id) -> {
			Session session = this.sessions.findById(id);
			if (session == null || session.getAttribute(SessionLogin.LOGIN_AT_ATTRIBUTE) == null
					|| session.isExpired()) {
				return;
			}
			String publicId = session.getAttribute(SessionLogin.PUBLIC_ID_ATTRIBUTE);
			if (publicId == null) {
				publicId = rowKeys.get(id);
			}
			if (publicId != null) {
				result.add(new SignedIn(session, publicId));
			}
		});
		return result;
	}

	private static MySession view(SignedIn signedIn, String currentSessionId) {
		Session session = signedIn.session();
		Object loginAt = session.getAttribute(SessionLogin.LOGIN_AT_ATTRIBUTE);
		Instant createdAt = (loginAt instanceof Long millis) ? Instant.ofEpochMilli(millis) : session.getCreationTime();
		return new MySession(signedIn.publicId(), session.getAttribute(SessionLogin.USER_AGENT_ATTRIBUTE),
				session.getAttribute(SessionLogin.IP_ATTRIBUTE), createdAt, session.getLastAccessedTime(),
				session.getId().equals(currentSessionId));
	}

	private record SignedIn(Session session, String publicId) {
	}

	/**
	 * One signed-in session as the user sees it.
	 * @param id opaque public id (use it to sign the session out); not the session cookie
	 * @param userAgent the browser at sign-in (raw User-Agent), or null if unknown
	 * @param ip the client IP at sign-in, or null if unknown
	 * @param createdAt when this sign-in happened
	 * @param lastSeenAt the last request with this session
	 * @param current true for the session making this request
	 */
	public record MySession(String id, String userAgent, String ip, Instant createdAt, Instant lastSeenAt,
			boolean current) {
	}

}
