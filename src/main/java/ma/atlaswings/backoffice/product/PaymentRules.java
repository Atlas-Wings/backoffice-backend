package ma.atlaswings.backoffice.product;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import ma.atlaswings.backoffice.product.ProductRequest.Payment;

/**
 * Payment rules (deposit): a product's, the form settings' default, the transfer form's (batch 11). depositType
 * none (no deposit: no online payment, "Send request"), fixed (EUR), percent (1..100), or default (use the form
 * settings' rule; products and the transfer form only).
 */
public final class PaymentRules {

	public static final String DEFAULT = "default";

	/** No deposit and full payment allowed. */
	public static final Payment NONE = new Payment("none", null, true);

	/** "Use the default" (what new products get). */
	public static final Payment USE_DEFAULT = new Payment(DEFAULT, null, null);

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	private static final BigDecimal MONEY_MAX = new BigDecimal("1000000");

	private PaymentRules() {
	}

	/**
	 * Checks and cleans a rule. Reasons are "<prefix>.depositType: ..." / "<prefix>.depositValue: ...".
	 * @param allowDefault true for products and the transfer form ("default" = the form settings' rule)
	 */
	public static Payment check(Payment value, String prefix, boolean allowDefault, List<String> reasons) {
		if (value == null) {
			return allowDefault ? USE_DEFAULT : NONE;
		}
		String type = value.depositType();
		if (allowDefault && DEFAULT.equals(type)) {
			return USE_DEFAULT;
		}
		if (type == null || !List.of("none", "fixed", "percent").contains(type)) {
			reasons.add(prefix + ".depositType: one of " + (allowDefault ? "default, " : "") + "none, fixed, percent");
			return NONE;
		}
		boolean full = !Boolean.FALSE.equals(value.allowFullPayment());
		return switch (type) {
			case "fixed" -> {
				BigDecimal amount = value.depositValue();
				if (amount == null || amount.signum() <= 0 || amount.compareTo(MONEY_MAX) > 0
						|| amount.stripTrailingZeros().scale() > 2) {
					reasons.add(prefix + ".depositValue: more than 0, up to 1000000 EUR, 2 decimals at most");
					yield new Payment(type, null, full);
				}
				yield new Payment(type, amount.setScale(2, RoundingMode.UNNECESSARY), full);
			}
			case "percent" -> {
				BigDecimal percent = value.depositValue();
				if (percent == null || percent.compareTo(BigDecimal.ONE) < 0 || percent.compareTo(HUNDRED) > 0
						|| percent.stripTrailingZeros().scale() > 2) {
					reasons.add(prefix + ".depositValue: 1 to 100 (%)");
					yield new Payment(type, null, full);
				}
				yield new Payment(type, percent.setScale(2, RoundingMode.UNNECESSARY), full);
			}
			default -> NONE;
		};
	}

	/** The rule that applies: "default" (or null) = the form settings' rule. */
	public static Payment effective(Payment rule, Payment defaultRule) {
		if (rule == null || rule.depositType() == null || DEFAULT.equals(rule.depositType())) {
			return (defaultRule != null) ? defaultRule : NONE;
		}
		return rule;
	}

	/** The deposit to pay now for this total; null when the rule has no deposit (no online payment). */
	public static BigDecimal deposit(Payment effective, BigDecimal total) {
		if (effective == null || effective.depositValue() == null || "none".equals(effective.depositType())) {
			return null;
		}
		if ("fixed".equals(effective.depositType())) {
			return effective.depositValue().min(total).setScale(2, RoundingMode.HALF_UP);
		}
		return total.multiply(effective.depositValue()).divide(HUNDRED, 2, RoundingMode.HALF_UP).min(total);
	}

	/** The client may pay the whole total instead of the deposit. */
	public static boolean fullAllowed(Payment effective) {
		return effective != null && !Boolean.FALSE.equals(effective.allowFullPayment());
	}

}
