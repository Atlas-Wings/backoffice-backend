package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;

/**
 * A brand's website: https only, domain only. Stored as {@code https://host} (lowercase,
 * no path, no trailing slash). "Example.com", "https://example.com/" and
 * "HTTPS://EXAMPLE.COM" all become "https://example.com".
 */
public final class Websites {

	private static final Pattern LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");

	private static final Pattern TOP_LEVEL = Pattern.compile("[a-z]{2,63}|xn--[a-z0-9-]{1,59}");

	private static final int MAX_HOST = 253;

	private Websites() {
	}

	/** @throws ApiException 400 {@code invalid_website} */
	public static String normalize(String input) {
		if (input == null || input.isBlank()) {
			throw invalid("websiteUrl: required");
		}
		String value = input.trim();
		String lower = value.toLowerCase(Locale.ROOT);
		if (lower.startsWith("http://")) {
			throw invalid("websiteUrl: https only");
		}
		if (lower.startsWith("https://")) {
			value = value.substring("https://".length());
		}
		else if (lower.contains("://")) {
			throw invalid("websiteUrl: https only");
		}
		while (value.endsWith("/")) {
			value = value.substring(0, value.length() - 1);
		}
		String host = value.toLowerCase(Locale.ROOT);
		if (host.isEmpty() || host.length() > MAX_HOST || !validHost(host)) {
			throw invalid("websiteUrl: a domain only, like example.com (no page, no port)");
		}
		return "https://" + host;
	}

	private static boolean validHost(String host) {
		String[] labels = host.split("\\.", -1);
		if (labels.length < 2) {
			return false;
		}
		for (String label : labels) {
			if (!LABEL.matcher(label).matches()) {
				return false;
			}
		}
		return TOP_LEVEL.matcher(labels[labels.length - 1]).matches();
	}

	private static ApiException invalid(String reason) {
		return ApiException.badRequest("invalid_website", "The website address is not valid", List.of(reason));
	}

}
