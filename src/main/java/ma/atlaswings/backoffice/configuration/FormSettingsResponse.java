package ma.atlaswings.backoffice.configuration;

import java.time.Instant;

import ma.atlaswings.backoffice.user.UserResponse;

/**
 * The booking form settings (see {@link FormSettingsService.FormSettings}).
 * @param version the settings format (3 today)
 * @param onlinePaymentAvailable read only: payment.onlineEnabled and Stripe set on the server (batch 11)
 * @param updatedBy who saved last (null for the first default values)
 */
public record FormSettingsResponse(int version, FormSettingsService.FormSettings.Dates dates,
		FormSettingsService.FormSettings.Tickets tickets, FormSettingsService.FormSettings.Contact contact,
		FormSettingsService.FormSettings.Help help, FormSettingsService.FormSettings.PaymentSettings payment,
		boolean onlinePaymentAvailable, Instant updatedAt, UserResponse.Inviter updatedBy,
		FormSettingsService.FormSettings.Appearance appearance) {

	public FormSettingsResponse(int version, FormSettingsService.FormSettings.Dates dates,
			FormSettingsService.FormSettings.Tickets tickets, FormSettingsService.FormSettings.Contact contact,
			FormSettingsService.FormSettings.Help help, FormSettingsService.FormSettings.PaymentSettings payment,
			boolean onlinePaymentAvailable, Instant updatedAt, UserResponse.Inviter updatedBy) {
		this(version, dates, tickets, contact, help, payment, onlinePaymentAvailable, updatedAt, updatedBy,
				FormSettingsService.FormSettings.Appearance.DEFAULT);
	}

}
