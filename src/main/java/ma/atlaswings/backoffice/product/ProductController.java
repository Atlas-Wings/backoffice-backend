package ma.atlaswings.backoffice.product;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.common.PageResponse;
import ma.atlaswings.backoffice.product.ProductResponse.ImageResponse;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "Products", description = "Module 3. OWNER and MANAGER (PRD-01); FLEET gets 403. Every change is in "
		+ "the action log, category PRODUCTS (PRD-02). Money: EUR.")
@RestController
@RequestMapping("/api/products")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class ProductController {

	private final ProductService products;

	private final ProductImageService images;

	private final ProductCalendarService calendar;

	private final TransferProductService transfers;

	public ProductController(ProductService products, ProductImageService images, ProductCalendarService calendar,
			TransferProductService transfers) {
		this.products = products;
		this.images = images;
		this.calendar = calendar;
		this.transfers = transfers;
	}

	@Operation(summary = "What the edit page needs", description = "The category tree (visible: active and every "
			+ "category above it active), the people types and trust signals a product can turn on, the free "
			+ "cancellation choices, and the Form settings rule infantsCountTowardMax.")
	@RequiresPermission("products.view")
	@GetMapping("/options")
	public ProductService.Options options() {
		return this.products.options();
	}

	@Operation(summary = "The products list", description = "search: part of the name. categoryId: that category "
			+ "and all its sub-categories. sort: name (default), -name, updatedAt, -updatedAt, priceFrom, "
			+ "-priceFrom. size 1-100. Each row has requestsPerMonth (12 numbers, Jan..Dec of year, default "
			+ "this year; zeros until Module 4). labelIds and destinationId (repeatable): any of them. Rows have "
			+ "labels and destinations. type: DAY_TRIP or TRANSFER (left out = both); rows have type.")
	@RequiresPermission("products.view")
	@GetMapping
	public PageResponse<ProductResponse.Row> list(@RequestParam(required = false) String search,
			@RequestParam(required = false) UUID categoryId, @RequestParam(required = false) Boolean active,
			@RequestParam(required = false) java.util.List<UUID> labelIds,
			@RequestParam(required = false) java.util.List<UUID> destinationId,
			@RequestParam(required = false) String type,
			@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
			@RequestParam(required = false) String sort, @RequestParam(required = false) Integer year) {
		return this.products.list(search, categoryId, active, (labelIds != null) ? labelIds : java.util.List.of(),
				(destinationId != null) ? destinationId : java.util.List.of(), type, page, size, sort, year);
	}

	@Operation(summary = "Is this website slug free?",
			description = "slug: any text (it is cleaned first). excludeId: the product being edited. "
					+ "{available, normalized, reason: invalid | reserved | taken | null}. Saves nothing.")
	@RequiresPermission({ "products.create", "products.edit" })
	@GetMapping("/slug-available")
	public ProductService.SlugCheck slugAvailable(@RequestParam(required = false) String slug,
			@RequestParam(required = false) UUID excludeId) {
		return this.products.slugAvailable(slug, excludeId);
	}

	@Operation(summary = "One product")
	@RequiresPermission("products.view")
	@GetMapping("/{id}")
	public ProductResponse get(@PathVariable UUID id) {
		return this.products.get(id);
	}

	@Operation(summary = "New product", description = "400 invalid_product with one reason per problem, each "
			+ "starting with the field (\"capacity.maxPeople: at least minPeople\"). Upload images after.")
	@RequiresPermission("products.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public ProductResponse create(@AuthenticationPrincipal AuthUser actor, @RequestBody ProductRequest body) {
		return this.products.create(actor.id(), body);
	}

	@Operation(summary = "Edit a product", description = "The full product (a list left out = empty; active "
			+ "left out = unchanged). 404 product_not_found, 400 invalid_product.")
	@RequiresPermission("products.edit")
	@PutMapping("/{id}")
	public ProductResponse update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody tools.jackson.databind.JsonNode body) {
		// Raw JSON: an option leaving out ribbonColor / ribbonFont / ribbonTextColor keeps them (an old hub tab).
		return this.products.update(actor.id(), id, body);
	}

	@Operation(summary = "Turn a product on", description = "A transfer (batch 25): Publish, after the publish "
			+ "checks (400 cannot_publish); returns the transfer product.")
	@RequiresPermission("products.toggle")
	@PostMapping("/{id}/activate")
	public Object activate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		if (ProductService.TRANSFER.equals(this.products.typeOf(id))) {
			return this.transfers.setPublished(actor.id(), id, true);
		}
		return this.products.setActive(actor.id(), id, true);
	}

	@Operation(summary = "Turn a product off", description = "Hidden from the booking forms; its requests stay. A "
			+ "transfer goes back to Draft; returns the transfer product.")
	@RequiresPermission("products.toggle")
	@PostMapping("/{id}/deactivate")
	public Object deactivate(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		if (ProductService.TRANSFER.equals(this.products.typeOf(id))) {
			return this.transfers.setPublished(actor.id(), id, false);
		}
		return this.products.setActive(actor.id(), id, false);
	}

	@Operation(summary = "Delete a product", description = "Only with no requests (PRD-09): otherwise 409 "
			+ "product_has_requests (turn it off instead).")
	@RequiresPermission("products.delete")
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void delete(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		this.products.delete(actor.id(), id);
	}

	@Operation(summary = "The calendar of one option", description = "optionId: left out = the first option. "
			+ "from, to: YYYY-MM-DD, both included, at most 366 days. Without them: month YYYY-MM (left out: this "
			+ "month, Casablanca). Per day: active, seatsLimit (day override or the option's), seatsTaken and "
			+ "bookings of this option, full, past, basePrice (the option's Adult price), price (with the day's "
			+ "price change), custom, override. 400 invalid_range.")
	@RequiresPermission("products.view")
	@GetMapping("/{id}/calendar")
	public ProductCalendarService.Calendar calendar(@PathVariable UUID id,
			@RequestParam(required = false) UUID optionId, @RequestParam(required = false) String from,
			@RequestParam(required = false) String to, @RequestParam(required = false) String month) {
		return this.calendar.calendar(id, optionId, from, to, month);
	}

	@Operation(summary = "Change some days", description = "Body: dates (1-366, today or later) and at least one "
			+ "of price {direction raise|lower, type percent|amount, value}, active, seatsLimit (1-10000). Left "
			+ "out = no change. optionIds: the options (left out = every option). Returns the days of the first one. Action log PRODUCT_DAYS_CHANGED (OPERATIONS). 400 "
			+ "invalid_day_change.")
	@RequiresPermission("products.edit")
	@PutMapping("/{id}/calendar/days")
	public ProductCalendarService.Days changeDays(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) ProductCalendarService.DaysChange body) {
		return this.calendar.change(actor.id(), id, body);
	}

	@Operation(summary = "Reset some days to the product settings", description = "Body: dates (1-366, today or "
			+ "later), optionIds (left out = every option). Returns the days of the first one. Action log PRODUCT_DAYS_RESET (OPERATIONS). 400 invalid_day_change.")
	@RequiresPermission("products.edit")
	@DeleteMapping("/{id}/calendar/days")
	public ProductCalendarService.Days resetDays(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) ProductCalendarService.DaysReset body) {
		return this.calendar.reset(actor.id(), id, body);
	}

	@Operation(summary = "Make an option's road route again (Retry)",
			description = "Asks the router again (no cache) for the option's itinerary stops; a straight-line "
					+ "route when it still fails. Returns {stops, route}. 404 product_not_found / option_not_found.")
	@RequiresPermission("products.edit")
	@PostMapping("/{id}/options/{optionId}/itinerary/route")
	public ProductRequest.OptionItinerary recomputeRoute(@AuthenticationPrincipal AuthUser actor,
			@PathVariable UUID id, @PathVariable UUID optionId) {
		return this.products.recomputeRoute(actor.id(), id, optionId);
	}

	@Operation(summary = "Add an image (last)", description = "Multipart part \"file\": JPG, PNG or WebP, 5 MB at "
			+ "most, 20 per product. 400 invalid_image, 413 file_too_large, 409 too_many_images.")
	@RequiresPermission({ "products.create", "products.edit" })
	@PostMapping(path = "/{id}/images", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@ResponseStatus(HttpStatus.CREATED)
	public ImageResponse addImage(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestParam("file") MultipartFile file) throws IOException {
		if (file.getSize() > ProductImageService.MAX_BYTES) {
			throw ProductImageService.tooLarge();
		}
		return this.images.add(actor.id(), id, file.getBytes());
	}

	@Operation(summary = "One image (the bytes)")
	@RequiresPermission("products.view")
	@GetMapping("/{id}/images/{imageId}")
	public ResponseEntity<byte[]> image(@PathVariable UUID id, @PathVariable UUID imageId) {
		ProductImageService.Image image = this.images.read(id, imageId);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(image.contentType()))
			// The id never points to other bytes: safe to keep.
			.cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate().immutable())
			.header("X-Content-Type-Options", "nosniff")
			.header("Content-Security-Policy", "sandbox")
			.body(image.bytes());
	}

	@Operation(summary = "New image order", description = "Body: {\"ids\": [every image id]}; the first one is "
			+ "the main image. 400 invalid_order.")
	@RequiresPermission({ "products.create", "products.edit" })
	@PutMapping("/{id}/images/order")
	public List<ImageResponse> reorderImages(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody OrderRequest body) {
		return this.images.reorder(actor.id(), id, (body != null) ? body.ids() : null);
	}

	@Operation(summary = "Remove an image", description = "404 image_not_found.")
	@RequiresPermission({ "products.create", "products.edit" })
	@DeleteMapping("/{id}/images/{imageId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void removeImage(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@PathVariable UUID imageId) {
		this.images.remove(actor.id(), id, imageId);
	}

	public record OrderRequest(List<UUID> ids) {
	}

}
