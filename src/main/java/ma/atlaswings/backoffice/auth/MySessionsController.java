package ma.atlaswings.backoffice.auth;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import ma.atlaswings.backoffice.common.ApiError;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The logged-in user's own signed-in sessions (every role). */
@Tag(name = "Me", description = "The logged-in user's own profile (every role).")
@RestController
public class MySessionsController {

	private final MySessions sessions;

	public MySessionsController(MySessions sessions) {
		this.sessions = sessions;
	}

	@Operation(summary = "My signed-in sessions",
			description = "Current session first, then the most recently used. Browser and IP are the ones at "
					+ "sign-in (unknown for sessions signed in before this feature).")
	@GetMapping("/api/me/sessions")
	public List<MySessions.MySession> list(@AuthenticationPrincipal AuthUser principal, HttpServletRequest request) {
		return this.sessions.list(principal.id(), currentSessionId(request));
	}

	@Operation(summary = "Sign out one of my other sessions",
			description = "Not the current one (use POST /api/auth/logout). Logged as SESSION_REVOKED.")
	@ApiResponse(responseCode = "204", description = "Signed out")
	@ApiResponse(responseCode = "404", description = "session_not_found",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@ApiResponse(responseCode = "409", description = "current_session",
			content = @Content(schema = @Schema(implementation = ApiError.class)))
	@DeleteMapping("/api/me/sessions/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void revoke(@AuthenticationPrincipal AuthUser principal, @PathVariable String id,
			HttpServletRequest request) {
		this.sessions.revoke(principal.id(), id, currentSessionId(request));
	}

	@Operation(summary = "Sign out all my other sessions",
			description = "Every session except this one, in one call. Logged once as LOGOUT_OTHERS with the count. "
					+ "To end this session too, use POST /api/auth/logout-all.")
	@ApiResponse(responseCode = "200", description = "Signed out; signedOut = how many (0 is fine)")
	@PostMapping("/api/me/sessions/sign-out-others")
	public SignedOut revokeOthers(@AuthenticationPrincipal AuthUser principal, HttpServletRequest request) {
		return new SignedOut(this.sessions.revokeOthers(principal.id(), currentSessionId(request)));
	}

	/** @param signedOut how many other sessions were signed out */
	public record SignedOut(int signedOut) {
	}

	private static String currentSessionId(HttpServletRequest request) {
		HttpSession session = request.getSession(false);
		return (session != null) ? session.getId() : null;
	}

}
