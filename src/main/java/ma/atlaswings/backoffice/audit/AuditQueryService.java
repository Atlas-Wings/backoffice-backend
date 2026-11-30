package ma.atlaswings.backoffice.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.PageResponse;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the action log (ACC-21, ACC-22): filters, newest first, paged. OWNER sees
 * everything; MANAGER only sees category OPERATIONS; FLEET sees nothing.
 */
@Service
public class AuditQueryService {

	public static final int MAX_PAGE_SIZE = 100;

	private final JdbcTemplate jdbc;

	private final JsonMapper json;

	private final UserRepository users;

	public AuditQueryService(JdbcTemplate jdbc, JsonMapper json, UserRepository users) {
		this.jdbc = jdbc;
		this.json = json;
		this.users = users;
	}

	/**
	 * @param userId rows where this user is the actor or the target user
	 * @param from inclusive
	 * @param to exclusive
	 */
	@Transactional(readOnly = true)
	public PageResponse<AuditEntryResponse> search(UUID actorId, UUID userId, String action, AuditCategory category,
			Instant from, Instant to, String targetType, String targetId, int page, int size) {
		User actor = this.users.findById(actorId).orElseThrow(ApiException::unauthorized);
		StringBuilder where = new StringBuilder(" WHERE 1 = 1");
		List<Object> args = new ArrayList<>();
		if (actor.getRole() != Role.OWNER) {
			// ACC-22: a MANAGER only sees day-to-day operations.
			where.append(" AND a.category = ?");
			args.add(AuditCategory.OPERATIONS.name());
		}
		if (category != null) {
			where.append(" AND a.category = ?");
			args.add(category.name());
		}
		if (userId != null) {
			where.append(" AND (a.actor_id = ? OR (a.target_type = 'USER' AND a.target_id = ?))");
			args.add(userId);
			args.add(userId.toString());
		}
		if (action != null && !action.isBlank()) {
			where.append(" AND a.action = ?");
			args.add(action.trim());
		}
		if (from != null) {
			where.append(" AND a.created_at >= ?");
			args.add(Timestamp.from(from));
		}
		if (to != null) {
			where.append(" AND a.created_at < ?");
			args.add(Timestamp.from(to));
		}
		if (targetType != null && !targetType.isBlank()) {
			where.append(" AND a.target_type = ?");
			args.add(targetType.trim());
		}
		if (targetId != null && !targetId.isBlank()) {
			where.append(" AND a.target_id = ?");
			args.add(targetId.trim());
		}
		int pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
		int pageNumber = Math.max(0, page);
		Long total = this.jdbc.queryForObject("SELECT count(*) FROM audit_log a" + where, Long.class, args.toArray());
		List<Object> pageArgs = new ArrayList<>(args);
		pageArgs.add(pageSize);
		pageArgs.add((long) pageNumber * pageSize);
		List<AuditEntryResponse> items = this.jdbc.query("""
				SELECT a.*, a.old_value::text AS old_json, a.new_value::text AS new_json, u.display_name
				FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id""" + where
				+ " ORDER BY a.created_at DESC, a.id DESC LIMIT ? OFFSET ?", this::map, pageArgs.toArray());
		long totalItems = (total != null) ? total : 0;
		return new PageResponse<>(items, pageNumber, pageSize, totalItems,
				(int) ((totalItems + pageSize - 1) / pageSize));
	}

	private AuditEntryResponse map(ResultSet rs, int rowNum) throws SQLException {
		UUID actorId = rs.getObject("actor_id", UUID.class);
		return new AuditEntryResponse(rs.getLong("id"), rs.getTimestamp("created_at").toInstant(),
				new AuditEntryResponse.Actor(rs.getString("actor_type"), actorId, rs.getString("actor_email"),
						rs.getString("display_name")),
				rs.getString("action"), AuditCategory.valueOf(rs.getString("category")), rs.getString("target_type"),
				rs.getString("target_id"), readJson(rs.getString("old_json")), readJson(rs.getString("new_json")),
				rs.getString("client_ip"), rs.getString("peer_ip"), rs.getString("user_agent"));
	}

	private JsonNode readJson(String text) {
		return (text != null) ? this.json.readTree(text) : null;
	}

}
