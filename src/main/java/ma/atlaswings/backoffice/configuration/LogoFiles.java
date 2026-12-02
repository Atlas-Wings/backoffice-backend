package ma.atlaswings.backoffice.configuration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;

import org.springframework.http.HttpStatus;

/**
 * Checks a brand logo (uploaded or fetched from the website): PNG, JPEG, WebP, ICO or SVG,
 * 512 KB at most. The type comes from the
 * file's bytes, never from the name or the browser. An SVG with scripts, event handlers,
 * embedded HTML or links to other files is refused (and logos are served with a sandbox
 * CSP anyway).
 */
public final class LogoFiles {

	public static final int MAX_BYTES = 512 * 1024;

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' };

	private static final byte[] JPEG = { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF };

	/** Windows icon: reserved 0, type 1. */
	private static final byte[] ICO = { 0, 0, 1, 0 };

	private static final Pattern SVG_DANGER = Pattern.compile(
			"<script|<foreignobject|<iframe|<embed|<object|javascript:|\\son[a-z]+\\s*=|<!entity|<!doctype"
					+ "|(?:xlink:)?href\\s*=\\s*[\"']?(?![\\s\"'#])",
			Pattern.CASE_INSENSITIVE);

	private LogoFiles() {
	}

	/**
	 * @return the content type: image/png, image/jpeg, image/webp, image/x-icon or image/svg+xml
	 * @throws ApiException 413 {@code file_too_large}, 400 {@code invalid_logo}
	 */
	public static String check(byte[] bytes) {
		if (bytes == null || bytes.length == 0) {
			throw invalid("file: empty");
		}
		if (bytes.length > MAX_BYTES) {
			throw tooLarge();
		}
		if (startsWith(bytes, PNG)) {
			return "image/png";
		}
		if (bytes.length > 12 && "RIFF".equals(ascii(bytes, 0, 4)) && "WEBP".equals(ascii(bytes, 8, 4))) {
			return "image/webp";
		}
		if (startsWith(bytes, JPEG)) {
			return "image/jpeg";
		}
		if (startsWith(bytes, ICO)) {
			return "image/x-icon";
		}
		String text = new String(bytes, StandardCharsets.UTF_8);
		String start = text.stripLeading().toLowerCase(Locale.ROOT);
		if ((start.startsWith("<svg") || start.startsWith("<?xml")) && start.contains("<svg")) {
			if (SVG_DANGER.matcher(text).find()) {
				throw invalid("file: this SVG has scripts or links; export a plain SVG");
			}
			return "image/svg+xml";
		}
		throw invalid("file: PNG, JPEG, WebP, ICO or SVG only");
	}

	public static ApiException tooLarge() {
		return new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "file_too_large", "The file is too large (512 KB at most)");
	}

	private static boolean startsWith(byte[] bytes, byte[] prefix) {
		if (bytes.length < prefix.length) {
			return false;
		}
		for (int i = 0; i < prefix.length; i++) {
			if (bytes[i] != prefix[i]) {
				return false;
			}
		}
		return true;
	}

	private static String ascii(byte[] bytes, int from, int length) {
		return new String(bytes, from, length, StandardCharsets.US_ASCII);
	}

	private static ApiException invalid(String reason) {
		return ApiException.badRequest("invalid_logo", "The logo is not valid", List.of(reason));
	}

}
