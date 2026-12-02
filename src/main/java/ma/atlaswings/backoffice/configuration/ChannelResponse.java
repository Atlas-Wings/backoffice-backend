package ma.atlaswings.backoffice.configuration;

import java.time.Instant;
import java.util.UUID;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * @param builtIn Direct and SEO: can't be edited, deactivated or deleted
 * @param requestCount30d requests in the last 30 days (0 until Module 4)
 */
public record ChannelResponse(UUID id, String name, String code, boolean active, boolean builtIn,
		long requestCount30d, Instant createdAt, Instant updatedAt, UserResponse.Inviter updatedBy) {
}
