package ma.atlaswings.backoffice.payment;

import java.util.Arrays;
import java.util.List;

/**
 * How a payment was made (batch 16b). Online (from Stripe's payment details): CARD, GOOGLE_PAY, APPLE_PAY, LINK,
 * PAYPAL (reserved), OTHER. By hand in the back office (owner, 2026-12-23: the forms' methods and cash): the values
 * with manual = true, i.e. CARD, GOOGLE_PAY, APPLE_PAY, PAYPAL, CASH. A new method = one more value.
 */
public enum PaymentMethod {

	CARD(true), GOOGLE_PAY(true), APPLE_PAY(true), LINK(false), PAYPAL(true), CASH(true), OTHER(false);

	private final boolean manual;

	PaymentMethod(boolean manual) {
		this.manual = manual;
	}

	/** Staff may enter it by hand. */
	public boolean manual() {
		return this.manual;
	}

	/** The methods staff may choose, in order (for the error text). */
	public static List<String> manualCodes() {
		return Arrays.stream(values()).filter(PaymentMethod::manual).map(Enum::name).toList();
	}

	/** A staff choice, or null when it is not one. */
	public static PaymentMethod manualOf(String code) {
		if (code == null) {
			return null;
		}
		for (PaymentMethod m : values()) {
			if (m.manual && m.name().equalsIgnoreCase(code.strip())) {
				return m;
			}
		}
		return null;
	}

	/**
	 * Stripe's payment method details: type "card" with wallet google_pay / apple_pay (a wallet pays with a card),
	 * "link", "paypal"; anything else OTHER.
	 */
	public static PaymentMethod fromStripe(String type, String walletType) {
		if ("card".equals(type)) {
			if ("google_pay".equals(walletType)) {
				return GOOGLE_PAY;
			}
			if ("apple_pay".equals(walletType)) {
				return APPLE_PAY;
			}
			if ("link".equals(walletType)) {
				return LINK;
			}
			return CARD;
		}
		if ("link".equals(type)) {
			return LINK;
		}
		if ("paypal".equals(type)) {
			return PAYPAL;
		}
		return OTHER;
	}

}
