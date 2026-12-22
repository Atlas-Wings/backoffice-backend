package ma.atlaswings.backoffice;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import ma.atlaswings.backoffice.integration.KeyChecker;

/**
 * The key tests of Settings › Integrations without the network: a value containing "bad" fails, any other passes.
 * The values seen are kept (to check which key a test used).
 */
public class FakeKeyChecker implements KeyChecker {

	public final List<String> checked = new CopyOnWriteArrayList<>();

	public void reset() {
		this.checked.clear();
	}

	@Override
	public Result check(String service, String kind, String value,
			java.util.function.Function<String, String> other) {
		this.checked.add(service + "." + kind + "=" + value);
		// WhatsApp: the token and the phone number ID are tried together.
		if ("whatsapp".equals(service) && ("access_token".equals(kind) || "phone_number_id".equals(kind))) {
			String partner = other.apply("access_token".equals(kind) ? "phone_number_id" : "access_token");
			if (partner == null) {
				return new Result(false, "Add and turn on the other WhatsApp key first (fake).");
			}
			return new Result(true, "WhatsApp accepted it: +212 600 000 000 · Atlas Wings (fake)");
		}
		return value.contains("bad") ? new Result(false, "The service refused the key (fake).")
				: new Result(true, "The service accepted the key (fake).");
	}

}
