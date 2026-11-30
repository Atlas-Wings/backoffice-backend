package ma.atlaswings.backoffice.user;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

import ma.atlaswings.backoffice.auth.AuthController;
import ma.atlaswings.backoffice.auth.AuthUser;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The logged-in user's own profile. Every role, FLEET included. */
@Tag(name = "Me", description = "The logged-in user's own profile (every role).")
@RestController
public class MeController {

	private final AuthController auth;

	public MeController(AuthController auth) {
		this.auth = auth;
	}

	@Operation(summary = "My profile", description = "Same answer as GET /api/auth/me.")
	@GetMapping("/api/me")
	public AuthController.MeResponse me(@AuthenticationPrincipal AuthUser principal, HttpServletRequest request) {
		return this.auth.me(principal, request);
	}

}
