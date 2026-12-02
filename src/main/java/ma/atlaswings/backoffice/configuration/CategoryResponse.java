package ma.atlaswings.backoffice.configuration;

import java.time.Instant;
import java.util.UUID;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * @param bookingFormKey which booking form it uses (free text until CFG-07 is confirmed)
 * @param productCount products in it (0 until Module 3). Categories are never deleted, only
 * deactivated
 * @param updatedBy who changed it last (null if unknown)
 */
public record CategoryResponse(UUID id, String name, String description, int displayOrder, boolean active,
		String bookingFormKey, long productCount, Instant createdAt, Instant updatedAt,
		UserResponse.Inviter updatedBy) {
}
