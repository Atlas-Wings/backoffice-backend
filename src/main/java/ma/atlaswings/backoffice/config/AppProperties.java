package ma.atlaswings.backoffice.config;

import java.nio.file.Path;
import java.time.Duration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * App settings bound from {@code app.*} (see application.yml and .env.example).
 *
 * @param baseUrl frontend address, used in email links (e.g. https://hub.atlaswings.ma)
 */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(@NotBlank String baseUrl, @Valid @NotNull Mail mail, @Valid @NotNull Bootstrap bootstrap,
		@Valid @NotNull Auth auth, @Valid @NotNull TwoFactor twoFactor) {

	public AppProperties {
		RequiredSetting.check("app.base-url (APP_BASE_URL)", baseUrl);
	}

	/**
	 * @param resendApiKey empty = emails are not sent (local dev: the link is logged)
	 * @param requireResend true in prod: the app does not start without a Resend key
	 */
	public record Mail(@NotBlank String from, String resendApiKey, boolean requireResend) {

		public Mail {
			RequiredSetting.check("app.mail.from (APP_MAIL_FROM)", from);
			RequiredSetting.check("app.mail.resend-api-key (RESEND_API_KEY)", resendApiKey);
		}

		public boolean hasResendApiKey() {
			return this.resendApiKey != null && !this.resendApiKey.isBlank();
		}

	}

	/**
	 * @param ownerEmail the first OWNER, created on startup when there is no OWNER
	 * @param passwordFile where its one-time password is written (once)
	 */
	public record Bootstrap(@NotBlank String ownerEmail, @NotNull Path passwordFile) {

		public Bootstrap {
			RequiredSetting.check("app.bootstrap.owner-email", ownerEmail);
			RequiredSetting.check("app.bootstrap.password-file", (passwordFile != null) ? passwordFile.toString() : null);
		}

	}

	/**
	 * @param maxFailedAttempts wrong passwords in a row before the account is locked
	 * @param lockTime how long a locked account stays locked
	 * @param resetTokenTtl how long a reset link works
	 * @param inviteTokenTtl how long an invite link works
	 * @param sessionMaxAge absolute session age (the idle time is
	 * server.servlet.session.timeout)
	 */
	public record Auth(@Min(1) int maxFailedAttempts, @NotNull Duration lockTime, @NotNull Duration resetTokenTtl,
			@NotNull Duration inviteTokenTtl,
			@NotNull Duration sessionMaxAge, @Min(1) int forgotPasswordMaxRequests,
			@NotNull Duration forgotPasswordWindow) {
	}


	/**
	 * @param encryptionKey AES key for TOTP secrets, base64 of 32 bytes (APP_TOTP_ENCRYPTION_KEY)
	 * @param requireEncryptionKey true in prod: the app does not start without the key
	 * @param issuer name shown in the authenticator app
	 * @param pendingTimeout how long a half-done login (password OK, code missing) lasts
	 */
	public record TwoFactor(String encryptionKey, boolean requireEncryptionKey, @NotBlank String issuer,
			@NotNull Duration pendingTimeout) {

		public TwoFactor {
			RequiredSetting.check("app.two-factor.encryption-key (APP_TOTP_ENCRYPTION_KEY)", encryptionKey);
		}

	}

}
