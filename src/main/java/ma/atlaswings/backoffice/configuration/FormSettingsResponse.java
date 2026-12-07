package ma.atlaswings.backoffice.configuration;

import java.time.Instant;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * The booking form settings (see {@link FormSettingsService.FormSettings}).
 * @param version the settings format (2 today)
 * @param updatedBy who saved last (null for the first default values)
 */
public record FormSettingsResponse(int version, FormSettingsService.FormSettings.Dates dates,
		FormSettingsService.FormSettings.Tickets tickets, FormSettingsService.FormSettings.Contact contact,
		FormSettingsService.FormSettings.Help help, Instant updatedAt, UserResponse.Inviter updatedBy) {
}
