package ma.atlaswings.backoffice.auth;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Absolute session age: a session older than {@code maxAge} (7 days) since its login is
 * deleted, even if it was used all the time. The idle limit (12 hours) is done by Spring
 * Session itself. Runs before the security context is loaded, so the request continues
 * as not logged in.
 */
public class SessionMaxAgeFilter extends OncePerRequestFilter {

	private final Duration maxAge;

	private final Clock clock;

	public SessionMaxAgeFilter(Duration maxAge, Clock clock) {
		this.maxAge = maxAge;
		this.clock = clock;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		HttpSession session = request.getSession(false);
		if (session != null) {
			Instant loginAt = SessionLogin.loginAt(session);
			if (loginAt != null && !this.clock.instant().isBefore(loginAt.plus(this.maxAge))) {
				session.invalidate();
			}
		}
		chain.doFilter(request, response);
	}

}
