package ma.atlaswings.backoffice.product;

import java.time.LocalDate;
import java.util.UUID;

import ma.atlaswings.backoffice.product.ProductCalendarService.PriceChange;

import org.springframework.stereotype.Component;

/**
 * The hook for Module 5 (Calendar quick functions, CAL-09..19): "stop reservations" and "raise
 * the price" for all products, a category, a brand or a product. Module 5 is not built yet, so no
 * day is stopped and no rule changes a price. Price order (owner): the Module 5 rule first (the
 * newest one wins, no stacking), then the product day override on top.
 */
@Component
public class CalendarRules {

	/** The newest Module 5 price rule for this product and day, or null. */
	public PriceChange priceRule(UUID productId, LocalDate date) {
		return null;
	}

	/** True when a Module 5 rule stops reservations for this product and day. */
	public boolean stopped(UUID productId, LocalDate date) {
		return false;
	}

}
