package ma.atlaswings.backoffice.common;

/**
 * A short, human name for a browser User-Agent, like "Edge on Windows" or "Safari on
 * iPhone". Best effort: unknown parts become "Browser" or are left out. The raw
 * User-Agent is always returned too, so the frontend can show more.
 */
public final class Devices {

	private Devices() {
	}

	/** @return null when there is no User-Agent */
	public static String describe(String userAgent) {
		if (userAgent == null || userAgent.isBlank()) {
			return null;
		}
		String browser = browser(userAgent);
		String system = system(userAgent);
		return (system != null) ? browser + " on " + system : browser;
	}

	private static String browser(String ua) {
		if (ua.contains("Edg/") || ua.contains("EdgA/") || ua.contains("EdgiOS/")) {
			return "Edge";
		}
		if (ua.contains("OPR/") || ua.contains("Opera")) {
			return "Opera";
		}
		if (ua.contains("SamsungBrowser/")) {
			return "Samsung Internet";
		}
		if (ua.contains("Firefox/") || ua.contains("FxiOS/")) {
			return "Firefox";
		}
		if (ua.contains("Chrome/") || ua.contains("CriOS/")) {
			return "Chrome";
		}
		if (ua.contains("Safari/") && ua.contains("Version/")) {
			return "Safari";
		}
		return "Browser";
	}

	private static String system(String ua) {
		if (ua.contains("iPhone")) {
			return "iPhone";
		}
		if (ua.contains("iPad")) {
			return "iPad";
		}
		if (ua.contains("Android")) {
			return "Android";
		}
		if (ua.contains("Windows")) {
			return "Windows";
		}
		if (ua.contains("Mac OS X") || ua.contains("Macintosh")) {
			return "macOS";
		}
		if (ua.contains("CrOS")) {
			return "ChromeOS";
		}
		if (ua.contains("Linux")) {
			return "Linux";
		}
		return null;
	}

}
