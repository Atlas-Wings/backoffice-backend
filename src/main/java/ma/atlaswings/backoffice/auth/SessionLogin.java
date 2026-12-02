package ma.atlaswings.backoffice.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.user.User;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.stereotype.Component;

/**
 * Starts a session: new session id (stops session fixation), user saved in the session,
 * new CSRF token.
 * <ul>
 * <li>{@link #start}: fully logged in (authority {@code ROLE_<role>}), login time saved for
 * the 12-hour max age.</li>
 * <li>{@link #startPartial}: password OK but the 2FA step is missing. The only authority is
 * {@link #TWO_FACTOR_PENDING}, so this session can only call the 2FA endpoints. It ends
 * after {@code app.two-factor.pending-timeout}.</li>
 * </ul>
 */
@Component
public class SessionLogin {

	/** The only authority of a half-done (2FA) login. */
	public static final String TWO_FACTOR_PENDING = "TWO_FACTOR_PENDING";

	/** Session attribute: when this session's login happened (epoch milliseconds). */
	public static final String LOGIN_AT_ATTRIBUTE = "backoffice.loginAt";

	/** Session attribute: the {@link TwoFactorStage} name of a half-done login. */
	public static final String STAGE_ATTRIBUTE = "backoffice.twoFactorStage";

	/** Session attribute: when the half-done login started (epoch milliseconds). */
	public static final String PENDING_AT_ATTRIBUTE = "backoffice.twoFactorPendingAt";

	/** Opaque id of this sign-in for the "active sessions" list (never the session id). */
	public static final String PUBLIC_ID_ATTRIBUTE = "backoffice.sessionPublicId";

	/** Browser at sign-in (User-Agent, cut to {@link #MAX_USER_AGENT_LENGTH}). */
	public static final String USER_AGENT_ATTRIBUTE = "backoffice.sessionUserAgent";

	/** Client IP at sign-in (same rule as the action log, see {@link ClientIp}). */
	public static final String IP_ATTRIBUTE = "backoffice.sessionIp";

	static final int MAX_USER_AGENT_LENGTH = 400;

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

	/** Fully logged in. */
	public void start(User loggedIn, HttpServletRequest request, HttpServletResponse response) {
		save(loggedIn, new SimpleGrantedAuthority("ROLE_" + loggedIn.getRole().name()), request, response);
		HttpSession session = request.getSession();
		session.setAttribute(LOGIN_AT_ATTRIBUTE, this.clock.millis());
		session.setAttribute(PUBLIC_ID_ATTRIBUTE, UUID.randomUUID().toString());
		session.setAttribute(USER_AGENT_ATTRIBUTE, userAgent(request));
		session.setAttribute(IP_ATTRIBUTE, ClientIp.of(request).client());
		session.removeAttribute(STAGE_ATTRIBUTE);
		session.removeAttribute(PENDING_AT_ATTRIBUTE);
	}

	/** Password OK, the 2FA step is missing. */
	public void startPartial(User user, TwoFactorStage stage, HttpServletRequest request,
			HttpServletResponse response) {
		save(user, new SimpleGrantedAuthority(TWO_FACTOR_PENDING), request, response);
		HttpSession session = request.getSession();
		session.setAttribute(STAGE_ATTRIBUTE, stage.name());
		session.setAttribute(PENDING_AT_ATTRIBUTE, this.clock.millis());
		session.removeAttribute(LOGIN_AT_ATTRIBUTE);
	}

	private void save(User user, GrantedAuthority authority, HttpServletRequest request,
			HttpServletResponse response) {
		AuthUser principal = new AuthUser(user.getId(), user.getEmail(), user.getRole());
		if (request.getSession(false) != null) {
			request.changeSessionId();
		}
		SecurityContext context = this.securityContextHolderStrategy.createEmptyContext();
		context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of(authority)));
		this.securityContextHolderStrategy.setContext(context);
		this.securityContextRepository.saveContext(context, request, response);
		this.csrfTokenRepository.saveToken(this.csrfTokenRepository.generateToken(request), request, response);
	}

	/** The request's User-Agent, cut to the stored length (null if none). */
	static String userAgent(HttpServletRequest request) {
		String userAgent = request.getHeader("User-Agent");
		return (userAgent != null && userAgent.length() > MAX_USER_AGENT_LENGTH)
				? userAgent.substring(0, MAX_USER_AGENT_LENGTH) : userAgent;
	}

	/** When this session's login happened, or null if unknown. */
	public static Instant loginAt(HttpSession session) {
		return instant(session.getAttribute(LOGIN_AT_ATTRIBUTE));
	}

	/** When the half-done login started, or null if this is not one. */
	public static Instant pendingAt(HttpSession session) {
		return instant(session.getAttribute(PENDING_AT_ATTRIBUTE));
	}

	/** The stage of a half-done login, or null. */
	public static TwoFactorStage stage(HttpServletRequest request) {
		HttpSession session = request.getSession(false);
		Object value = (session != null) ? session.getAttribute(STAGE_ATTRIBUTE) : null;
		return (value instanceof String name) ? TwoFactorStage.valueOf(name) : null;
	}

	private static Instant instant(Object value) {
		return (value instanceof Long millis) ? Instant.ofEpochMilli(millis) : null;
	}

}
