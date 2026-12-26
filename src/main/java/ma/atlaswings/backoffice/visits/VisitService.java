package ma.atlaswings.backoffice.visits;

import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.publicform.PublicFormException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Real visits of the brand websites (design/channels/visits-contract.md): the site sends one per session, counted in
 * {@code channel_visits_daily} (channel, brand, day in Africa/Casablanca). No personal data is stored. No "one per IP"
 * rule (hotel guests and mobile networks share an IP); only a generous rate limit in the controller.
 */
@Service
public class VisitService {

	private static final Pattern CODE = Pattern.compile("[a-z0-9-]{1,24}");

	private static final Pattern BOT = Pattern.compile(
			"(?i)bot|crawl|spider|slurp|preview|headless|lighthouse|curl|wget|python|httpclient|okhttp|java/");

	/** Search engines (by host): a visit from one is SEO. */
	private static final List<String> SEARCH = List.of("google.", "bing.com", "yahoo.", "duckduckgo.com", "yandex.",
			"baidu.com", "ecosia.org", "qwant.com", "search.brave.com", "startpage.com", "naver.com", "seznam.cz");

	/** Social hosts → their usual channel codes; the first ACTIVE one is used (live Facebook is "fb"). */
	private static final Map<String, List<String>> SOCIAL = Map.ofEntries(
			Map.entry("facebook.com", List.of("facebook", "fb", "meta")), Map.entry("fb.com", List.of("facebook", "fb", "meta")),
			Map.entry("instagram.com", List.of("instagram", "ig", "insta")), Map.entry("tiktok.com", List.of("tiktok", "tt")),
			Map.entry("youtube.com", List.of("youtube", "yt")), Map.entry("youtu.be", List.of("youtube", "yt")),
			Map.entry("x.com", List.of("x", "twitter")), Map.entry("t.co", List.of("x", "twitter")),
			Map.entry("twitter.com", List.of("x", "twitter")), Map.entry("linkedin.com", List.of("linkedin")),
			Map.entry("lnkd.in", List.of("linkedin")), Map.entry("pinterest.com", List.of("pinterest")));

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final ZoneId zone;

	private final List<String> ownHosts;

	public VisitService(JdbcTemplate jdbc, Clock clock, @Value("${app.time-zone}") String timeZone,
			@Value("${app.catalog.booking-url:https://book.atlaswings.ma}") String bookingUrl,
			@Value("${app.catalog.transfer-url:https://transfer.atlaswings.ma}") String transferUrl) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
		this.ownHosts = List.of(host(bookingUrl), host(transferUrl));
	}

	/** What the site sends. */
	public record Visit(String brand, String channel, String referrerHost, String landingPath) {
	}

	/**
	 * Counts one visit (nothing for a bot).
	 * @param visitor a short-lived hash of the IP and browser (memory only; not used to drop visits)
	 * @return the channel code it was counted for, or null when not counted
	 * @throws PublicFormException 400 brand_required, 404 brand_not_found, 410 brand_inactive
	 */
	public String count(Visit in, String visitor, String userAgent) {
		String publicId = (in != null && in.brand() != null) ? in.brand().strip() : "";
		if (publicId.isEmpty()) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "brand_required", "The visit has no brand");
		}
		List<Map<String, Object>> brands = this.jdbc.queryForList(
				"SELECT id, website_url, active FROM brands WHERE public_id = ?",
				publicId.substring(0, Math.min(publicId.length(), 40)));
		if (brands.isEmpty()) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "brand_not_found", "This brand does not exist");
		}
		if (!Boolean.TRUE.equals(brands.get(0).get("active"))) {
			throw new PublicFormException(HttpStatus.GONE, "brand_inactive", "This brand is not available");
		}
		if (userAgent == null || userAgent.isBlank() || BOT.matcher(userAgent).find()) {
			return null;
		}
		UUID brandId = (UUID) brands.get(0).get("id");
		String site = host((String) brands.get(0).get("website_url"));
		String code = channel(in.channel(), referrer(in.referrerHost(), site));
		if (code == null) {
			return null;
		}
		LocalDate day = LocalDate.ofInstant(this.clock.instant(), this.zone);
		this.jdbc.update("""
				INSERT INTO channel_visits_daily (channel_id, brand_id, day, visits, requests)
				SELECT c.id, ?, ?, 1, 0 FROM channels c WHERE c.code = ?
				ON CONFLICT (channel_id, COALESCE(brand_id, '00000000-0000-0000-0000-000000000000'::uuid), day)
				DO UPDATE SET visits = channel_visits_daily.visits + 1""", brandId, Date.valueOf(day), code);
		return code;
	}

	/**
	 * The channel of a form booking, by the same rules as visits: aw_ch, else utm_source, when it is an active code.
	 * Else, with utm_medium=referral and no aw_ch, utm_source is the referrer host the website passed on (search
	 * engine → SEO, facebook.com → fb, ...). Else Direct (also for an unknown or inactive code).
	 * @return the channel id, or null when even Direct is missing
	 */
	public UUID bookingChannel(Map<String, String> tracking) {
		String aw = tracking.get("aw_ch");
		String source = tracking.get("utm_source");
		String given = (aw != null) ? aw : source;
		String code = (given != null) ? given.strip().toLowerCase(Locale.ROOT) : "";
		String found;
		if (CODE.matcher(code).matches() && active(code)) {
			found = code;
		}
		else if (aw == null && source != null && "referral".equalsIgnoreCase(String.valueOf(tracking.get("utm_medium")).strip())) {
			found = channel(null, referrer(source, ""));
		}
		else {
			found = active("direct") ? "direct" : null;
		}
		return (found == null) ? null
				: this.jdbc.queryForList("SELECT id FROM channels WHERE code = ?", UUID.class, found).stream()
					.findFirst()
					.orElse(null);
	}

	/** The referrer host, lower case, without www.; null when none or the site itself / the forms. */
	private String referrer(String host, String site) {
		if (host == null || host.isBlank()) {
			return null;
		}
		String h = host.strip().toLowerCase(Locale.ROOT);
		int scheme = h.indexOf("://");
		if (scheme >= 0) {
			h = h.substring(scheme + 3);
		}
		int slash = h.indexOf('/');
		if (slash >= 0) {
			h = h.substring(0, slash);
		}
		int colon = h.indexOf(':');
		if (colon >= 0) {
			h = h.substring(0, colon);
		}
		if (h.startsWith("www.")) {
			h = h.substring(4);
		}
		if (h.isEmpty() || h.length() > 253 || (!site.isEmpty() && h.equals(site)) || this.ownHosts.contains(h)) {
			return null;
		}
		return h;
	}

	/** An active code → it; a search engine → seo; a mapped social host → that channel when on; else direct. */
	private String channel(String given, String referrer) {
		String code = (given != null) ? given.strip().toLowerCase(Locale.ROOT) : "";
		if (CODE.matcher(code).matches() && active(code)) {
			return code;
		}
		if (referrer != null) {
			for (String engine : SEARCH) {
				if (referrer.startsWith(engine) || referrer.contains("." + engine)) {
					return active("seo") ? "seo" : "direct";
				}
			}
			for (Map.Entry<String, List<String>> social : SOCIAL.entrySet()) {
				if (referrer.equals(social.getKey()) || referrer.endsWith("." + social.getKey())) {
					String found = firstActive(social.getValue());
					if (found != null) {
						return found;
					}
				}
			}
			if (referrer.startsWith("pinterest.") && active("pinterest")) {
				return "pinterest";
			}
		}
		return active("direct") ? "direct" : null;
	}

	private String firstActive(List<String> codes) {
		for (String code : codes) {
			if (active(code)) {
				return code;
			}
		}
		return null;
	}

	private boolean active(String code) {
		Integer n = this.jdbc.queryForObject("SELECT count(*) FROM channels WHERE code = ? AND active", Integer.class,
				code);
		return n != null && n > 0;
	}

	/** The host of a URL, lower case, without www. */
	static String host(String url) {
		if (url == null || url.isBlank()) {
			return "";
		}
		try {
			String h = java.net.URI.create(url.strip()).getHost();
			h = (h != null) ? h.toLowerCase(Locale.ROOT) : "";
			return h.startsWith("www.") ? h.substring(4) : h;
		}
		catch (IllegalArgumentException ex) {
			return "";
		}
	}

	/** Nothing to forget any more (kept for the tests' cleanup). */
	void clear() {
	}

}
