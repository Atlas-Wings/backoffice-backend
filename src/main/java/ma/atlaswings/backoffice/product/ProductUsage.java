package ma.atlaswings.backoffice.product;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

/**
 * How much each product is used: booking requests and reservations. They come with Module 4,
 * so every count is 0 until then; Module 4 fills these methods in. A request will copy the
 * product's prices, payment rule and extras when it is received (PRD-23, PRD-27), so changing
 * a product never changes requests already received.
 */
@Component
public class ProductUsage {

	/** Booking requests for this product (Module 4). A product with requests can't be deleted. */
	public long requestCount(UUID productId) {
		return 0;
	}

	/**
	 * Booking requests for this product per month of a year (January first, days in
	 * Africa/Casablanca), for the Requests chart of the list. Module 4 fills this in; zeros until
	 * then.
	 */
	public long[] requestsPerMonth(UUID productId, int year) {
		return new long[12];
	}

	/** Reservations and seats taken per day, from {@code from} to {@code to} included (Module 4). */
	public Map<LocalDate, Taken> taken(UUID productId, LocalDate from, LocalDate to) {
		return Map.of();
	}

	/** @param seats people counted in seats (infants only if the form settings say so) */
	public record Taken(int reservations, int seats) {
	}

}
