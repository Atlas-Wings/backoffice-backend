package ma.atlaswings.backoffice.audit;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * One action log row.
 * @param actor who did it ({@code type} USER or SYSTEM)
 * @param oldValue before (JSON, or null)
 * @param newValue after or details (JSON, or null)
 * @param clientIp first X-Forwarded-For address (can be spoofed until the backend is hidden)
 * @param peerIp the direct peer (the proxy)
 */
public record AuditEntryResponse(long id, Instant at, Actor actor, String action, AuditCategory category,
		String targetType, String targetId, JsonNode oldValue, JsonNode newValue, String clientIp, String peerIp,
		String userAgent) {

	/**
	 * @param id null for SYSTEM
	 * @param email the actor's email at that time
	 * @param displayName today's display name (null if the user is gone)
	 */
	public record Actor(String type, UUID id, String email, String displayName) {
	}

}
