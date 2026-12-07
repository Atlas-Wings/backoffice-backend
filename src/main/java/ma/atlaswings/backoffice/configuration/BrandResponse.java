package ma.atlaswings.backoffice.configuration;

import java.time.Instant;
import java.util.UUID;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * @param publicId the Brand ID, "brand_" + 8 letters/digits; never changes (CFG-09)
 * @param websiteUrl https://host
 * @param logoUrl where to load the logo (same-origin API path; the ?v= changes when the logo
 * may have changed). Always set: a logo fetched live from the website can only be known by
 * loading it, so show initials when it answers 404.
 * @param logoSource "upload" (an uploaded logo, stored) or "website" (fetched live, not stored)
 * @param requestCount requests from this brand (0 until Module 4); above 0 it can't be
 * deleted
 */
public record BrandResponse(UUID id, String publicId, String name, String websiteUrl, String logoUrl,
		String logoSource, boolean active, long requestCount, Instant createdAt, Instant updatedAt,
		UserResponse.Inviter updatedBy) {
}
