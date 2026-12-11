package ma.atlaswings.backoffice.turnstile;

/** Asks Cloudflare whether a Turnstile token is good (siteverify). Tests use a fake. */
public interface TurnstileClient {

	/**
	 * @return Cloudflare's {@code success}
	 * @throws RuntimeException when Cloudflare can't be reached or answers badly
	 */
	boolean verify(String secret, String token, String remoteIp);

}
