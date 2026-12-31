package ma.atlaswings.backoffice.config;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;

import ma.atlaswings.backoffice.auth.SessionLogin;
import ma.atlaswings.backoffice.auth.SessionMaxAgeFilter;
import ma.atlaswings.backoffice.auth.TwoFactorStage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Deny by default. Public: ping, health, CSRF token, login, logout, forgot and reset
 * password, invite check and accept. FLEET users only reach {@code /api/auth/**},
 * {@code /api/me}, {@code /api/me/**} and {@code /api/fleet/**}. The Workspace ({@code /api/users},
 * {@code /api/audit}) and Configuration ({@code /api/config}) are OWNER only; the rest of
 * {@code /api} is for OWNER and MANAGER (finer rules with {@code @PreAuthorize} and in the
 * services). The API docs
 * (Swagger) are public only when springdoc is on and the prod profile is not active.
 * <p>
 * Sessions are server-side (Spring Session JDBC, SESSION cookie): 12 hours idle, 12 hours
 * max since login. CSRF is on for every POST/PUT/PATCH/DELETE: the client reads the XSRF-TOKEN
 * cookie and sends it back in the X-XSRF-TOKEN header.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfig {

	private static final String ARGON2 = "argon2@SpringSecurity_v5_8";

	private static final String[] API_DOCS_PATHS = { "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html",
			"/swagger-ui/**" };

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, Environment environment,
			CsrfTokenRepository csrfTokenRepository, SecurityContextRepository securityContextRepository,
			AppProperties properties, Clock clock,
			@Value("${springdoc.api-docs.enabled:true}") boolean apiDocsEnabled,
			@Value("${springdoc.swagger-ui.enabled:true}") boolean swaggerUiEnabled,
			@Value("${app.public-form.allowed-origins}") List<String> publicOrigins,
			@Value("${app.catalog.allowed-origins:}") List<String> catalogOrigins) throws Exception {
		// Belt and braces: even if someone turns springdoc on by mistake, prod never opens these paths.
		boolean openApiDocs = (apiDocsEnabled || swaggerUiEnabled) && !environment.acceptsProfiles(Profiles.of("prod"));
		http.authorizeHttpRequests((requests) -> {
			requests.dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.FORWARD)
				.permitAll()
				.requestMatchers("/error")
				.permitAll()
				.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness",
						"/actuator/health/readiness", "/api/ping", "/api/auth/csrf", "/api/auth/invitation")
				.permitAll()
				.requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/logout", "/api/auth/forgot-password",
						"/api/auth/reset-password", "/api/auth/accept-invite")
				.permitAll()
				// The public booking form: a brand's logo, the form, the open days (read only, no personal
				// data) and sending a request (PublicFormController: limited per IP).
				.requestMatchers(HttpMethod.GET, "/api/public/brands/*/logo", "/api/public/form",
						"/api/public/availability", "/api/public/products/*/image", "/api/public/favicon",
						"/api/public/workspace", "/api/public/legal", "/api/public/legal/*",
						"/api/public/vehicle-classes/*/images/*", "/api/public/transfer/settings", "/api/public/transfer/products/*", "/api/public/transfer/holds/*",
						"/api/public/catalog", "/api/public/catalog/transfers", "/api/public/catalog/products/*",
						"/api/public/catalog/images/*",
						"/api/public/payments/status", "/api/public/keys", "/api/public/holds/*")
				.permitAll()
				// The public transfer form (TransferPublicController: limited per IP).
				.requestMatchers(HttpMethod.POST, "/api/public/requests", "/api/public/transfer/quote",
						"/api/public/transfer/route",
						"/api/public/transfer/requests", "/api/public/transfer/products/*/zone", "/api/public/transfer/holds",
						"/api/public/visits",
						"/api/public/transfer/holds/*/release", "/api/public/payments/cancel",
						"/api/public/payments/stripe/webhook", "/api/public/holds", "/api/public/holds/*/release",
						"/api/public/promo/check", "/api/public/leads", "/api/public/my-booking")
				.permitAll()
				// Batch 21: the form's unfinished booking (step 3 updates).
				.requestMatchers(HttpMethod.PUT, "/api/public/leads/*")
				.permitAll();
			if (openApiDocs) {
				requests.requestMatchers(HttpMethod.GET, API_DOCS_PATHS).permitAll();
			}
			// Half-done login (password OK, 2FA step missing): only the 2FA endpoints.
			requests.requestMatchers(HttpMethod.POST, "/api/auth/2fa/verify")
				.hasAuthority(SessionLogin.TWO_FACTOR_PENDING)
				.requestMatchers(HttpMethod.POST, "/api/auth/2fa/setup", "/api/auth/2fa/confirm")
				.hasAnyAuthority(SessionLogin.TWO_FACTOR_PENDING, "ROLE_OWNER", "ROLE_MANAGER", "ROLE_FLEET");
			// The Workspace (Users, Action log) and Configuration (Module 2): Fleet gets 403. Their own data
			// stays under /api/me and /api/auth. Since the permissions module, MANAGERs reach these too, with their keys (PermissionInterceptor);
			// owner-only endpoints say so with @RequiresPermission(ownerOnly = true).
			requests.requestMatchers("/api/users", "/api/users/**", "/api/audit", "/api/audit/**", "/api/config/**",
					"/api/permissions/**")
				.hasAnyRole("OWNER", "MANAGER");
			// Every role (FLEET included): its own auth calls, profile and trips. Everything else under
			// /api is for OWNER and MANAGER only (finer rules: @PreAuthorize and the services).
			requests.requestMatchers("/api/auth/**", "/api/me", "/api/me/**", "/api/fleet/**")
				.hasAnyRole("OWNER", "MANAGER", "FLEET")
				.requestMatchers("/api/**")
				.hasAnyRole("OWNER", "MANAGER")
				.anyRequest()
				.denyAll();
		});
		http.addFilterBefore(new SessionMaxAgeFilter(properties.auth().sessionMaxAge(),
				properties.twoFactor().pendingTimeout(), clock),
				SecurityContextHolderFilter.class);
		// The public form sends no cookies (credentials: omit), so there is nothing for CSRF to protect.
		http.csrf((csrf) -> csrf.spa().csrfTokenRepository(csrfTokenRepository)
			.ignoringRequestMatchers("/api/public/**"));
		http.cors((cors) -> cors.configurationSource(publicCors(publicOrigins, properties.baseUrl(), catalogOrigins)));
		http.securityContext((context) -> context.securityContextRepository(securityContextRepository));
		http.requestCache((cache) -> cache.requestCache(new NullRequestCache()));
		// Login and logout are our own JSON endpoints (AuthController).
		http.formLogin((form) -> form.disable());
		http.httpBasic((basic) -> basic.disable());
		http.logout((logout) -> logout.disable());
		http.exceptionHandling((exceptions) -> exceptions
			.authenticationEntryPoint((request, response, ex) -> writeError(response,
					HttpServletResponse.SC_UNAUTHORIZED, "unauthorized", "Please log in"))
			.accessDeniedHandler((request, response, ex) -> {
				if (ex instanceof CsrfException) {
					writeError(response, HttpServletResponse.SC_FORBIDDEN, "csrf_invalid",
							"Missing or invalid CSRF token");
				}
				else if (isTwoFactorPending()) {
					// status: which step is missing, so the frontend can send the user to the right page.
					TwoFactorStage stage = SessionLogin.stage(request);
					writeError(response, HttpServletResponse.SC_FORBIDDEN, "two_factor_pending",
							"Finish the two-factor step first", (stage != null) ? stage.status() : null);
				}
				else {
					writeError(response, HttpServletResponse.SC_FORBIDDEN, "forbidden", "You cannot do this");
				}
			}));
		return http.build();
	}

	/**
	 * CORS only for /api/public/** (the booking form): its sites, GET and POST, no cookies. The
	 * form normally calls through a same-site rewrite (no CORS needed); this is for direct calls
	 * (local dev). Every other path keeps no CORS (the back office is same-site).
	 */
	/**
	 * CORS for /api/public/** only: the form sites (app.public-form.allowed-origins, patterns like
	 * http://localhost:[*] allowed) and always the back office itself (app.base-url): its "Try a price" calls the
	 * public transfer quote through its own /api proxy, so the Origin is the back office.
	 */
	static CorsConfigurationSource publicCors(List<String> origins, String backOfficeUrl) {
		return publicCors(origins, backOfficeUrl, List.of());
	}

	/**
	 * The forms' origins on /api/public/**; the brand websites (app.catalog.allowed-origins) too on the catalog GETs.
	 */
	static CorsConfigurationSource publicCors(List<String> origins, String backOfficeUrl, List<String> catalogOrigins) {
		List<String> allowed = new java.util.ArrayList<>(
				origins.stream().map(String::strip).filter((o) -> !o.isEmpty()).toList());
		String backOffice = origin(backOfficeUrl);
		if (backOffice != null && !allowed.contains(backOffice)) {
			allowed.add(backOffice);
		}
		CorsConfiguration config = new CorsConfiguration();
		config.setAllowedOriginPatterns(allowed);
		config.setAllowedMethods(List.of("GET", "POST", "PUT"));
		config.setAllowedHeaders(List.of("Content-Type", "Accept", "Idempotency-Key"));
		config.setExposedHeaders(List.of("Retry-After"));
		config.setAllowCredentials(false);
		config.setMaxAge(Duration.ofHours(1));
		UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
		// Website catalog (design/website-catalog/contract.md): GET only, the forms' origins + the brand sites.
		List<String> sites = new java.util.ArrayList<>(allowed);
		(catalogOrigins != null ? catalogOrigins : List.<String>of()).stream().map(String::strip)
			.filter((o) -> !o.isEmpty() && !sites.contains(o)).forEach(sites::add);
		CorsConfiguration catalog = new CorsConfiguration();
		catalog.setAllowedOriginPatterns(sites);
		catalog.setAllowedMethods(List.of("GET"));
		catalog.setAllowedHeaders(List.of("Accept", "If-None-Match"));
		catalog.setExposedHeaders(List.of("ETag", "Retry-After"));
		catalog.setAllowCredentials(false);
		catalog.setMaxAge(Duration.ofHours(1));
		// Brand website visits (channels/visits-contract.md): the same sites, POST only.
		CorsConfiguration visits = new CorsConfiguration();
		visits.setAllowedOriginPatterns(sites);
		visits.setAllowedMethods(List.of("POST"));
		visits.setAllowedHeaders(List.of("Content-Type"));
		visits.setAllowCredentials(false);
		visits.setMaxAge(Duration.ofHours(1));
		source.registerCorsConfiguration("/api/public/visits", visits);
		// "My booking" on the brand websites (owner, 2026-12-30, design/my-booking/API.md): the same sites, POST only.
		CorsConfiguration myBooking = new CorsConfiguration();
		myBooking.setAllowedOriginPatterns(sites);
		myBooking.setAllowedMethods(List.of("POST"));
		myBooking.setAllowedHeaders(List.of("Content-Type", "Accept"));
		myBooking.setExposedHeaders(List.of("Retry-After"));
		myBooking.setAllowCredentials(false);
		myBooking.setMaxAge(Duration.ofHours(1));
		source.registerCorsConfiguration("/api/public/my-booking", myBooking);
		source.registerCorsConfiguration("/api/public/catalog", catalog);
		source.registerCorsConfiguration("/api/public/catalog/**", catalog);
		source.registerCorsConfiguration("/api/public/**", config);
		return source;
	}

	/** scheme://host[:port] of a URL (no path), or null. */
	static String origin(String url) {
		if (url == null || url.isBlank()) {
			return null;
		}
		try {
			java.net.URI uri = java.net.URI.create(url.strip());
			if (uri.getScheme() == null || uri.getHost() == null) {
				return null;
			}
			return uri.getScheme() + "://" + uri.getHost() + ((uri.getPort() != -1) ? ":" + uri.getPort() : "");
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}

	/** XSRF-TOKEN cookie: readable by JavaScript, SameSite=Lax, path /, Secure in prod. */
	@Bean
	CsrfTokenRepository csrfTokenRepository(@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
		CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
		repository.setCookiePath("/");
		repository.setCookieCustomizer((cookie) -> cookie.secure(secure).sameSite("Lax"));
		return repository;
	}

	/**
	 * SESSION cookie: HttpOnly, SameSite=Lax, path /, Secure in prod. Set here on purpose,
	 * so these flags can never be missing.
	 */
	@Bean
	CookieSerializer cookieSerializer(@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
		DefaultCookieSerializer serializer = new DefaultCookieSerializer();
		serializer.setCookieName("SESSION");
		serializer.setCookiePath("/");
		serializer.setUseHttpOnlyCookie(true);
		serializer.setSameSite("Lax");
		serializer.setUseSecureCookie(secure);
		return serializer;
	}

	@Bean
	SecurityContextRepository securityContextRepository() {
		return new HttpSessionSecurityContextRepository();
	}

	/**
	 * Argon2id for new passwords (same as Spine). No 72-byte limit like BCrypt, so all 128
	 * characters count. BCrypt hashes are still accepted, should we ever import some.
	 */
	@Bean
	PasswordEncoder passwordEncoder() {
		return new DelegatingPasswordEncoder(ARGON2, Map.of(ARGON2,
				Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8(), "bcrypt", new BCryptPasswordEncoder()));
	}

	/** Users are in our own table (AuthService). This stops Spring Boot from making a default user. */
	@Bean
	UserDetailsService userDetailsService() {
		return new InMemoryUserDetailsManager();
	}

	private static boolean isTwoFactorPending() {
		org.springframework.security.core.Authentication authentication = org.springframework.security.core.context.SecurityContextHolder
			.getContext()
			.getAuthentication();
		return authentication != null && authentication.getAuthorities()
			.stream()
			.anyMatch((authority) -> SessionLogin.TWO_FACTOR_PENDING.equals(authority.getAuthority()));
	}

	private static void writeError(HttpServletResponse response, int status, String code, String message)
			throws IOException {
		writeError(response, status, code, message, null);
	}

	/** @param stepStatus optional "status" field (a fixed value: 2fa_required or 2fa_setup_required) */
	private static void writeError(HttpServletResponse response, int status, String code, String message,
			String stepStatus) throws IOException {
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		// code and message are fixed strings without quotes, so no JSON escaping is needed.
		response.getWriter()
			.write("{\"error\":\"" + code + "\",\"message\":\"" + message + "\""
					+ ((stepStatus != null) ? ",\"status\":\"" + stepStatus + "\"" : "") + "}");
	}

}
