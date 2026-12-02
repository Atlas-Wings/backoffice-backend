package ma.atlaswings.backoffice.configuration;

import java.util.List;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserResponse;

import org.springframework.http.HttpStatus;

/** Small shared rules of the Configuration module: text checks and common errors. */
public final class ConfigRules {

	public static final int NAME_MIN = 2;

	public static final int NAME_MAX = 60;

	private ConfigRules() {
	}

	/** Trimmed, required, between min and max characters. @throws ApiException 400 validation_error */
	public static String required(String value, String field, int min, int max) {
		String trimmed = (value != null) ? value.trim() : "";
		if (trimmed.length() < min || trimmed.length() > max) {
			throw invalid(field + ": " + min + " to " + max + " characters");
		}
		return trimmed;
	}

	/** Trimmed, null when blank, at most max characters. @throws ApiException 400 validation_error */
	public static String optional(String value, String field, int max) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String trimmed = value.trim();
		if (trimmed.length() > max) {
			throw invalid(field + ": " + max + " characters at most");
		}
		return trimmed;
	}

	public static ApiException invalid(String reason) {
		return ApiException.badRequest("validation_error", "The request is not valid", List.of(reason));
	}

	public static ApiException notFound(String code, String message) {
		return new ApiException(HttpStatus.NOT_FOUND, code, message);
	}

	public static ApiException conflict(String code, String message) {
		return new ApiException(HttpStatus.CONFLICT, code, message);
	}

	/** "Changed by": who made the last change (null if unknown or gone). */
	public static UserResponse.Inviter person(User user) {
		return (user != null) ? new UserResponse.Inviter(user.getId(), user.getDisplayName()) : null;
	}

}
