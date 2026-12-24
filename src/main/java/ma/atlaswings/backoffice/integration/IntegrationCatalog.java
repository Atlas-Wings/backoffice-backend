package ma.atlaswings.backoffice.integration;

import java.util.List;
import java.util.Optional;

/**
 * The services whose keys the owner keeps in Settings › Integrations (design/batch-15/integrations-contract.md).
 * A new service = one more entry here (and, if it can be tested online, a case in {@link KeyChecker}).
 */
public final class IntegrationCatalog {

	private IntegrationCatalog() {
	}

	/**
	 * @param secret false for keys made to be public (Stripe publishable, Maps browser, Turnstile site key) or ids
	 * @param prefixes the value must start with one of these (empty = any)
	 * @param prefixHelp the error when it doesn't (or doesn't match pattern)
	 * @param pattern the whole value must match (null = any)
	 * @param showFull an id, not a key: the API shows the whole value
	 */
	public record Kind(String kind, String label, boolean secret, List<String> prefixes, String prefixHelp,
			String pattern, boolean showFull) {

		Kind(String kind, String label, boolean secret, List<String> prefixes, String prefixHelp) {
			this(kind, label, secret, prefixes, prefixHelp, null, false);
		}

	}

	/**
	 * @param website where its logo is found (fetched live, like a brand's website logo; nothing stored)
	 * @param slotted one Test and one Live slot and a Test | Live switch (batch 24); false = a list of named keys, one
	 * on per kind (Google Maps)
	 * @param defaultSlot the active slot before anyone switches
	 * @param required the kinds a slot needs before it can be the active one
	 */
	public record Service(String service, String label, String website, List<Kind> kinds, boolean slotted,
			String defaultSlot, List<String> required) {

		Service(String service, String label, String website, List<Kind> kinds) {
			this(service, label, website, kinds, false, null, List.of());
		}

		Service(String service, String label, String website, List<Kind> kinds, String defaultSlot,
				List<String> required) {
			this(service, label, website, kinds, true, defaultSlot, required);
		}

		public Optional<Kind> kind(String code) {
			return this.kinds.stream().filter((k) -> k.kind().equals(code)).findFirst();
		}

	}

	public static final String TEST = "test";

	public static final String LIVE = "live";

	/** In the page's order (batch 24): Stripe, Resend, Turnstile, Google Maps, WhatsApp. */
	public static final List<Service> SERVICES = List.of(
			new Service("stripe", "Stripe", "https://stripe.com", List.of(
					new Kind("secret_key", "Secret key", true, List.of("sk_test_", "sk_live_", "rk_test_", "rk_live_"),
							"a Stripe secret key starts with sk_test_, sk_live_, rk_test_ or rk_live_"),
					new Kind("webhook_secret", "Webhook secret", true, List.of("whsec_"),
							"a Stripe webhook secret starts with whsec_"),
					new Kind("publishable_key", "Publishable key", false, List.of("pk_test_", "pk_live_"),
							"a Stripe publishable key starts with pk_test_ or pk_live_")),
					TEST, List.of("secret_key", "publishable_key")),
			new Service("resend", "Resend", "https://resend.com", List.of(
					new Kind("api_key", "API key", true, List.of("re_"), "a Resend API key starts with re_")),
					LIVE, List.of("api_key")),
			new Service("turnstile", "Cloudflare Turnstile", "https://www.cloudflare.com", List.of(
					new Kind("site_key", "Site key", false, List.of(), null),
					new Kind("secret_key", "Secret key", true, List.of(), null)),
					LIVE, List.of("site_key", "secret_key")),
			new Service("maps", "Google Maps", "https://maps.google.com", List.of(
					new Kind("browser_key", "Browser key", false, List.of("AIza"), "a Google API key starts with AIza"),
					new Kind("server_key", "Server key", true, List.of("AIza"), "a Google API key starts with AIza"))),
			// WhatsApp Business (Cloud API, owner 2026-12-22): kept and tested only; nothing sends yet.
			new Service("whatsapp", "WhatsApp Business", "https://www.whatsapp.com", List.of(
					new Kind("access_token", "Access token", true, List.of("EAA"),
							"a WhatsApp access token starts with EAA"),
					new Kind("app_secret", "App secret", true, List.of(), "an app secret is 32 letters a-f and digits",
							"[0-9a-fA-F]{32}", false),
					new Kind("phone_number_id", "Phone number ID", false, List.of(), "a phone number ID is digits only",
							"[0-9]{8,25}", true),
					new Kind("business_account_id", "WhatsApp Business Account ID", false, List.of(),
							"a WhatsApp Business Account ID is digits only", "[0-9]{8,25}", true)),
					LIVE, List.of("access_token", "app_secret", "phone_number_id", "business_account_id")));

	public static Optional<Service> service(String code) {
		return SERVICES.stream().filter((s) -> s.service().equals(code)).findFirst();
	}

	/**
	 * Why this value can't go in this slot, or null: a Stripe secret or publishable key must be of the slot's mode
	 * (sk_test_ in Test, sk_live_ in Live).
	 */
	public static String slotProblem(String service, String kind, String slot, String value) {
		String mode = mode(service, kind, value);
		if (mode == null || mode.equals(slot)) {
			return null;
		}
		String prefixes = "secret_key".equals(kind) ? "sk_" + slot + "_ or rk_" + slot + "_" : "pk_" + slot + "_";
		return "the " + (TEST.equals(slot) ? "Test" : "Live") + " slot needs a " + slot + " key (" + prefixes + ")";
	}

	/** Stripe secret and publishable keys: "test" or "live" from the prefix; else null. */
	public static String mode(String service, String kind, String value) {
		if (!"stripe".equals(service) || value == null
				|| !("secret_key".equals(kind) || "publishable_key".equals(kind))) {
			return null;
		}
		return value.contains("_live_") ? "live" : "test";
	}

}
