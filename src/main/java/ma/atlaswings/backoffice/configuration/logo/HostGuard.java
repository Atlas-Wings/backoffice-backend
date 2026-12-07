package ma.atlaswings.backoffice.configuration.logo;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/**
 * SSRF guard for the logo fetch: only https on port 443, and every address the host
 * resolves to must be a public one. Refused: loopback, private (10/8, 172.16/12,
 * 192.168/16), carrier NAT (100.64/10), link-local (169.254/16, also the cloud metadata
 * address 169.254.169.254), "this network" (0/8), multicast, broadcast, IPv6 loopback,
 * unique-local (fc00::/7), link-local (fe80::/10), and IPv4-mapped forms of all of these.
 */
public final class HostGuard {

	/** The reason given when the host has no DNS answer (the site is unreachable, not blocked). */
	public static final String UNKNOWN_HOST = "unknown host";

	private HostGuard() {
	}

	/** @throws BlockedException when the URL may not be fetched */
	public static InetAddress[] check(URI uri, HostResolver resolver) {
		if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())) {
			throw new BlockedException("https only");
		}
		String host = uri.getHost();
		if (host == null || host.isBlank()) {
			throw new BlockedException("no host");
		}
		if (uri.getPort() != -1 && uri.getPort() != 443) {
			throw new BlockedException("port 443 only");
		}
		if (uri.getUserInfo() != null) {
			throw new BlockedException("no user info");
		}
		String lower = host.toLowerCase(Locale.ROOT);
		if ("localhost".equals(lower) || lower.endsWith(".localhost") || lower.endsWith(".local")
				|| lower.endsWith(".internal")) {
			throw new BlockedException("local host name");
		}
		InetAddress[] addresses;
		try {
			addresses = resolver.resolve(host);
		}
		catch (Exception ex) {
			throw new BlockedException(UNKNOWN_HOST);
		}
		if (addresses == null || addresses.length == 0) {
			throw new BlockedException(UNKNOWN_HOST);
		}
		for (InetAddress address : addresses) {
			if (!isPublic(address)) {
				throw new BlockedException("not a public address");
			}
		}
		return addresses;
	}

	public static boolean isPublic(InetAddress address) {
		if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
				|| address.isSiteLocalAddress() || address.isMulticastAddress()) {
			return false;
		}
		byte[] bytes = address.getAddress();
		if (address instanceof Inet6Address) {
			// IPv4-mapped (::ffff:a.b.c.d) and IPv4-compatible (::a.b.c.d): check the IPv4 part.
			boolean mapped = true;
			for (int i = 0; i < 10; i++) {
				mapped &= bytes[i] == 0;
			}
			if (mapped && ((bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff) || (bytes[10] == 0 && bytes[11] == 0))) {
				return isPublicIpv4(new byte[] { bytes[12], bytes[13], bytes[14], bytes[15] });
			}
			int first = bytes[0] & 0xff;
			// fc00::/7 unique local, fe80::/10 link local (also caught above), 2001:db8::/32 docs.
			if ((first & 0xfe) == 0xfc || (first == 0xfe && (bytes[1] & 0xc0) == 0x80)) {
				return false;
			}
			return !(first == 0x20 && (bytes[1] & 0xff) == 0x01 && (bytes[2] & 0xff) == 0x0d && (bytes[3] & 0xff) == 0xb8);
		}
		if (address instanceof Inet4Address) {
			return isPublicIpv4(bytes);
		}
		return false;
	}

	private static boolean isPublicIpv4(byte[] bytes) {
		int a = bytes[0] & 0xff;
		int b = bytes[1] & 0xff;
		if (a == 0 || a == 10 || a == 127 || a >= 224) {
			return false;
		}
		if (a == 100 && b >= 64 && b <= 127) {
			return false;
		}
		if (a == 169 && b == 254) {
			return false;
		}
		if (a == 172 && b >= 16 && b <= 31) {
			return false;
		}
		if (a == 192 && b == 168) {
			return false;
		}
		// 192.0.0.0/24 (IETF), 198.18.0.0/15 (benchmarks).
		return !((a == 192 && b == 0 && (bytes[2] & 0xff) == 0) || (a == 198 && (b == 18 || b == 19)));
	}

	/** The URL may not be fetched (SSRF guard). */
	public static class BlockedException extends RuntimeException {

		public BlockedException(String reason) {
			super(reason);
		}

	}

}
