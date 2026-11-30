package ma.atlaswings.backoffice.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import ma.atlaswings.backoffice.user.User;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.stereotype.Component;

/**
 * Starts the logged-in session: new session id (stops session fixation), user saved in
 * the session, login time saved (for the 7-day max age), new CSRF token.
 */
@Component
public class SessionLogin {

	/** Session attribute: when this session's login happened (epoch milliseconds). */
	public static final String LOGIN_AT_ATTRIBUTE = "backoffice.loginAt";

	private final SecurityContextRepository securityContextRepository;

	private final CsrfTokenRepository csrfTokenRepository;

	private final Clock clock;

	private final SecurityContextHolderStrategy securityContextHolderStrategy = SecurityContextHolder
		.getContextHolderStrategy();

	public SessionLogin(SecurityContextRepository securityContextRepository, CsrfTokenRepository csrfTokenRepository,
			Clock clock) {
		this.securityContextRepository = securityContextRepository;
		this.csrfTokenRepository = csrfTokenRepository;
		this.clock = clock;
	}

	public void start(User loggedIn, HttpServletRequest request, HttpServletResponse response) {
		AuthUser user = new AuthUser(loggedIn.getId(), loggedIn.getEmail(), loggedIn.getRole());
		if (request.getSession(false) != null) {
			request.changeSessionId();
		}
		SecurityContext context = this.securityContextHolderStrategy.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null,
				List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name()))));
		this.securityContextHolderStrategy.setContext(context);
		this.securityContextRepository.saveContext(context, request, response);
		this.csrfTokenRepository.saveToken(this.csrfTokenRepository.generateToken(request), request, response);
		request.getSession().setAttribute(LOGIN_AT_ATTRIBUTE, this.clock.millis());
	}

	/** When this session's login happened, or null if unknown. */
	public static Instant loginAt(HttpSession session) {
		Object value = session.getAttribute(LOGIN_AT_ATTRIBUTE);
		return (value instanceof Long millis) ? Instant.ofEpochMilli(millis) : null;
	}

}
