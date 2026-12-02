package ma.atlaswings.backoffice.configuration;

import java.time.Instant;
import java.util.UUID;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * @param publicId the Brand ID, "brand_" + 8 letters/digits; never changes (CFG-09)
 * @param websiteUrl https://host
 * @param logoUrl where to load the logo (same-origin API path, changes when the logo
 * changes), or null when there is none
 * @param requestCount requests from this brand (0 until Module 4); above 0 it can't be
 * deleted
 */
public record BrandResponse(UUID id, String publicId, String name, String websiteUrl, String logoUrl, boolean active,
		long requestCount, Instant createdAt, Instant updatedAt, UserResponse.Inviter updatedBy) {
}
