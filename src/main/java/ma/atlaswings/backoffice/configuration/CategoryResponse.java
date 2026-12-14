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
 * @param bookingFormKey its own booking form; null on a sub-category = same as its main category (batch 9)
 * @param effectiveBookingFormKey the form it really uses: its own, else the nearest category above with one
 * @param productCount products in it (0 until Module 3). Categories are never deleted, only
 * deactivated
 * @param updatedBy who changed it last (null if unknown)
 * @param children its sub-categories in order, each with their own children (any depth)
 */
public record CategoryResponse(UUID id, UUID parentId, String name, String description, int displayOrder,
		boolean active, boolean visible, String bookingFormKey, String effectiveBookingFormKey, long productCount,
		Instant createdAt, Instant updatedAt, UserResponse.Inviter updatedBy, List<CategoryResponse> children) {
}
