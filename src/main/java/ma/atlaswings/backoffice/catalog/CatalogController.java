package ma.atlaswings.backoffice.catalog;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.auth.AttemptLimiter;
import ma.atlaswings.backoffice.publicform.PublicFormException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * The public catalog of a brand website (design/website-catalog/contract.md), no login. JSON answers carry
 * Cache-Control (s-maxage 300, stale-while-revalidate 3600) and an ETag; a matching If-None-Match gets 304.
 */
@Tag(name = "Public catalog")
@RestController
@RequestMapping("/api/public/catalog")
public class CatalogController {

	/** A site build reads every product page: generous. */
	static final int READS = 600;

	private static final CacheControl JSON_CACHE = CacheControl.maxAge(Duration.ofMinutes(5))
		.sMaxAge(Duration.ofMinutes(5))
		.staleWhileRevalidate(Duration.ofHours(1))
		.cachePublic();

	private final CatalogService catalog;

	private final JsonMapper json;

	private final AttemptLimiter reads;

	public CatalogController(CatalogService catalog, JsonMapper json, Clock clock) {
		this.catalog = catalog;
		this.json = json;
		this.reads = new AttemptLimiter(READS, Duration.ofMinutes(10), clock);
	}

	@Operation(summary = "A brand's catalog", description = "brand = the brand's public id. {brand, currency, "
			+ "categories, destinations, labels, dayTrips, transfers, generatedAt}. Published products the forms sell "
			+ "(transfers only while the transfer form is on). 400 brand_required, 404 brand_not_found, 410 "
			+ "brand_inactive, 429.")
	@GetMapping
	public ResponseEntity<byte[]> catalog(@RequestParam(required = false) String brand, HttpServletRequest request) {
		limit(request);
		return cached(this.catalog.catalog(brand), request);
	}

	@Operation(summary = "The transfer routes, places and cars of a brand's site",
			description = "{airports, cities, golfCourses, vehicles, routes}; empty while the transfer form is off.")
	@GetMapping("/transfers")
	public ResponseEntity<byte[]> transfers(@RequestParam(required = false) String brand, HttpServletRequest request) {
		limit(request);
		return cached(this.catalog.transfers(brand), request);
	}

	@Operation(summary = "One product page (day trip or transfer)",
			description = "404 product_not_found for a draft, hidden or system product, or a transfer while the "
					+ "transfer form is off.")
	@GetMapping("/products/{slug}")
	public ResponseEntity<byte[]> product(@PathVariable String slug, @RequestParam(required = false) String brand,
			HttpServletRequest request) {
		limit(request);
		return cached(this.catalog.product(brand, slug), request);
	}

	@Operation(summary = "A published product's photo", description = "The original file; cached for a day "
			+ "(the id never changes). 404 image_not_found.")
	@GetMapping("/images/{imageId}")
	public ResponseEntity<byte[]> image(@PathVariable UUID imageId) {
		CatalogService.Image image = this.catalog.image(imageId);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(image.contentType()))
			.cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic().immutable())
			.header("X-Content-Type-Options", "nosniff")
			.header("Content-Security-Policy", "sandbox")
			.body(image.bytes());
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
	}

	private ResponseEntity<byte[]> cached(Object body, HttpServletRequest request) {
		// generatedAt changes every time: the ETag is made without it.
		byte[] bytes = this.json.writeValueAsBytes(body);
		String etag = "\"" + hash(this.json.writeValueAsBytes(withoutTime(body))) + "\"";
		String match = request.getHeader(HttpHeaders.IF_NONE_MATCH);
		if (match != null && match.contains(etag)) {
			return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).cacheControl(JSON_CACHE).build();
		}
		return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).eTag(etag).cacheControl(JSON_CACHE)
			.body(bytes);
	}

	private static Object withoutTime(Object body) {
		if (body instanceof CatalogService.Catalog c) {
			return new CatalogService.Catalog(c.brand(), c.currency(), c.categories(), c.destinations(), c.labels(),
					c.dayTrips(), c.transfers(), null);
		}
		return body;
	}

	private static String hash(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 32);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private void limit(HttpServletRequest request) {
		String ip = ClientIp.of(request).client();
		if (!this.reads.tryAcquire(ip)) {
			throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_requests",
					"Too many requests. Try again later").with("retryAfterSeconds", this.reads.secondsLeft(ip));
		}
	}

}
