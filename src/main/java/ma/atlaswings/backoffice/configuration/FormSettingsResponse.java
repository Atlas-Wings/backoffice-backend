package ma.atlaswings.backoffice.configuration;

import java.time.Instant;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * The booking form settings.
 * @param version the settings format (1 today)
 * @param whatsappNote the note under the phone field: always shown, the text can change
 * @param updatedBy who saved last (null for the first default values)
 */
public record FormSettingsResponse(int version, FormSettingsService.FormSettings.WhatsappNote whatsappNote,
		Instant updatedAt, UserResponse.Inviter updatedBy) {
}
