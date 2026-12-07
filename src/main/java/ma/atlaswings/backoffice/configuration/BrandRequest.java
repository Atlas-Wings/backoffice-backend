package ma.atlaswings.backoffice.configuration;

/**
 * Create or edit a brand. The Brand ID is made by the server and never changes. The logo is
 * not part of it: it is fetched live from the website (or uploaded).
 * @param name optional: left empty, it is read from the website (create) or kept (edit);
 * 2 to 60 characters, unique (case does not matter)
 * @param websiteUrl required, https only, domain only, unique; stored as https://host
 * @param active left out: true (create) or unchanged (edit)
 */
public record BrandRequest(String name, String websiteUrl, Boolean active) {
}
