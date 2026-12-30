package ma.atlaswings.backoffice.publicform;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;

/**
 * An error of the public booking form API: {@code {"error":"code","message":"...", ...extra}}.
 * Unlike the back office, {@code reasons} is an object (field → code), so the form can show
 * its own text under each field.
 */
public class PublicFormException extends RuntimeException {

	private final HttpStatus status;

	private final String code;

	private final Map<String, Object> extra = new LinkedHashMap<>();

	public PublicFormException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public PublicFormException with(String key, Object value) {
		this.extra.put(key, value);
		return this;
	}

	/** The error code, e.g. "form_off". */
	public String getCode() {
		return this.code;
	}

	public HttpStatus getStatus() {
		return this.status;
	}

	public Map<String, Object> body() {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("error", this.code);
		body.put("message", getMessage());
		body.putAll(this.extra);
		return body;
	}

	public Object extra(String key) {
		return this.extra.get(key);
	}

	static PublicFormException invalid(Map<String, String> reasons) {
		return new PublicFormException(HttpStatus.BAD_REQUEST, "invalid_request", "Some answers need a fix")
			.with("reasons", reasons);
	}

}
