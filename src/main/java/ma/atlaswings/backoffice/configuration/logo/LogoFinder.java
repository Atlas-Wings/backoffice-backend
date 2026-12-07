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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatus;

/**
 * Reads a brand's website once: its name and its best icon.
 * <p>
 * Icon, in this order: the largest icon of the web app manifest, the largest
 * apple-touch-icon, the largest {@code <link rel="icon">}, the og:image, then /favicon.ico.
 * The first one that is a valid image (PNG, JPEG, WebP, ICO, or a plain SVG) wins.
 * <p>
 * Name: og:site_name, then the {@code <title>} cleaned ("Home | X" gives "X"), then the
 * domain.
 * <p>
 * Safety (SSRF): https only, every host is resolved and must be public ({@link HostGuard}),
 * also after each redirect (5 at most); 5 s timeout per request; 512 KB at most; no cookies
 * or credentials are sent. Known limit: the HTTP client resolves the host again when it
 * connects, so a DNS answer that changes in between (rebinding) is not caught.
 */
public class LogoFinder {

	static final int MAX_REDIRECTS = 5;

	/** At most this many images are tried (each one is a request). */
	static final int MAX_CANDIDATES = 8;

	/** The page is read up to this size (enough for the head). */
	static final int MAX_PAGE_BYTES = 512 * 1024;

	static final int NAME_MAX = 60;

	private static final Logger logger = LoggerFactory.getLogger(LogoFinder.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Pattern LINK = Pattern.compile("<link\\b[^>]*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern META = Pattern.compile("<meta\\b[^>]*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern TITLE = Pattern.compile("<title[^>]*>([^<]*)</title>", Pattern.CASE_INSENSITIVE);

	private static final Pattern ATTRIBUTE = Pattern
		.compile("([a-zA-Z:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))");

	private static final Pattern SIZE = Pattern.compile("(\\d{1,5})x(\\d{1,5})", Pattern.CASE_INSENSITIVE);

	private static final Pattern TITLE_SEPARATOR = Pattern.compile("\\s+[|\\-–—·:»]\\s+");

	private static final Set<String> GENERIC_TITLES = Set.of("home", "homepage", "home page", "accueil", "welcome",
			"bienvenue", "index", "page d'accueil", "start", "inicio");

	private final HttpTransport transport;

	private final HostResolver resolver;

	public LogoFinder(HttpTransport transport, HostResolver resolver) {
		this.transport = transport;
		this.resolver = resolver;
	}

	/**
	 * @param websiteUrl a normalised https://host
	 * @return the best logo, with the site's name
	 * @throws ApiException 400 {@code website_not_allowed} (not public / not https), 502
	 * {@code website_unreachable} (no answer and no icon), 404 {@code logo_not_found}
	 */
	public FoundLogo find(String websiteUrl) {
		Site site = read(websiteUrl);
		Set<URI> tried = new LinkedHashSet<>();
		for (URI candidate : site.iconCandidates()) {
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
				// Owner decision: a fetched logo loses its plain background (uploads never do).
				LogoBackground.Result clean = LogoBackground.clean(contentType, image.body());
				if (clean.changed()) {
					logger.info("Brand logo: removed the plain background of {}", image.finalUri());
				}
				return new FoundLogo(clean.contentType(), clean.bytes(), image.finalUri().toString(), site.name());
			}
			catch (HostGuard.BlockedException | ApiException ex) {
				logger.info("Brand logo: skipped {} ({})", candidate, ex.getMessage());
			}
		}
		logger.info("Brand logo: nothing usable on {} (tried {})", websiteUrl, tried);
		if (!site.reachable()) {
			throw unreachable();
		}
		throw new ApiException(HttpStatus.NOT_FOUND, "logo_not_found",
				"No logo found on this website. Upload one instead.");
	}

	/** 502: the website did not answer (no DNS name, timeout, refused, or an error page). */
	private static ApiException unreachable() {
		return new ApiException(HttpStatus.BAD_GATEWAY, "website_unreachable",
				"The website did not answer. Check the address, or try again later.");
	}

	/**
	 * The site's name (og:site_name, the cleaned title, else the domain). Never fails: when the
	 * site can't be read, the domain.
	 */
	public String detectName(String websiteUrl) {
		try {
			return read(websiteUrl).name();
		}
		catch (ApiException ex) {
			return domainName(URI.create(websiteUrl + "/"));
		}
	}

	/** Reads the home page once (redirects followed, SSRF guard on each hop). */
	private Site read(String websiteUrl) {
		URI home = URI.create(websiteUrl + "/");
		Fetched page;
		try {
			page = fetch(home, MAX_PAGE_BYTES, true);
		}
		catch (HostGuard.BlockedException ex) {
			if (HostGuard.UNKNOWN_HOST.equals(ex.getMessage())) {
				throw unreachable();
			}
			throw ApiException.badRequest("website_not_allowed", "This website can't be fetched",
					List.of("websiteUrl: " + ex.getMessage()));
		}
		URI base = (page != null) ? page.finalUri() : home;
		String html = (page != null) ? new String(page.body(), StandardCharsets.UTF_8) : "";
		if (page == null) {
			logger.info("Brand logo: the home page of {} did not answer 200; trying /favicon.ico only", websiteUrl);
		}
		List<URI> candidates = new ArrayList<>(manifestIcons(html, base));
		candidates.addAll(candidates(html, base));
		candidates.add(base.resolve("/favicon.ico"));
		return new Site(name(html, base), candidates, page != null);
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
		String ogImage = meta(html, "og:image");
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

	/** The icons of the web app manifest ({@code <link rel="manifest">}), largest first. */
	private List<URI> manifestIcons(String html, URI base) {
		String href = null;
		Matcher links = LINK.matcher(html);
		while (links.find() && href == null) {
			String tag = links.group();
			String rel = attribute(tag, "rel");
			if (rel != null && rel.toLowerCase(Locale.ROOT).trim().equals("manifest")) {
				href = attribute(tag, "href");
			}
		}
		List<URI> manifestUri = new ArrayList<>();
		if (href != null) {
			add(manifestUri, base, href);
		}
		if (manifestUri.isEmpty()) {
			return List.of();
		}
		try {
			Fetched manifest = fetch(manifestUri.get(0), MAX_PAGE_BYTES, false);
			if (manifest == null) {
				return List.of();
			}
			JsonNode icons = JSON.readTree(manifest.body()).path("icons");
			List<Icon> found = new ArrayList<>();
			for (JsonNode icon : icons) {
				if (icon.path("src").isString()) {
					found.add(new Icon(icon.path("src").stringValue(),
							size(icon.path("sizes").isString() ? icon.path("sizes").stringValue() : null)));
				}
			}
			found.sort(Comparator.comparingInt(Icon::size).reversed());
			List<URI> result = new ArrayList<>();
			// Icons in a manifest are relative to the manifest itself.
			found.forEach((icon) -> add(result, manifest.finalUri(), icon.href()));
			return result;
		}
		catch (HostGuard.BlockedException | JacksonException ex) {
			return List.of();
		}
	}

	/** og:site_name, else the cleaned title, else the domain. 60 characters at most. */
	static String name(String html, URI base) {
		// og:site_name often has a slogan too ("Marrakech GO – Day Trips"): cleaned like the title.
		String name = cleanTitle(meta(html, "og:site_name"), base);
		if (name == null) {
			Matcher title = TITLE.matcher(html);
			if (title.find()) {
				name = cleanTitle(decode(title.group(1)), base);
			}
		}
		if (name == null) {
			name = domainName(base);
		}
		return (name.length() > NAME_MAX) ? name.substring(0, NAME_MAX).trim() : name;
	}

	/**
	 * "Home | Marrakech Go" gives "Marrakech Go". The part that looks like the domain wins;
	 * else the last part that is not a generic word like "Home".
	 */
	static String cleanTitle(String title, URI base) {
		String text = clean(title);
		if (text == null) {
			return null;
		}
		List<String> parts = new ArrayList<>();
		for (String part : TITLE_SEPARATOR.split(text)) {
			String cleaned = clean(part);
			if (cleaned != null && !GENERIC_TITLES.contains(cleaned.toLowerCase(Locale.ROOT))) {
				parts.add(cleaned);
			}
		}
		if (parts.isEmpty()) {
			return null;
		}
		String domain = letters(domainName(base).replaceAll("\\.[^.]+$", ""));
		for (String part : parts) {
			String letters = letters(part);
			if (!letters.isEmpty() && (domain.contains(letters) || letters.contains(domain))) {
				return part;
			}
		}
		return (parts.size() == 1) ? parts.get(0) : parts.get(parts.size() - 1);
	}

	/** The host without "www.", e.g. "marrakechgo.com". */
	static String domainName(URI base) {
		String host = (base.getHost() != null) ? base.getHost().toLowerCase(Locale.ROOT) : "";
		return host.startsWith("www.") ? host.substring(4) : host;
	}

	/**
	 * GET with the SSRF guard on every hop.
	 * @param page true for the web page (it may be cut at maxBytes; an image may not)
	 * @return null when the server did not answer 200
	 */
	private Fetched fetch(URI uri, int maxBytes, boolean page) {
		URI current = uri;
		List<String> chain = new ArrayList<>();
		for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
			chain.add(current.toString());
			try {
				HostGuard.check(current, this.resolver);
			}
			catch (HostGuard.BlockedException ex) {
				logger.info("Brand logo: blocked by the SSRF guard ({}); chain {}", ex.getMessage(), chain);
				throw ex;
			}
			HttpTransport.Response response;
			try {
				response = this.transport.get(current, maxBytes);
			}
			catch (IOException | RuntimeException ex) {
				logger.info("Brand logo: request failed ({}: {}); chain {}", ex.getClass().getSimpleName(), ex.getMessage(),
						chain);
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
				logger.info("Brand logo: answered {}; chain {}", status, chain);
				return null;
			}
			if (!page && response.body().length > maxBytes) {
				logger.info("Brand logo: image over {} bytes; chain {}", maxBytes, chain);
				return null;
			}
			return new Fetched(current, response.body());
		}
		logger.info("Brand logo: more than {} redirects; chain {}", MAX_REDIRECTS, chain);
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

	/** {@code <meta property="..." content="...">} (or name="..."). */
	private static String meta(String html, String property) {
		Matcher metas = META.matcher(html);
		while (metas.find()) {
			String tag = metas.group();
			String key = attribute(tag, "property");
			if (key == null) {
				key = attribute(tag, "name");
			}
			if (key != null && key.equalsIgnoreCase(property)) {
				String content = attribute(tag, "content");
				return (content != null) ? decode(content) : null;
			}
		}
		return null;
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

	/** The common HTML entities in titles. */
	private static String decode(String text) {
		return text.replace("&amp;", "&")
			.replace("&#39;", "'")
			.replace("&#039;", "'")
			.replace("&apos;", "'")
			.replace("&#x27;", "'")
			.replace("&quot;", "\"")
			.replace("&nbsp;", " ")
			.replace("&#8211;", "–")
			.replace("&#8212;", "—")
			.replace("&ndash;", "–")
			.replace("&mdash;", "—")
			.replace("&raquo;", "»")
			.replace("&#124;", "|");
	}

	/** Trimmed, spaces squeezed; null when shorter than 2 characters. */
	private static String clean(String text) {
		if (text == null) {
			return null;
		}
		String cleaned = text.replaceAll("\\s+", " ").trim();
		return (cleaned.length() < 2) ? null : cleaned;
	}

	private static String letters(String text) {
		return text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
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

	private record Icon(String href, int size) {
	}

	private record Fetched(URI finalUri, byte[] body) {
	}

	/** @param reachable the home page answered 200 */
	private record Site(String name, List<URI> iconCandidates, boolean reachable) {
	}

	/**
	 * @param sourceUrl where the image came from
	 * @param siteName the site's name (og:site_name, the cleaned title, or the domain)
	 */
	public record FoundLogo(String contentType, byte[] bytes, String sourceUrl, String siteName) {

		public FoundLogo(String contentType, byte[] bytes, String sourceUrl) {
			this(contentType, bytes, sourceUrl, null);
		}

	}

}
