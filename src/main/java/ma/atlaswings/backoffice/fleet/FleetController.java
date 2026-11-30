package ma.atlaswings.backoffice.fleet;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What FLEET users (drivers, cars) can call. Placeholder until the Bookings module. */
@Tag(name = "Fleet", description = "For FLEET users (drivers, cars). Placeholder until the Bookings module.")
@RestController
public class FleetController {

	@Operation(summary = "My trips", description = "Only the caller's own trips. Empty for now.")
	@GetMapping("/api/fleet/trips")
	public List<Object> myTrips(@AuthenticationPrincipal AuthUser caller) {
		return List.of();
	}

}
