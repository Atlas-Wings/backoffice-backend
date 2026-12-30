package ma.atlaswings.backoffice.publicform;

import java.time.Clock;
import java.time.Duration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.auth.AttemptLimiter;
import ma.atlaswings.backoffice.product.ProductImageService;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public booking form API (book.atlaswings.ma): no login, no cookies, no CSRF. Limited per
 * IP (in memory): 120 reads and 10 sends per IP. Errors:
 * {@code {"error","message", ...}}; {@code reasons} is an object here (field → code).
 */
@Tag(name = "Public")
@RestController
@RequestMapping("/api/public")
public class PublicFormController {

	/** Form and availability calls per IP per 10 minutes. */
	static final int READS = 120;

	/** Requests sent per IP per hour (wrong ones count too). */
	static final int SENDS = 10;

	private final PublicFormService service;

	private final AttemptLimiter reads;

	private final AttemptLimiter sends;

	/** Spot holds made per IP per 10 minutes (batch 16: a new hold on every change of the trip). */
	static final int HOLDS = 60;

	private final AttemptLimiter holds;

	/** Batch 21: lead creates and updates per IP per 10 minutes. */
	static final int LEADS = 60;

	private final AttemptLimiter leads;

	/** "My booking" (owner, 2026-12-30): tries per IP per 10 minutes and per day, per code and per email per hour. */
	static final int MY_BOOKING_IP = 10;

	static final int MY_BOOKING_IP_DAY = 30;

	static final int MY_BOOKING_CODE = 5;

	static final int MY_BOOKING_EMAIL = 10;

	private final MyBookingService myBookings;

	private final AttemptLimiter myIp;

	private final AttemptLimiter myIpDay;

	private final AttemptLimiter myCode;

	private final AttemptLimiter myEmail;

	public PublicFormController(PublicFormService service, Clock clock, MyBookingService myBookings) {
		this.service = service;
		this.myBookings = myBookings;
		this.myIp = new AttemptLimiter(MY_BOOKING_IP, Duration.ofMinutes(10), clock);
		this.myIpDay = new AttemptLimiter(MY_BOOKING_IP_DAY, Duration.ofDays(1), clock);
		this.myCode = new AttemptLimiter(MY_BOOKING_CODE, Duration.ofHours(1), clock);
		this.myEmail = new AttemptLimiter(MY_BOOKING_EMAIL, Duration.ofHours(1), clock);
		this.reads = new AttemptLimiter(READS, Duration.ofMinutes(10), clock);
		this.sends = new AttemptLimiter(SENDS, Duration.ofHours(1), clock);
		this.holds = new AttemptLimiter(HOLDS, Duration.ofMinutes(10), clock);
		this.leads = new AttemptLimiter(LEADS, Duration.ofMinutes(10), clock);
	}

	@Operation(summary = "The booking form: brand, form settings and the product",
			description = "brand = the brand's public id (aw_brand), product = the product id (aw_product). 400 "
					+ "brand_required / product_required, 404 brand_not_found / product_not_found, 410 brand_inactive "
					+ "/ product_inactive (product errors also give the brand), 429 too_many_requests.")
	@GetMapping("/form")
	public PublicFormResponse.Form form(@RequestParam(required = false) String brand,
			@RequestParam(required = false) String product, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.form(brand, product);
	}

	@Operation(summary = "The product's main image",
			description = "brand = the brand's public id. The same checks as /form (active brand, active product). "
					+ "Only the main image. Cache-Control public, 1 day. 404 image_not_found when there is none; the "
					+ "brand and product errors of /form; 429 too_many_requests.")
	@GetMapping("/products/{product}/image")
	public ResponseEntity<byte[]> image(@PathVariable String product, @RequestParam(required = false) String brand,
			HttpServletRequest request) {
		limit(this.reads, request);
		ProductImageService.Image image = this.service.mainImage(product, brand);
		return ResponseEntity.ok()
			.contentType(MediaType.parseMediaType(image.contentType()))
			.cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
			.header("X-Content-Type-Options", "nosniff")
			.header("Content-Security-Policy", "sandbox")
			.body(image.bytes());
	}

	@Operation(summary = "Open, closed or full days of one month, with the day prices",
			description = "month YYYY-MM (left out = this month), from this month to the last bookable one. brand "
					+ "optional: its stops close days too. holdToken (batch 16): the customer's own spot hold is left "
					+ "out of the seats taken. 400 invalid_month; the brand and product errors of /form.")
	@GetMapping("/availability")
	public PublicFormResponse.Availability availability(@RequestParam(required = false) String product,
			@RequestParam(required = false) String month, @RequestParam(required = false) String brand,
			@RequestParam(required = false) String holdToken, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.availability(product, month, brand, holdToken);
	}

	@Operation(summary = "Hold the spots of a trip (batch 16)",
			description = "{productId, optionId, date, time, tickets, replaceToken?} → 201 {token, expiresAt, serverNow, "
					+ "holdMinutes, seatsLeft}. replaceToken (the previous hold) is released first. 409 not_enough "
					+ "{seatsLeft} / full, 429 too_many_holds (2 active per visitor) or too_many_requests, 400 "
					+ "invalid_request {reasons}, the brand and product errors of /form.")
	@PostMapping("/holds")
	public ResponseEntity<PublicFormService.HoldCreated> hold(@RequestParam(required = false) String brand,
			@RequestBody(required = false) PublicFormService.HoldRequest body, HttpServletRequest request) {
		limit(this.holds, request);
		return ResponseEntity.status(HttpStatus.CREATED).body(this.service.hold(brand, body, visitor(request)));
	}

	@Operation(summary = "A spot hold's status", description = "{status ACTIVE | RELEASED | EXPIRED | CONVERTED, "
			+ "expiresAt, serverNow}. 404 hold_not_found.")
	@GetMapping("/holds/{token}")
	public PublicFormService.HoldStatus holdStatus(@PathVariable String token, HttpServletRequest request) {
		limit(this.reads, request);
		return this.service.holdStatus(token);
	}

	@Operation(summary = "Release a spot hold", description = "POST, so navigator.sendBeacon works on page leave. 204, "
			+ "also for an unknown or ended hold.")
	@PostMapping("/holds/{token}/release")
	public ResponseEntity<Void> releaseHold(@PathVariable String token, HttpServletRequest request) {
		limit(this.reads, request);
		this.service.releaseHold(token);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Save an unfinished booking (batch 21)",
			description = "After step 2. {productId, optionId, date, time, tickets, extras?, safety?, pickup? (zone | "
					+ "address | later), estimatedTotal?, fullName?, email?, phone?, language?, step?} → 201 {token}; the "
					+ "visitor's open lead for the same product and day → 200 {token} (the same, updated). 400 "
					+ "invalid_request {reasons}, the brand and product errors of /form, 429 too_many_requests.")
	@PostMapping("/leads")
	public ResponseEntity<PublicFormService.LeadSaved> createLead(@RequestParam(required = false) String brand,
			@RequestBody(required = false) PublicFormService.LeadRequest body, HttpServletRequest request) {
		limit(this.leads, request);
		PublicFormService.LeadSaved saved = this.service.createLead(brand, body, visitor(request));
		return ResponseEntity.status(saved.created() ? HttpStatus.CREATED : HttpStatus.OK).body(saved);
	}

	@Operation(summary = "Update an unfinished booking (batch 21)",
			description = "Step 3: the fields sent replace the stored ones. 204 (also for a converted lead: nothing "
					+ "changes). 404 lead_not_found, 400 invalid_request {reasons}, 429 too_many_requests.")
	@org.springframework.web.bind.annotation.PutMapping("/leads/{token}")
	public ResponseEntity<Void> updateLead(@PathVariable String token,
			@RequestBody(required = false) PublicFormService.LeadRequest body, HttpServletRequest request) {
		limit(this.leads, request);
		this.service.updateLead(token, body);
		return ResponseEntity.noContent().build();
	}

	/** sha-256 of the IP and the browser: who holds what (at most 2 active holds each). */
	/** The visitor hash (sha-256 of the IP and the browser), for the transfer form's holds too. */
	public static String visitorOf(HttpServletRequest request) {
		return visitor(request);
	}

	static String visitor(HttpServletRequest request) {
		String ua = request.getHeader("User-Agent");
		String text = ClientIp.of(request).client() + "|" + ((ua != null) ? ua : "");
		try {
			return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
				.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		}
		catch (java.security.NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	@Operation(summary = "Send a booking request (a NEW booking)",
			description = "201 {reference}. The price is calculated by the server. Header Idempotency-Key (a UUID "
					+ "per click): the same key again (24 h), or without it the same request (all fields but startedAt, "
					+ "browser and channel) within 60 s, gives 200 with the first booking's answer and books nothing; 409 "
					+ "request_in_progress if the first is still being sent after 15 s. 400 invalid_request {reasons: "
					+ "{field: code}}, the brand and product errors of /form, 429 too_many_requests "
					+ "(Retry-After + retryAfterSeconds).")
	@PostMapping("/requests")
	public ResponseEntity<PublicFormResponse.Created> send(@RequestBody(required = false) PublicRequest body,
			@RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
			HttpServletRequest request) {
		limit(this.sends, request);
		PublicFormService.Sent sent = this.service.request(body, idempotencyKey);
		return ResponseEntity.status(sent.repeat() ? HttpStatus.OK : HttpStatus.CREATED).body(sent.answer());
	}

	@ExceptionHandler(PublicFormException.class)
	ResponseEntity<Object> error(PublicFormException ex) {
		ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getStatus());
		if (ex.extra("retryAfterSeconds") != null) {
			response.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.extra("retryAfterSeconds")));
		}
		return response.body(ex.body());
	}

	@Operation(summary = "My booking: a client opens their booking with its code and email",
			description = "Body {reference, email, brand}. 200 the booking (a round trip: both legs, the money of the "
					+ "whole trip once). Every miss is the same 404 booking_not_found. 429 too_many_tries (per IP, per "
					+ "code and per email). design/my-booking/API.md")
	@PostMapping("/my-booking")
	public ResponseEntity<Object> myBooking(@RequestBody(required = false) MyBookingService.Lookup body,
			HttpServletRequest request) {
		String ip = ClientIp.of(request).client();
		String code = MyBookingService.reference((body != null) ? body.reference() : null);
		// The email is never logged or kept: the counter has only its hash.
		String email = hash(MyBookingService.email((body != null) ? body.email() : null));
		for (Object[] limit : new Object[][] { { this.myIp, ip }, { this.myIpDay, ip }, { this.myCode, code },
				{ this.myEmail, email } }) {
			AttemptLimiter limiter = (AttemptLimiter) limit[0];
			String key = (String) limit[1];
			if (!limiter.tryAcquire(key)) {
				throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_tries",
						"Too many tries. Please try again later.").with("retryAfterSeconds", limiter.secondsLeft(key));
			}
		}
		long start = System.nanoTime();
		MyBookingService.Answer answer;
		try {
			answer = this.myBookings.find(body);
		}
		finally {
			// The wait is out of the transaction: no database connection is held while it waits.
			MyBookingService.waitTheRest(start);
		}
		ResponseEntity.BodyBuilder response = ResponseEntity.status((answer != null) ? HttpStatus.OK : HttpStatus.NOT_FOUND)
			.cacheControl(CacheControl.noStore());
		if (answer != null) {
			return response.body(answer);
		}
		// One answer for every miss, always the same bytes.
		java.util.Map<String, Object> miss = new java.util.LinkedHashMap<>();
		miss.put("error", "booking_not_found");
		miss.put("message", "No booking matches this code and email");
		return response.body(miss);
	}

	private static String hash(String text) {
		try {
			byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
				.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return java.util.HexFormat.of().formatHex(digest);
		}
		catch (java.security.NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/** Forgets the counts (tests). */
	public void clearLimits() {
		this.myIp.clear();
		this.myIpDay.clear();
		this.myCode.clear();
		this.myEmail.clear();
		this.reads.clear();
		this.sends.clear();
		this.holds.clear();
		this.leads.clear();
	}

	private static void limit(AttemptLimiter limiter, HttpServletRequest request) {
		String ip = ClientIp.of(request).client();
		if (!limiter.tryAcquire(ip)) {
			throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_requests",
					"Too many requests. Try again later").with("retryAfterSeconds", limiter.secondsLeft(ip));
		}
	}

}
