package ma.atlaswings.backoffice.auth;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Login history of known users (table login_events), with time, IP and browser. */
@Component
public class LoginEvents {

	/** IPv6 text is at most 45 characters. */
	private static final int MAX_IP_LENGTH = 45;

	private static final int MAX_USER_AGENT_LENGTH = 512;

	private final JdbcTemplate jdbc;

	private final Clock clock;

	public LoginEvents(JdbcTemplate jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public void record(UUID userId, LoginEvent event, HttpServletRequest request) {
		record(userId, event, request.getRemoteAddr(), request.getHeader(HttpHeaders.USER_AGENT));
	}

	public void record(UUID userId, LoginEvent event, String ip, String userAgent) {
		this.jdbc.update(
				"INSERT INTO login_events (id, user_id, event, created_at, ip, user_agent) VALUES (?, ?, ?, ?, ?, ?)",
				UUID.randomUUID(), userId, event.name(), Timestamp.from(this.clock.instant()),
				cut(ip, MAX_IP_LENGTH), cut(userAgent, MAX_USER_AGENT_LENGTH));
	}

	private static String cut(String value, int max) {
		return (value != null && value.length() > max) ? value.substring(0, max) : value;
	}

}
