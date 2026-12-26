package ma.atlaswings.backoffice.visits;

import java.time.Clock;
import java.time.Duration;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import ma.atlaswings.backoffice.auth.AttemptLimiter;
import ma.atlaswings.backoffice.publicform.PublicFormController;
import ma.atlaswings.backoffice.publicform.PublicFormException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Brand website visits (design/channels/visits-contract.md), no login. */
@Tag(name = "Public visits")
@RestController
public class VisitController {

	/** Generous (a hotel or a mobile network shares one IP): only against abuse. */
	static final int PER_VISITOR = 600;

	private final VisitService visits;

	private final JsonMapper json;

	private final AttemptLimiter limit;

	public VisitController(VisitService visits, JsonMapper json, Clock clock) {
		this.visits = visits;
		this.json = json;
		this.limit = new AttemptLimiter(PER_VISITOR, Duration.ofMinutes(10), clock);
	}

	@Operation(summary = "Count one visit of a brand website",
			description = "{brand, channel? (aw_ch or utm_source), referrerHost?, landingPath?} as JSON (application/json "
					+ "or text/plain, so navigator.sendBeacon works). 204. Bots and repeats are not counted. 400 "
					+ "brand_required, 404 brand_not_found, 410 brand_inactive, 429 too_many_requests.")
	@PostMapping(path = "/api/public/visits", consumes = { "application/json", "text/plain", "*/*" })
	public ResponseEntity<Void> visit(@RequestBody(required = false) String body, HttpServletRequest request) {
		String visitor = PublicFormController.visitorOf(request);
		if (!this.limit.tryAcquire(visitor)) {
			throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_requests",
					"Too many requests. Try again later").with("retryAfterSeconds", this.limit.secondsLeft(visitor));
		}
		VisitService.Visit in;
		try {
			in = (body == null || body.isBlank()) ? null : this.json.readValue(body, VisitService.Visit.class);
		}
		catch (RuntimeException ex) {
			in = null;
		}
		this.visits.count(in, visitor, request.getHeader(HttpHeaders.USER_AGENT));
		return ResponseEntity.noContent().build();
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
		this.limit.clear();
		this.visits.clear();
	}

}
