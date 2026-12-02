package ma.atlaswings.backoffice.common;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Error body: {@code {"error":"code","message":"..."}}. {@code retryAfterSeconds} (423
 * locked), {@code reasons} (400 / 422) and {@code attemptsLeft} (wrong 2FA code or password
 * before the lock) are only sent when set.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(String error, String message, Long retryAfterSeconds, List<String> reasons,
		Integer attemptsLeft) {

	public ApiError(String error, String message) {
		this(error, message, null, null, null);
	}

}
