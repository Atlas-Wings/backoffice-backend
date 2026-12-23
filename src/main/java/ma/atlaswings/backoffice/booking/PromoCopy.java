package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * The promo code on a booking (batch 17), a copy: the code may change later. The booking's total is after it.
 * @param type percent or fixed
 * @param value 10 (%) or 5 (€)
 * @param discount taken off, in €
 * @param totalBeforePromo the total before it (after any lower day price)
 */
public record PromoCopy(UUID promoCodeId, String code, String type, BigDecimal value, BigDecimal discount,
		BigDecimal totalBeforePromo) {

	/**
	 * The same promo on a new total (a staff edit of the trip): percent again on it; fixed: the same €, at most the
	 * total. No new validity check.
	 */
	PromoCopy on(BigDecimal total) {
		BigDecimal before = total.setScale(2, RoundingMode.HALF_UP);
		BigDecimal off = "percent".equals(this.type)
				? before.multiply(this.value).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
				: this.value.setScale(2, RoundingMode.HALF_UP);
		off = off.min(before).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
		return new PromoCopy(this.promoCodeId, this.code, this.type, this.value, off, before);
	}

	/** "Promo SUMMER10 −10%" / "Promo RIAD5 −€5". */
	public String label() {
		return "Promo " + this.code + " −" + ("percent".equals(this.type)
				? this.value.stripTrailingZeros().toPlainString() + "%"
				: "€" + this.value.stripTrailingZeros().toPlainString());
	}

}
