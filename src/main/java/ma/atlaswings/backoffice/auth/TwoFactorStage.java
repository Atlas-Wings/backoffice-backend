package ma.atlaswings.backoffice.auth;

/** Where a half-done login is: password OK, the second step is missing. */
public enum TwoFactorStage {

	/** 2FA is set up: send a code (or a backup code) to POST /api/auth/2fa/verify. */
	VERIFY("2fa_required"),
	/** 2FA is required but not set up yet: POST /api/auth/2fa/setup, then /confirm. */
	SETUP("2fa_setup_required");

	private final String status;

	TwoFactorStage(String status) {
		this.status = status;
	}

	/** The {@code status} sent to the client. */
	public String status() {
		return this.status;
	}

	/** What a user must do after the right password. @return null = nothing, fully logged in */
	public static TwoFactorStage after(ma.atlaswings.backoffice.user.User user) {
		if (user.isTwoFactorEnabled()) {
			return VERIFY;
		}
		return user.isTwoFactorRequired() ? SETUP : null;
	}

}
