package ma.atlaswings.backoffice.transfer;

import java.time.Clock;
import java.time.Duration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.auth.AttemptLimiter;
import ma.atlaswings.backoffice.product.TransferProductService;
import ma.atlaswings.backoffice.publicform.PublicFormException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public transfer form API (transfer.atlaswings.ma), no login (design/transfer-form/api-contract.md b, c, d).
 * Limits per IP (in memory): 120 reads (settings and quotes) per 10 minutes, 10 requests per hour.
 */
@Tag(name = "Public")
@RestController
@RequestMapping("/api/public/transfer")
public class TransferPublicController {

	static final int READS = 120;

	static final int SENDS = 10;

	private final TransferService service;

	private final AttemptLimiter reads;

	private final AttemptLimiter sends;

	/** Holds: as the booking form (60 per 10 minutes). */
	private final AttemptLimiter holdLimit;

	private final TransferProductService products;

	public TransferPublicController(TransferService service, TransferProductService products, Clock clock) {
		this.service = service;
		this.products = products;
		this.reads = new AttemptLimiter(READS, Duration.ofMinutes(10), clock);
		this.sends = new AttemptLimiter(SENDS, Duration.ofHours(1), clock);
		this.holdLimit = new AttemptLimiter(60, Duration.ofMinutes(10), clock);
	}

	@Operation(summary = "What the transfer form needs",
			description = "brand = the brand's public id. 410 transfer_form_off {offMessage}; the brand errors of the "
					+ "booking form; 429 too_many_requests.")
	@GetMapping("/settings")
	public TransferResponse.Settings settings(@RequestParam(required = false) String brand, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.publicSettings(brand);
	}

	@Operation(summary = "Price a transfer for every car", description = "Saves nothing. 400 invalid_request {reasons}.")
	@PostMapping("/quote")
	public TransferResponse.Quote quote(@RequestParam(required = false) String brand,
			@RequestBody(required = false) TransferRequest body, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.quote(brand, body);
	}

	@Operation(summary = "The road between A and B (no price)",
			description = "Owner, 2026-12-31 (real roads): {type, from, to} (the quote's shapes) → {geometry, km, minutes, "
					+ "source}; geometry = an encoded polyline (precision 5), null when source = estimate. No date, time "
					+ "or car needed. 400 invalid_request {reasons}, 410 transfer_form_off, 429 too_many_requests.")
	@PostMapping("/route")
	public TransferResponse.Road road(@RequestParam(required = false) String brand,
			@RequestBody(required = false) TransferRequest body, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.road(brand, body);
	}

	@Operation(summary = "Send a transfer request (NEW bookings, one per leg)",
			description = "201 {reference, returnReference}. The price is calculated again by the server. 400 "
					+ "invalid_request {reasons}, 410 transfer_form_off, 429 too_many_requests.")
	@PostMapping("/requests")
	public ResponseEntity<TransferResponse.Created> send(@RequestParam(required = false) String brand,
			@RequestBody(required = false) TransferRequest body, HttpServletRequest request) {
		limit(this.sends, request);
		return ResponseEntity.status(HttpStatus.CREATED).body(this.service.request(brand, body));
	}

	@Operation(summary = "Hold a quote (design/transfer-hold-pay)",
			description = "The quote body + vehicleClassId (+ replaceToken) → 201 {token, expiresAt, serverNow, "
					+ "holdMinutes, price}: the price is kept for holdMinutes. 400 invalid_request {reasons}, 409 "
					+ "promo_invalid, 410 transfer_form_off, 429 too_many_holds / too_many_requests.")
	@PostMapping("/holds")
	public ResponseEntity<TransferResponse.HoldCreated> hold(@RequestParam(required = false) String brand,
			@RequestBody(required = false) TransferRequest body, HttpServletRequest request) {
		limit(this.holdLimit, request);
		return ResponseEntity.status(HttpStatus.CREATED)
			.body(this.service.hold(brand, body, ma.atlaswings.backoffice.publicform.PublicFormController.visitorOf(request)));
	}

	@Operation(summary = "A transfer hold's status", description = "{status ACTIVE | RELEASED | EXPIRED | CONVERTED, "
			+ "expiresAt, serverNow}. 404 hold_not_found.")
	@GetMapping("/holds/{token}")
	public TransferResponse.HoldStatus holdStatus(@PathVariable String token, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.holdStatus(token);
	}

	@Operation(summary = "Release a transfer hold", description = "POST (sendBeacon). 204, also for an unknown or "
			+ "ended hold.")
	@PostMapping("/holds/{token}/release")
	public ResponseEntity<Void> releaseHold(@PathVariable String token, HttpServletRequest request) {
		limit(this.reads, request);
		this.service.releaseHold(token);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "A published transfer product for the form",
			description = "name, kind, type (the form type), shortDescription, route ids, zones, fixedPrice (GOLF), cars "
					+ "{vehicleClassId, name, imageUrl, capacity, maxBags, oneWay, roundTrip}, roundTripOn, roundTripOnly, "
					+ "nightExtraOn, rules (resolved). 404 product_not_found, 410 transfer_form_off, 429.")
	@GetMapping("/products/{slug}")
	public TransferResponse.Product product(@PathVariable String slug, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.publicProduct(slug);
	}

	@Operation(summary = "Which zone of a published transfer product a point is in",
			description = "Body {lat, lng}. {served, zone {id, name, radiusKm, price}} (design/transfer-product/"
					+ "zones-contract.md 3b). 400 invalid_request, 404 product_not_found, 429 too_many_requests.")
	@PostMapping("/products/{slug}/zone")
	public TransferProductService.ZoneCheck zone(@PathVariable String slug,
			@RequestBody(required = false) TransferProductService.ZonePoint body, HttpServletRequest request) {
		limit(this.reads, request);
		this.service.requireOpen();
		return this.products.publicZone(slug, body);
	}

	@ExceptionHandler(PublicFormException.class)
	ResponseEntity<Object> error(PublicFormException ex) {
		ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getStatus());
		if (ex.extra("retryAfterSeconds") != null) {
			response.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.extra("retryAfterSeconds")));
		}
		return response.body(ex.body());
	}

	/** Forgets the counts (tests). */
	public void clearLimits() {
		this.reads.clear();
		this.sends.clear();
		this.holdLimit.clear();
	}

	private static void limit(AttemptLimiter limiter, HttpServletRequest request) {
		String ip = ClientIp.of(request).client();
		if (!limiter.tryAcquire(ip)) {
			throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_requests",
					"Too many requests. Try again later").with("retryAfterSeconds", limiter.secondsLeft(ip));
		}
	}

}
