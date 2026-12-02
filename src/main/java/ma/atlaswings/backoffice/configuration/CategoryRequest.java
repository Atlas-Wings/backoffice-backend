package ma.atlaswings.backoffice.configuration;

/**
 * Create or edit a category.
 * @param name required, 2 to 60 characters, unique (case does not matter)
 * @param description optional, 200 characters at most
 * @param displayOrder 1 or more; left out: last (create) or unchanged (edit)
 * @param bookingFormKey optional, 60 characters at most
 * @param active left out: true (create) or unchanged (edit)
 */
public record CategoryRequest(String name, String description, Integer displayOrder, String bookingFormKey,
		Boolean active) {
}
