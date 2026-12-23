package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Batch 20: the price a staff member agreed with the client (bookings.custom_price). The booking's total is it.
 * @param deposit null = the booking's deposit rule on the agreed total
 * @param computedTotal what the lines give (after any promo), worked out again on each edit
 */
public record CustomPriceCopy(BigDecimal total, BigDecimal deposit, BigDecimal computedTotal, UUID setBy,
		String setByName, Instant setAt) {

	CustomPriceCopy withComputed(BigDecimal value) {
		return new CustomPriceCopy(this.total, this.deposit, value, this.setBy, this.setByName, this.setAt);
	}

	CustomPriceCopy setBy(UUID by, String name, Instant at) {
		return new CustomPriceCopy(this.total, this.deposit, this.computedTotal, by, name, at);
	}

}
