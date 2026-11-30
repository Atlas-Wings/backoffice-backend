package ma.atlaswings.backoffice.audit;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The browser's IP behind Vercel and Caddy: the first X-Forwarded-For address, plus the
 * direct peer (the proxy). The first address can be spoofed by a client that calls the
 * API directly, until the backend is only reachable through the proxy (BUGS #1).
 *
 * @param client first X-Forwarded-For address, or the peer when there is none
 * @param peer the direct TCP peer
 */
public record ClientIp(String client, String peer) {

	private static final int MAX_LENGTH = 45;

	public static ClientIp of(HttpServletRequest request) {
		String peer = cut(request.getRemoteAddr());
		String forwarded = request.getHeader("X-Forwarded-For");
		if (forwarded != null) {
			String first = forwarded.split(",", 2)[0].trim();
			if (looksLikeIp(first)) {
				return new ClientIp(first, peer);
			}
		}
		return new ClientIp(peer, peer);
	}

	/** IPv4 or IPv6 characters only (no ports, no names). */
	private static boolean looksLikeIp(String value) {
		return !value.isEmpty() && value.length() <= MAX_LENGTH && value.matches("[0-9A-Fa-f:.]+");
	}

	private static String cut(String value) {
		return (value != null && value.length() > MAX_LENGTH) ? value.substring(0, MAX_LENGTH) : value;
	}

}
