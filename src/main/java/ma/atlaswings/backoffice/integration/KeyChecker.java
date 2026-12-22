package ma.atlaswings.backoffice.integration;

/**
 * Tries a key with its service (Stripe, Resend, Google, Cloudflare). Tests use a fake: no network.
 */
public interface KeyChecker {

	/**
	 * @param message short, plain English, never the key
	 */
	record Result(boolean ok, String message) {
	}

	/**
	 * Never throws: a service that can't be reached is a failed test with a message.
	 * @param other the active value of another kind of the same service (WhatsApp: the token needs the phone
	 * number ID and back), or null
	 */
	Result check(String service, String kind, String value, java.util.function.Function<String, String> other);

}
