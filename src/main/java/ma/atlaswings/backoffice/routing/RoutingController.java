package ma.atlaswings.backoffice.routing;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.product.ProductRequest;
import ma.atlaswings.backoffice.routing.RouteClient.Point;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The road line while an itinerary is edited (design/option-itinerary). */
@Tag(name = "Products")
@RestController
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class RoutingController {

	private final RoutingService routing;

	public RoutingController(RoutingService routing) {
		this.routing = routing;
	}

	@Operation(summary = "Preview a road route",
			description = "{points: [{lat, lng}, ...]} (2 to 25) → {geometry, distanceKm, durationMinutes, source}. "
					+ "Cached by points. OSRM down → source straight. 400 invalid_points.")
	@RequiresPermission({ "products.create", "products.edit" })
	@PostMapping("/api/routing/preview")
	public ProductRequest.ItineraryRoute preview(@RequestBody(required = false) PreviewRequest body) {
		return this.routing.preview((body != null) ? body.points() : null);
	}

	public record PreviewRequest(List<Point> points) {
	}

}
