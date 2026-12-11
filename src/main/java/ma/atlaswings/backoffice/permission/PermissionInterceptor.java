package ma.atlaswings.backoffice.permission;

import java.util.Arrays;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.Role;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Checks {@link RequiresPermission} before every endpoint, after the role checks of the security
 * filter. The role in the session is not trusted for keys: the user's current role and keys are
 * read from the database on every request, so a change works on the next click.
 * <p>
 * 403 {@code missing_permission} (a MANAGER without the key) or {@code owner_only}.
 */
public class PermissionInterceptor implements HandlerInterceptor {

	private final PermissionService permissions;

	private final org.springframework.jdbc.core.JdbcTemplate jdbc;

	public PermissionInterceptor(PermissionService permissions, org.springframework.jdbc.core.JdbcTemplate jdbc) {
		this.permissions = permissions;
		this.jdbc = jdbc;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		if (!(handler instanceof HandlerMethod method)) {
			return true;
		}
		RequiresPermission required = method.getMethodAnnotation(RequiresPermission.class);
		if (required == null) {
			required = method.getBeanType().getAnnotation(RequiresPermission.class);
		}
		if (required == null) {
			return true;
		}
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !(authentication.getPrincipal() instanceof AuthUser user)) {
			throw ApiException.unauthorized();
		}
		List<String> role = this.jdbc.queryForList("SELECT role FROM users WHERE id = ? AND enabled",
				String.class, user.id());
		if (role.isEmpty()) {
			throw ApiException.unauthorized();
		}
		Role current = Role.valueOf(role.get(0));
		if (current == Role.OWNER) {
			return true;
		}
		if (required.ownerOnly()) {
			throw new ApiException(HttpStatus.FORBIDDEN, "owner_only", "Only the owner can do this");
		}
		List<String> keys = this.permissions.keysOf(user.id(), current);
		if (Arrays.stream(required.value()).noneMatch(keys::contains)) {
			throw missing(required.value());
		}
		return true;
	}

	static ApiException missing(String... keys) {
		return new ApiException(HttpStatus.FORBIDDEN, "missing_permission",
				"You don't have this permission: " + String.join(" or ", keys));
	}

}
