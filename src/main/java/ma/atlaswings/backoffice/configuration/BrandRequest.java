package ma.atlaswings.backoffice.configuration;

/**
 * Create or edit a brand. The Brand ID is made by the server and never changes.
 * @param name required, 2 to 60 characters, unique (case does not matter)
 * @param websiteUrl required, https only, domain only, unique; stored as https://host
 * @param active left out: true (create) or unchanged (edit)
 * @param logoPreviewToken optional: a token from POST /api/config/brands/logo-preview; its logo is
 * saved with the brand (left out: the logo does not change)
 */
public record BrandRequest(String name, String websiteUrl, Boolean active, String logoPreviewToken) {
}
