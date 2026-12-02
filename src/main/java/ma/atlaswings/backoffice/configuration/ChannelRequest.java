package ma.atlaswings.backoffice.configuration;

/**
 * Create or edit a channel (not Direct or SEO).
 * @param name required, 2 to 60 characters, unique (case does not matter)
 * @param code required, 1 to 24 of a-z, 0-9 and -, unique; used in tracking links
 * @param active left out: true (create) or unchanged (edit)
 */
public record ChannelRequest(String name, String code, Boolean active) {
}
