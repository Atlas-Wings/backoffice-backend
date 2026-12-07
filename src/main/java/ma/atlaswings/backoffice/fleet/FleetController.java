package ma.atlaswings.backoffice.fleet;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.booking.BookingResponse.Trip;
import ma.atlaswings.backoffice.booking.BookingService;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What FLEET users (drivers, cars) can call: their own trips, read only (BKG-02, 25). */
@Tag(name = "Fleet", description = "For FLEET users (drivers, cars): only their own trips, read only.")
@RestController
public class FleetController {

	private final BookingService bookings;

	public FleetController(BookingService bookings) {
		this.bookings = bookings;
	}

	@Operation(summary = "My trips", description = "when: next (default; from today, soonest first) or past "
			+ "(newest first, 100 at most). Only the caller's own trips.")
	@GetMapping("/api/fleet/trips")
	public List<Trip> myTrips(@AuthenticationPrincipal AuthUser caller,
			@RequestParam(required = false) String when) {
		return this.bookings.trips(caller.id(), when);
	}

	@Operation(summary = "One of my trips", description = "403 not_your_trip when it is not assigned to the caller.")
	@GetMapping("/api/fleet/trips/{id}")
	public Trip myTrip(@AuthenticationPrincipal AuthUser caller, @PathVariable UUID id) {
		return this.bookings.trip(caller.id(), id);
	}

}
