package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.common.ApiException;

/**
 * Builds a tracking link (CFG-14). Pure: no database, no clock.
 * <p>
 * Format (default, the owner can change it): {@code https://{site}/{path}?utm_source={channel
 * code}&utm_medium={channel code}&utm_campaign={campaign}&aw_brand={brand ID}}.
 * {@code utm_campaign} is left out when there is no campaign. Every value comes from a small
 * alphabet, so nothing needs URL encoding.
 */
public final class TrackingLinks {

	/** Path on the brand's website: letters, digits and {@code - . _ ~ / %}. */
	static final Pattern PATH = Pattern.compile("[A-Za-z0-9._~%/-]{0,200}");

	static final Pattern CAMPAIGN = Pattern.compile("[a-z0-9-]{1,60}");

	private TrackingLinks() {
	}

	/**
	 * @param websiteUrl the brand's https://host
	 * @param path page on the site; null or empty = the home page; a leading / is optional
	 * @param campaign optional: 1 to 60 of a-z, 0-9 and -
	 * @throws ApiException 400 {@code invalid_path} or {@code invalid_campaign}
	 */
	public static String build(String websiteUrl, String path, String channelCode, String campaign,
			String brandPublicId) {
		String page = normalizePath(path);
		String name = normalizeCampaign(campaign);
		StringBuilder url = new StringBuilder(websiteUrl).append('/').append(page);
		url.append("?utm_source=").append(channelCode).append("&utm_medium=").append(channelCode);
		if (name != null) {
			url.append("&utm_campaign=").append(name);
		}
		return url.append("&aw_brand=").append(brandPublicId).toString();
	}

	/** Without the leading /; "" for the home page. */
	static String normalizePath(String path) {
		if (path == null || path.isBlank()) {
			return "";
		}
		String page = path.trim();
		while (page.startsWith("/")) {
			page = page.substring(1);
		}
		if (!PATH.matcher(page).matches() || page.contains("//")) {
			throw ApiException.badRequest("invalid_path", "The page is not valid",
					List.of("path: letters, digits and - . _ ~ / % only (no ? or #), 200 characters at most"));
		}
		return page;
	}

	/** null when there is none. */
	static String normalizeCampaign(String campaign) {
		if (campaign == null || campaign.isBlank()) {
			return null;
		}
		String name = campaign.trim();
		if (!CAMPAIGN.matcher(name).matches()) {
			throw ApiException.badRequest("invalid_campaign", "The campaign name is not valid",
					List.of("campaign: 1 to 60 small letters, digits or -"));
		}
		return name;
	}

}
