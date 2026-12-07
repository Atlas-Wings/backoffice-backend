package ma.atlaswings.backoffice.configuration;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * A category, or a sub-category.
 * @param parentId null for a top-level category
 * @param displayOrder the place inside its parent (or among the top-level ones), 1 first
 * @param active its own switch
 * @param visible shown on the forms: active, and every category above it is active too
 * @param bookingFormKey which booking form it uses (free text until CFG-07 is confirmed)
 * @param productCount products in it (0 until Module 3). Categories are never deleted, only
 * deactivated
 * @param updatedBy who changed it last (null if unknown)
 * @param children its sub-categories in order, each with their own children (any depth)
 */
public record CategoryResponse(UUID id, UUID parentId, String name, String description, int displayOrder,
		boolean active, boolean visible, String bookingFormKey, long productCount, Instant createdAt,
		Instant updatedAt, UserResponse.Inviter updatedBy, List<CategoryResponse> children) {
}
