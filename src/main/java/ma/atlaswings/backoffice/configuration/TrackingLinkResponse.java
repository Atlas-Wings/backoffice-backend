package ma.atlaswings.backoffice.configuration;

import java.util.UUID;

/**
 * @param url the full link to copy
 * @param path the page, without the leading / ("" = home page)
 * @param campaign null when there is none
 */
public record TrackingLinkResponse(String url, BrandPart brand, ChannelPart channel, String path, String campaign) {

	public record BrandPart(UUID id, String publicId, String name, String websiteUrl) {
	}

	public record ChannelPart(UUID id, String name, String code) {
	}

}
