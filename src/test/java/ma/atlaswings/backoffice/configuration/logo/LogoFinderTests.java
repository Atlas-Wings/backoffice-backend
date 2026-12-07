package ma.atlaswings.backoffice.configuration.logo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ma.atlaswings.backoffice.common.ApiException;
import org.junit.jupiter.api.Test;

/** The logo fetch with a fake web and a fake DNS: order of the icons, and the SSRF guard. */
class LogoFinderTests {

	private static final byte[] PNG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3 };

	private static final byte[] PNG_BIG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 9, 9, 9 };

	private static final byte[] ICO = { 0, 0, 1, 0, 1, 0 };

	private final FakeWeb web = new FakeWeb();

	private final Map<String, String> dns = new HashMap<>(Map.of("atlas.ma", "93.184.216.34", "cdn.atlas.ma",
			"93.184.216.35"));

	private final LogoFinder finder = new LogoFinder(this.web, this::resolve);

	@Test
	void aFetchedLogoLosesItsWhiteBackground() throws java.io.IOException {
		byte[] white = LogoBackgroundTests.png(40, 40,
				(x, y) -> ((x - 20) * (x - 20) + (y - 20) * (y - 20) <= 144) ? 0xFFD02020 : 0xFFFFFFFF);
		page("<link rel=\"apple-touch-icon\" href=\"/touch.png\" sizes=\"180x180\">");
		this.web.ok("https://atlas.ma/touch.png", white);

		LogoFinder.FoundLogo logo = this.finder.find("https://atlas.ma");

		assertThat(logo.contentType()).isEqualTo("image/png");
		assertThat(logo.bytes()).isNotEqualTo(white);
		assertThat(logo.sourceUrl()).isEqualTo("https://atlas.ma/touch.png");
	}

	@Test
	void prefersTheLargestAppleTouchIcon() {
		page("""
				<html><head>
				<link rel="icon" href="/favicon-32.png" sizes="32x32">
				<link rel="apple-touch-icon" href="/touch-120.png" sizes="120x120">
				<LINK REL='apple-touch-icon' HREF='https://cdn.atlas.ma/touch-180.png' SIZES='180x180'>
				</head></html>""");
		this.web.ok("https://atlas.ma/touch-120.png", PNG);
		this.web.ok("https://cdn.atlas.ma/touch-180.png", PNG_BIG);

		LogoFinder.FoundLogo logo = this.finder.find("https://atlas.ma");

		assertThat(logo.bytes()).isEqualTo(PNG_BIG);
		assertThat(logo.contentType()).isEqualTo("image/png");
		assertThat(logo.sourceUrl()).isEqualTo("https://cdn.atlas.ma/touch-180.png");
	}

	@Test
	void thenTheLargestIconThenOgImageThenFavicon() {
		page("""
				<link rel="shortcut icon" href="small.png" sizes="16x16">
				<link rel="icon" href="big.png" sizes="192x192">
				<meta property="og:image" content="https://atlas.ma/og.png">""");
		this.web.ok("https://atlas.ma/big.png", PNG_BIG);
		assertThat(this.finder.find("https://atlas.ma").sourceUrl()).isEqualTo("https://atlas.ma/big.png");

		this.web.missing("https://atlas.ma/big.png");
		this.web.missing("https://atlas.ma/small.png");
		this.web.ok("https://atlas.ma/og.png", PNG);
		assertThat(this.finder.find("https://atlas.ma").sourceUrl()).isEqualTo("https://atlas.ma/og.png");

		this.web.missing("https://atlas.ma/og.png");
		this.web.ok("https://atlas.ma/favicon.ico", ICO);
		LogoFinder.FoundLogo favicon = this.finder.find("https://atlas.ma");
		assertThat(favicon.sourceUrl()).isEqualTo("https://atlas.ma/favicon.ico");
		assertThat(favicon.contentType()).isEqualTo("image/x-icon");
	}

	@Test
	void nothingFoundIsLogoNotFound() {
		page("<html><head><title>No icons</title></head></html>");

		assertThatThrownBy(() -> this.finder.find("https://atlas.ma")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> {
					assertThat(ex.getStatus().value()).isEqualTo(404);
					assertThat(ex.getCode()).isEqualTo("logo_not_found");
				});
	}

	@Test
	void unreachableWebsitesSaySo() {
		// No DNS answer.
		assertThatThrownBy(() -> this.finder.find("https://nowhere.example")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> {
					assertThat(ex.getStatus().value()).isEqualTo(502);
					assertThat(ex.getCode()).isEqualTo("website_unreachable");
				});
		// The page and the favicon both fail (an error page).
		this.web.missing("https://atlas.ma/");
		assertThatThrownBy(() -> this.finder.find("https://atlas.ma")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> assertThat(ex.getCode()).isEqualTo("website_unreachable"));
		// The page fails but the favicon works: the logo is found.
		this.web.ok("https://atlas.ma/favicon.ico", ICO);
		assertThat(this.finder.find("https://atlas.ma").contentType()).isEqualTo("image/x-icon");
	}

	@Test
	void badImagesAreSkipped() {
		page("""
				<link rel="apple-touch-icon" href="/evil.svg">
				<link rel="apple-touch-icon" href="/page.png">
				<link rel="icon" href="/huge.png">
				<link rel="icon" href="http://atlas.ma/plain-http.png">
				<link rel="icon" href="data:image/png;base64,AAAA">
				<meta name="og:image" content="/good.svg">""");
		this.web.ok("https://atlas.ma/evil.svg", bytes("<svg><script>alert(1)</script></svg>"));
		this.web.ok("https://atlas.ma/page.png", bytes("<html>not an image</html>"));
		byte[] huge = new byte[600 * 1024];
		System.arraycopy(PNG, 0, huge, 0, PNG.length);
		this.web.ok("https://atlas.ma/huge.png", huge);
		this.web.ok("https://atlas.ma/good.svg", bytes("<svg xmlns=\"http://www.w3.org/2000/svg\"><circle r=\"3\"/></svg>"));

		LogoFinder.FoundLogo logo = this.finder.find("https://atlas.ma");

		assertThat(logo.sourceUrl()).isEqualTo("https://atlas.ma/good.svg");
		assertThat(logo.contentType()).isEqualTo("image/svg+xml");
		assertThat(this.web.requested).doesNotContain("http://atlas.ma/plain-http.png");
	}

	@Test
	void ssrfPrivateWebsitesAreRefusedBeforeAnyRequest() {
		for (String ip : List.of("127.0.0.1", "10.1.2.3", "172.20.0.5", "192.168.1.10", "169.254.169.254", "100.64.0.1",
				"0.0.0.0", "::1", "fd12:3456::1", "fe80::1", "::ffff:127.0.0.1", "::ffff:169.254.169.254")) {
			this.dns.put("atlas.ma", ip);
			this.web.requested.clear();
			assertThatThrownBy(() -> this.finder.find("https://atlas.ma")).as(ip)
				.isInstanceOfSatisfying(ApiException.class,
						(ex) -> assertThat(ex.getCode()).isEqualTo("website_not_allowed"));
			assertThat(this.web.requested).as(ip).isEmpty();
		}
		// One bad address among good ones is enough to refuse.
		this.dns.put("atlas.ma", "93.184.216.34,10.0.0.1");
		assertThatThrownBy(() -> this.finder.find("https://atlas.ma")).isInstanceOf(ApiException.class);
		assertThat(this.web.requested).isEmpty();
	}

	@Test
	void ssrfRedirectsArecheckedEveryHop() {
		this.dns.put("metadata.example", "169.254.169.254");
		this.web.redirect("https://atlas.ma/", "https://metadata.example/latest/meta-data/");

		assertThatThrownBy(() -> this.finder.find("https://atlas.ma")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> assertThat(ex.getCode()).isEqualTo("website_not_allowed"));
		assertThat(this.web.requested).containsExactly("https://atlas.ma/");

		// A redirect to plain http is refused too.
		this.web.requested.clear();
		this.web.redirect("https://atlas.ma/", "http://atlas.ma/");
		assertThatThrownBy(() -> this.finder.find("https://atlas.ma")).isInstanceOf(ApiException.class);
		assertThat(this.web.requested).containsExactly("https://atlas.ma/");
	}

	@Test
	void ssrfIconsOnPrivateHostsAreNeverFetched() {
		this.dns.put("intranet.atlas.ma", "10.0.0.7");
		page("<link rel=\"apple-touch-icon\" href=\"https://intranet.atlas.ma/logo.png\">");
		this.web.ok("https://intranet.atlas.ma/logo.png", PNG);
		this.web.ok("https://atlas.ma/favicon.ico", ICO);

		assertThat(this.finder.find("https://atlas.ma").sourceUrl()).isEqualTo("https://atlas.ma/favicon.ico");
		assertThat(this.web.requested).doesNotContain("https://intranet.atlas.ma/logo.png");
	}

	@Test
	void atMostFiveRedirects() {
		for (int i = 0; i < 6; i++) {
			this.web.redirect("https://atlas.ma/" + ((i == 0) ? "" : String.valueOf(i)), "https://atlas.ma/" + (i + 1));
		}
		this.web.ok("https://atlas.ma/6", bytes("<link rel=\"icon\" href=\"/never.png\">"));
		this.web.ok("https://atlas.ma/favicon.ico", ICO);

		assertThat(this.finder.find("https://atlas.ma").sourceUrl()).isEqualTo("https://atlas.ma/favicon.ico");
		assertThat(this.web.requested).contains("https://atlas.ma/5").doesNotContain("https://atlas.ma/6");
	}

	@Test
	void followsTheUsualRedirectsToWww() {
		this.dns.put("www.atlas.ma", "93.184.216.36");
		this.web.redirect("https://atlas.ma/", "https://www.atlas.ma/");
		this.web.ok("https://www.atlas.ma/", bytes("<title>Atlas Wings</title><link rel=\"icon\" href=\"img/logo.svg\">"));
		this.web.ok("https://www.atlas.ma/img/logo.svg", bytes("<svg xmlns=\"http://www.w3.org/2000/svg\"><rect/></svg>"));

		LogoFinder.FoundLogo logo = this.finder.find("https://atlas.ma");

		assertThat(logo.sourceUrl()).isEqualTo("https://www.atlas.ma/img/logo.svg");
		assertThat(logo.siteName()).isEqualTo("Atlas Wings");
	}

	@Test
	void manifestIconsComeFirst() {
		page("""
				<link rel="manifest" href="/site.webmanifest">
				<link rel="apple-touch-icon" href="/touch.png" sizes="180x180">""");
		this.web.ok("https://atlas.ma/site.webmanifest", bytes("""
				{"name":"Atlas","icons":[{"src":"icons/192.png","sizes":"192x192"},
				{"src":"icons/512.png","sizes":"512x512","type":"image/png"}]}"""));
		this.web.ok("https://atlas.ma/icons/512.png", PNG_BIG);
		this.web.ok("https://atlas.ma/touch.png", PNG);

		assertThat(this.finder.find("https://atlas.ma").sourceUrl()).isEqualTo("https://atlas.ma/icons/512.png");

		// A missing manifest icon: the next one in the order.
		this.web.missing("https://atlas.ma/icons/512.png");
		this.web.missing("https://atlas.ma/icons/192.png");
		assertThat(this.finder.find("https://atlas.ma").sourceUrl()).isEqualTo("https://atlas.ma/touch.png");
	}

	@Test
	void detectsTheSiteName() {
		URI base = URI.create("https://www.marrakechgo.com/");
		assertThat(LogoFinder.name("<meta property=\"og:site_name\" content=\"Marrakech Go\"><title>Home</title>", base))
			.isEqualTo("Marrakech Go");
		assertThat(LogoFinder.name("<title>Home | Marrakech Go</title>", base)).isEqualTo("Marrakech Go");
		// The real site: og:site_name with a slogan.
		assertThat(LogoFinder.name(
				"<meta property=\"og:site_name\" content=\"Marrakech GO &#8211; Day Trips &amp; Airport Taxi\" />", base))
			.isEqualTo("Marrakech GO");
		assertThat(LogoFinder.name("<title>Marrakech Go - Tours &amp; Transfers in Morocco</title>", base))
			.isEqualTo("Marrakech Go");
		assertThat(LogoFinder.name("<title>Accueil &#8211; Atlas Tours</title>", base)).isEqualTo("Atlas Tours");
		assertThat(LogoFinder.name("<title>  </title>", base)).isEqualTo("marrakechgo.com");
		assertThat(LogoFinder.name("", base)).isEqualTo("marrakechgo.com");
		// When the page can't be read at all: the domain.
		assertThat(this.finder.detectName("https://unknown.example")).isEqualTo("unknown.example");
	}

	@Test
	void hostGuardRules() {
		assertThatThrownBy(() -> HostGuard.check(URI.create("https://atlas.ma:8443/"), this::resolve))
			.isInstanceOf(HostGuard.BlockedException.class);
		assertThatThrownBy(() -> HostGuard.check(URI.create("https://user@atlas.ma/"), this::resolve))
			.isInstanceOf(HostGuard.BlockedException.class);
		assertThatThrownBy(() -> HostGuard.check(URI.create("https://localhost/"), this::resolve))
			.isInstanceOf(HostGuard.BlockedException.class);
		assertThatThrownBy(() -> HostGuard.check(URI.create("https://unknown.example/"), this::resolve))
			.isInstanceOf(HostGuard.BlockedException.class);
		assertThat(HostGuard.check(URI.create("https://atlas.ma/x.png"), this::resolve)).hasSize(1);
	}

	private void page(String html) {
		this.web.ok("https://atlas.ma/", bytes(html));
	}

	private InetAddress[] resolve(String host) throws UnknownHostException {
		String value = this.dns.get(host);
		if (value == null) {
			throw new UnknownHostException(host);
		}
		List<InetAddress> addresses = new ArrayList<>();
		for (String ip : value.split(",")) {
			addresses.add(InetAddress.getByName(ip));
		}
		return addresses.toArray(InetAddress[]::new);
	}

	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	/** Answers from a map; records every URL asked for. */
	static final class FakeWeb implements HttpTransport {

		final List<String> requested = new ArrayList<>();

		private final Map<String, Response> responses = new HashMap<>();

		void ok(String url, byte[] body) {
			this.responses.put(url, new Response(200, null, null, body));
		}

		void redirect(String url, String location) {
			this.responses.put(url, new Response(302, location, null, new byte[0]));
		}

		void missing(String url) {
			this.responses.put(url, new Response(404, null, null, new byte[0]));
		}

		@Override
		public Response get(URI uri, int maxBytes) {
			this.requested.add(uri.toString());
			Response response = this.responses.getOrDefault(uri.toString(), new Response(404, null, null, new byte[0]));
			byte[] body = response.body();
			if (body.length > maxBytes + 1) {
				body = java.util.Arrays.copyOf(body, maxBytes + 1);
			}
			return new Response(response.status(), response.location(), response.contentType(), body);
		}

	}

}
