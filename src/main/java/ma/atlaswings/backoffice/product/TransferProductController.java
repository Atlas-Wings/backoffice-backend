package ma.atlaswings.backoffice.product;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.permission.RequiresPermission;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Transfer products (batch 25, design/transfer-product/backend-contract.md). The list, images, slug check, publish
 * (activate / deactivate) and delete are the /api/products calls.
 */
@Tag(name = "Transfer products")
@RestController
@RequestMapping("/api/transfer-products")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class TransferProductController {

	private final TransferProductService transfers;

	public TransferProductController(TransferProductService transfers) {
		this.transfers = transfers;
	}

	@Operation(summary = "What the transfer editor needs", description = "Kinds, directions, formActive, the "
			+ "Transfer settings airports {id, code, name, fee} and areas {id, name}, the car classes {id, name, active, "
			+ "maxPeople, maxBags, imageUrl}, the settings defaults (serviceHours, minNoticeHours, "
			+ "freeCancellationHours, flightRequired, roundTrip, roundTripDiscountPercent, roundingStep, night, "
			+ "extras) and the category tree.")
	@RequiresPermission("products.view")
	@GetMapping("/options")
	public TransferProductService.Options options() {
		return this.transfers.options();
	}

	@Operation(summary = "One transfer product", description = "404 product_not_found, 409 wrong_product_type.")
	@RequiresPermission("products.view")
	@GetMapping("/{id}")
	public TransferProductService.View get(@PathVariable UUID id) {
		return this.transfers.get(id);
	}

	@Operation(summary = "Test a point against the product's zones",
			description = "Body {lat, lng}. {served, zone {id, name, radiusKm, price}}: served false = in no zone; zone "
					+ "null with served true = the product has no zones. 400 invalid_request, 404, 409 wrong_product_type.")
	@RequiresPermission("products.view")
	@PostMapping("/{id}/zone")
	public TransferProductService.ZoneCheck zone(@PathVariable UUID id,
			@RequestBody(required = false) TransferProductService.ZonePoint body) {
		return this.transfers.zone(id, body);
	}

	@Operation(summary = "New transfer product", description = "status DRAFT (default) or PUBLISHED. 400 "
			+ "invalid_product {reasons}; 400 cannot_publish {reasons} (a cover photo is needed, so publish after "
			+ "uploading images).")
	@RequiresPermission("products.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public TransferProductService.View create(@AuthenticationPrincipal AuthUser actor,
			@RequestBody(required = false) TransferProductService.Request body) {
		return this.transfers.create(actor.id(), body);
	}

	@Operation(summary = "Edit a transfer product", description = "The full product; status left out = unchanged. "
			+ "404, 409 wrong_product_type, 400 invalid_product / cannot_publish.")
	@RequiresPermission("products.edit")
	@PutMapping("/{id}")
	public TransferProductService.View update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) TransferProductService.Request body) {
		return this.transfers.update(actor.id(), id, body);
	}

}
