package ma.atlaswings.backoffice.common;

import java.util.List;

import org.springframework.http.HttpStatus;

/**
 * An error the API returns as {@code {"error":"code","message":"..."}}, plus
 * {@code retryAfterSeconds} or {@code reasons} when set.
 */
public class ApiException extends RuntimeException {

	private final HttpStatus status;

	private final String code;

	private final Long retryAfterSeconds;

	private final List<String> reasons;

	private Integer attemptsLeft;

	public ApiException(HttpStatus status, String code, String message) {
		this(status, code, message, null, null);
	}

	private ApiException(HttpStatus status, String code, String message, Long retryAfterSeconds,
			List<String> reasons) {
		super(message);
		this.status = status;
		this.code = code;
		this.retryAfterSeconds = retryAfterSeconds;
		this.reasons = reasons;
	}

	/** 401 {@code unauthorized}: the session user is gone. */
	public static ApiException unauthorized() {
		return new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized", "Please log in");
	}

	/** 423 {@code locked}: wait this many seconds before the next try. */
	public static ApiException locked(long retryAfterSeconds) {
		return new ApiException(HttpStatus.LOCKED, "locked", "Too many wrong passwords. Try again later",
				Math.max(1, retryAfterSeconds), null);
	}

	/** 400 with this code and one reason per problem. */
	public static ApiException badRequest(String code, String message, List<String> reasons) {
		return new ApiException(HttpStatus.BAD_REQUEST, code, message, null, List.copyOf(reasons));
	}

	/** Any status with this code and one reason per problem (e.g. 409 not_enough_seats). */
	public static ApiException withReasons(HttpStatus status, String code, String message, List<String> reasons) {
		return new ApiException(status, code, message, null, List.copyOf(reasons));
	}

	/** 422 {@code weak_password} with the broken rules. */
	public static ApiException weakPassword(List<String> reasons) {
		return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "weak_password",
				"The password does not follow the rules", null, List.copyOf(reasons));
	}

	public HttpStatus getStatus() {
		return this.status;
	}

	public String getCode() {
		return this.code;
	}

	public Long getRetryAfterSeconds() {
		return this.retryAfterSeconds;
	}

	public List<String> getReasons() {
		return this.reasons;
	}

	public Integer getAttemptsLeft() {
		return this.attemptsLeft;
	}

	/** Adds how many wrong tries are left before the account is locked. */
	public ApiException withAttemptsLeft(int attemptsLeft) {
		this.attemptsLeft = Math.max(0, attemptsLeft);
		return this;
	}

}
