package ma.atlaswings.backoffice.configuration;

import java.util.UUID;

/**
 * Create or edit a category or a sub-category.
 * @param parentId create only: any category's id to make a sub-category (left out: a top-level
 * category). To move one later: PUT /api/config/categories/{id}/move
 * @param name required, 2 to 60 characters, unique inside its parent (case does not matter)
 * @param description the short line, optional, 200 characters at most
 * @param displayOrder 1 or more; left out: last (create) or unchanged (edit)
 * @param bookingFormKey optional, 60 characters at most
 * @param active left out: true (create) or unchanged (edit)
 */
public record CategoryRequest(UUID parentId, String name, String description, Integer displayOrder,
		String bookingFormKey, Boolean active) {
}
