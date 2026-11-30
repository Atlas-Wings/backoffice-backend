package ma.atlaswings.backoffice.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Baseline security (setup only). Health checks and GET /api/ping are public. The API docs
 * (Swagger) are public only when springdoc is on and the prod profile is not active.
 * Everything else is denied. Real login, roles and 2FA come with Module 1.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	private static final String[] API_DOCS_PATHS = { "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html",
			"/swagger-ui/**" };

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, Environment environment,
			@Value("${springdoc.api-docs.enabled:true}") boolean apiDocsEnabled,
			@Value("${springdoc.swagger-ui.enabled:true}") boolean swaggerUiEnabled) throws Exception {
		// Belt and braces: even if someone turns springdoc on by mistake, prod never opens these paths.
		boolean openApiDocs = (apiDocsEnabled || swaggerUiEnabled) && !environment.acceptsProfiles(Profiles.of("prod"));
		http.authorizeHttpRequests((requests) -> {
			requests
				.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
						"/actuator/health/readiness", "/api/ping")
				.permitAll()
				.requestMatchers("/error")
				.permitAll();
			if (openApiDocs) {
				requests.requestMatchers(HttpMethod.GET, API_DOCS_PATHS).permitAll();
			}
			requests.anyRequest().denyAll();
		})
			.sessionManagement((session) -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(Customizer.withDefaults())
			.httpBasic((basic) -> basic.disable())
			.formLogin((form) -> form.disable())
			.logout((logout) -> logout.disable());
		return http.build();
	}

	/** No users yet (Module 1). This stops Spring Boot from making a default user and password. */
	@Bean
	UserDetailsService userDetailsService() {
		return new InMemoryUserDetailsManager();
	}

}
