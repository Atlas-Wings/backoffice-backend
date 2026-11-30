package ma.atlaswings.backoffice.common;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Error body: {@code {"error":"code","message":"..."}}. {@code retryAfterSeconds}
 * (423 locked) and {@code reasons} (422 weak_password) are only sent when set.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(String error, String message, Long retryAfterSeconds, List<String> reasons) {

	public ApiError(String error, String message) {
		this(error, message, null, null);
	}

}
