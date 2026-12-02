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
 * Absolute session ages. A full session older than {@code maxAge} (12 hours) since its
 * login is deleted, even if it was used all the time. A half-done 2FA login older than
 * {@code pendingTimeout} (10 minutes) is deleted too. The idle limit (12 hours) is done by
 * Spring Session itself. Runs before the security context is loaded, so the request
 * continues as not logged in.
 */
public class SessionMaxAgeFilter extends OncePerRequestFilter {

	private final Duration maxAge;

	private final Duration pendingTimeout;

	private final Clock clock;

	public SessionMaxAgeFilter(Duration maxAge, Duration pendingTimeout, Clock clock) {
		this.maxAge = maxAge;
		this.pendingTimeout = pendingTimeout;
		this.clock = clock;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		HttpSession session = request.getSession(false);
		if (session != null && isTooOld(session)) {
			session.invalidate();
		}
		chain.doFilter(request, response);
	}

	private boolean isTooOld(HttpSession session) {
		Instant now = this.clock.instant();
		Instant loginAt = SessionLogin.loginAt(session);
		if (loginAt != null && !now.isBefore(loginAt.plus(this.maxAge))) {
			return true;
		}
		Instant pendingAt = SessionLogin.pendingAt(session);
		return pendingAt != null && !now.isBefore(pendingAt.plus(this.pendingTimeout));
	}

}
