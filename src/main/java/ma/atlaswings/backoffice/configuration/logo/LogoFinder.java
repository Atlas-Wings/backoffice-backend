package ma.atlaswings.backoffice.configuration.logo;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.configuration.LogoFiles;

import org.springframework.http.HttpStatus;

/**
 * Finds a brand's logo on its website: apple-touch-icon (largest first), then the largest
 * {@code <link rel="icon">}, then the og:image, then /favicon.ico. The first one that is a
 * valid image (PNG, JPEG, WebP, ICO, or a plain SVG) wins.
 * <p>
 * Safety (SSRF): https only, every host is resolved and must be public ({@link HostGuard}),
 * also after each redirect (3 at most); 5 s timeout per request; 512 KB at most; no cookies
 * or credentials are sent. Known limit: the HTTP client resolves the host again when it
 * connects, so a DNS answer that changes in between (rebinding) is not caught.
 */
public class LogoFinder {

	static final int MAX_REDIRECTS = 3;

	/** At most this many images are tried (each one is a request). */
	static final int MAX_CANDIDATES = 6;

	/** The page is read up to this size (enough for the head). */
	static final int MAX_PAGE_BYTES = 512 * 1024;

	private static final Pattern LINK = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern META = Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern ATTRIBUTE = Pattern
		.compile("([a-zA-Z:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");

	private static final Pattern SIZE = Pattern.compile("(\\d{1,5})x(\\d{1,5})", Pattern.CASE_INSENSITIVE);

	private final HttpTransport transport;

	private final HostResolver resolver;

	public LogoFinder(HttpTransport transport, HostResolver resolver) {
		this.transport = transport;
		this.resolver = resolver;
	}

	/**
	 * @param websiteUrl a normalised https://host
	 * @throws ApiException 400 {@code website_not_allowed} (not public / not https), 404
	 * {@code logo_not_found}
	 */
	public FoundLogo find(String websiteUrl) {
		URI site = URI.create(websiteUrl + "/");
		Fetched page;
		try {
			page = fetch(site, MAX_PAGE_BYTES, true);
		}
		catch (HostGuard.BlockedException ex) {
			throw notAllowed(ex.getMessage());
		}
		List<URI> candidates = new ArrayList<>();
		URI base = site;
		if (page != null) {
			base = page.finalUri();
			candidates.addAll(candidates(new String(page.body(), StandardCharsets.UTF_8), base));
		}
		candidates.add(base.resolve("/favicon.ico"));
		Set<URI> tried = new LinkedHashSet<>();
		for (URI candidate : candidates) {
			if (!tried.add(candidate)) {
				continue;
			}
			if (tried.size() > MAX_CANDIDATES) {
				break;
			}
			try {
				Fetched image = fetch(candidate, LogoFiles.MAX_BYTES, false);
				if (image == null || image.body().length > LogoFiles.MAX_BYTES) {
					continue;
				}
				String contentType = LogoFiles.check(image.body());
				return new FoundLogo(contentType, image.body(), image.finalUri().toString());
			}
			catch (HostGuard.BlockedException | ApiException ex) {
				// Not public, not an image, or a bad SVG: try the next one.
			}
		}
		throw new ApiException(HttpStatus.NOT_FOUND, "logo_not_found",
				"No logo found on this website. Upload one instead.");
	}

	/** In order of preference; relative links are resolved against the page. Only https. */
	static List<URI> candidates(String html, URI base) {
		List<Icon> touch = new ArrayList<>();
		List<Icon> icons = new ArrayList<>();
		Matcher links = LINK.matcher(html);
		while (links.find()) {
			String tag = links.group();
			String rel = attribute(tag, "rel");
			String href = attribute(tag, "href");
			if (rel == null || href == null) {
				continue;
			}
			Set<String> rels = Set.of(rel.toLowerCase(Locale.ROOT).trim().split("\\s+"));
			Icon icon = new Icon(href, size(attribute(tag, "sizes")));
			if (rels.contains("apple-touch-icon") || rels.contains("apple-touch-icon-precomposed")) {
				touch.add(icon);
			}
			else if (rels.contains("icon")) {
				icons.add(icon);
			}
		}
		String ogImage = null;
		Matcher metas = META.matcher(html);
		while (metas.find() && ogImage == null) {
			String tag = metas.group();
			String property = attribute(tag, "property");
			if (property == null) {
				property = attribute(tag, "name");
			}
			if (property != null && property.equalsIgnoreCase("og:image")) {
				ogImage = attribute(tag, "content");
			}
		}
		Comparator<Icon> largestFirst = Comparator.comparingInt(Icon::size).reversed();
		touch.sort(largestFirst);
		icons.sort(largestFirst);
		List<URI> result = new ArrayList<>();
		touch.forEach((icon) -> add(result, base, icon.href()));
		icons.forEach((icon) -> add(result, base, icon.href()));
		if (ogImage != null) {
			add(result, base, ogImage);
		}
		return result;
	}

	/**
	 * GET with the SSRF guard on every hop.
	 * @param page true for the web page (a failure there means: no page, try /favicon.ico)
	 * @return null when the server did not answer 200
	 */
	private Fetched fetch(URI uri, int maxBytes, boolean page) {
		URI current = uri;
		for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
			HostGuard.check(current, this.resolver);
			HttpTransport.Response response;
			try {
				response = this.transport.get(current, maxBytes);
			}
			catch (IOException | RuntimeException ex) {
				return null;
			}
			int status = response.status();
			if (status >= 300 && status < 400 && response.location() != null) {
				try {
					current = current.resolve(response.location().trim());
				}
				catch (IllegalArgumentException ex) {
					return null;
				}
				continue;
			}
			if (status != 200 || response.body() == null) {
				return null;
			}
			if (!page && response.body().length > maxBytes) {
				return null;
			}
			return new Fetched(current, response.body());
		}
		return null;
	}

	private static void add(List<URI> result, URI base, String href) {
		String value = href.trim().replace("&amp;", "&");
		if (value.isEmpty() || value.startsWith("data:")) {
			return;
		}
		try {
			URI resolved = base.resolve(value);
			if ("https".equalsIgnoreCase(resolved.getScheme())) {
				result.add(resolved);
			}
		}
		catch (IllegalArgumentException ex) {
			// Not a valid link: skip it.
		}
	}

	private static String attribute(String tag, String name) {
		Matcher matcher = ATTRIBUTE.matcher(tag);
		while (matcher.find()) {
			if (matcher.group(1).equalsIgnoreCase(name)) {
				for (int group = 2; group <= 4; group++) {
					if (matcher.group(group) != null) {
						return matcher.group(group);
					}
				}
			}
		}
		return null;
	}

	/** The largest side in "sizes" ("any" = very large), 0 when unknown. */
	private static int size(String sizes) {
		if (sizes == null) {
			return 0;
		}
		if (sizes.toLowerCase(Locale.ROOT).contains("any")) {
			return Integer.MAX_VALUE;
		}
		int largest = 0;
		Matcher matcher = SIZE.matcher(sizes);
		while (matcher.find()) {
			largest = Math.max(largest, Math.max(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))));
		}
		return largest;
	}

	private static ApiException notAllowed(String reason) {
		return ApiException.badRequest("website_not_allowed", "This website can't be fetched",
				List.of("websiteUrl: " + reason));
	}

	private record Icon(String href, int size) {
	}

	private record Fetched(URI finalUri, byte[] body) {
	}

	/** @param sourceUrl where the image came from */
	public record FoundLogo(String contentType, byte[] bytes, String sourceUrl) {
	}

}
