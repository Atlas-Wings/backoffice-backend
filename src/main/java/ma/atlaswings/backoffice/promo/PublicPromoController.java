package ma.atlaswings.backoffice.promo;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import ma.atlaswings.backoffice.auth.AttemptLimiter;
import ma.atlaswings.backoffice.audit.ClientIp;
import ma.atlaswings.backoffice.publicform.PublicFormException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The forms' "Have a promo code?" (batch 17): a preview; the booking request checks the code again. */
@Tag(name = "Public")
@RestController
public class PublicPromoController {

	/** Checks per IP per 10 minutes (guessing codes). */
	static final int CHECKS = 30;

	private final PromoService service;

	private final AttemptLimiter checks;

	private final org.springframework.jdbc.core.JdbcTemplate jdbc;

	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.publicform.PublicFormService> forms;

	private final org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.transfer.TransferService> transfers;

	public PublicPromoController(PromoService service, Clock clock, org.springframework.jdbc.core.JdbcTemplate jdbc,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.publicform.PublicFormService> forms,
			org.springframework.beans.factory.ObjectProvider<ma.atlaswings.backoffice.transfer.TransferService> transfers) {
		this.forms = forms;
		this.transfers = transfers;
		this.jdbc = jdbc;
		this.service = service;
		this.checks = new AttemptLimiter(CHECKS, Duration.ofMinutes(10), clock);
	}

	/** @param total the total the form shows, before the promo (a preview: the booking works it out again) */
	/** @param optionId optional (batch 17): an option turned off gives 400 reasons.optionId "inactive" */
	/** @param holdToken optional (form-off): the client's active hold, so a promo can still be checked when the form
	 * was turned off after the hold */
	public record CheckRequest(String code, String kind, UUID productId, BigDecimal total, String email,
			UUID optionId, String holdToken) {

		public CheckRequest(String code, String kind, UUID productId, BigDecimal total, String email, UUID optionId) {
			this(code, kind, productId, total, email, optionId, null);
		}

	}

	public record CheckAnswer(String code, String type, BigDecimal value, BigDecimal discount, BigDecimal newTotal) {
	}

	@Operation(summary = "Check a promo code (batch 17)",
			description = "{code, kind booking|transfer, productId (booking), total, email?} → {code, type, value, "
					+ "discount, newTotal}. 409 promo_invalid {reason unknown | inactive | not_started | expired | "
					+ "used_up | not_for_this_trip | minimum_not_reached (+ min) | already_used}, 400 invalid_request "
					+ "{reasons}, 429 too_many_requests.")
	@PostMapping("/api/public/promo/check")
	public CheckAnswer check(@RequestParam(required = false) String brand,
			@RequestBody(required = false) CheckRequest body, HttpServletRequest request) {
		if (!this.checks.tryAcquire(ClientIp.of(request).client())) {
			throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_requests",
					"Too many tries. Try again later");
		}
		Map<String, String> reasons = new LinkedHashMap<>();
		if (body == null || body.code() == null || body.code().isBlank()) {
			reasons.put("code", "required");
		}
		String kind = (body != null && body.kind() != null) ? body.kind().strip() : "booking";
		if (!"booking".equals(kind) && !"transfer".equals(kind)) {
			reasons.put("kind", "invalid");
		}
		if (body == null || body.total() == null || body.total().signum() < 0) {
			reasons.put("total", "required");
		}
		if (body != null && body.productId() != null && body.optionId() != null
				&& !this.jdbc.queryForList("""
						SELECT 1 FROM products p, jsonb_array_elements(p.options) o
						WHERE p.id = ? AND o ->> 'id' = ? AND o ->> 'active' = 'false'""", Integer.class,
						body.productId(), body.optionId().toString()).isEmpty()) {
			reasons.put("optionId", "inactive");
		}
		if (!reasons.isEmpty()) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "invalid_request", "Some answers need a fix")
				.with("reasons", reasons);
		}
		// Form-off: a form that is off checks no promo (410 form_off / transfer_form_off), unless the client holds.
		if ("transfer".equals(kind)) {
			this.transfers.getObject().requireOpen(brand, body.holdToken());
		}
		else {
			this.forms.getObject().requireOpen(brand, body.productId(), body.holdToken());
		}
		try {
			PromoService.Applied a = this.service.evaluate(body.code(), kind, body.productId(), body.total(),
					body.email(), false);
			return new CheckAnswer(a.code(), a.type(), a.value(), a.discount(), a.newTotal());
		}
		catch (PromoService.Rejected ex) {
			throw invalid(ex);
		}
	}

	/** 409 promo_invalid {reason, min?, validFrom? (not_started), validUntil? (expired)}: check and booking requests. */
	public static PublicFormException invalid(PromoService.Rejected ex) {
		PublicFormException e = new PublicFormException(HttpStatus.CONFLICT, "promo_invalid",
				"This promo code can't be used").with("reason", ex.reason());
		if (ex.min() != null) {
			e.with("min", ex.min());
		}
		if (ex.validFrom() != null) {
			e.with("validFrom", ex.validFrom().toString());
		}
		if (ex.validUntil() != null) {
			e.with("validUntil", ex.validUntil().toString());
		}
		return e;
	}

	@ExceptionHandler(PublicFormException.class)
	ResponseEntity<Object> error(PublicFormException ex) {
		return ResponseEntity.status(ex.getStatus()).body(ex.body());
	}

	/** Forgets the counts (tests). */
	public void clearLimits() {
		this.checks.clear();
	}

}
