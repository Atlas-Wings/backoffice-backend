package ma.atlaswings.backoffice.permission;

import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Runs the permission checks on every API call. */
@Configuration(proxyBeanMethods = false)
public class PermissionWebConfig implements WebMvcConfigurer {

	private final PermissionService permissions;

	private final JdbcTemplate jdbc;

	public PermissionWebConfig(PermissionService permissions, JdbcTemplate jdbc) {
		this.permissions = permissions;
		this.jdbc = jdbc;
	}

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(new PermissionInterceptor(this.permissions, this.jdbc)).addPathPatterns("/api/**");
	}

}
