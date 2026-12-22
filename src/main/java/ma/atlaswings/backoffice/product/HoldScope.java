package ma.atlaswings.backoffice.product;

import java.util.function.Supplier;

/**
 * Batch 16: the spot hold of the customer making this request (the token sent with availability, the booking
 * request). Seat counts take every ACTIVE hold, except this one: the customer's own spots are free for them.
 */
public final class HoldScope {

	private static final ThreadLocal<String> MINE = new ThreadLocal<>();

	private HoldScope() {
	}

	/** Runs the work with this hold left out of the seat counts (null = every hold counts). */
	public static <T> T excluding(String token, Supplier<T> work) {
		String before = MINE.get();
		MINE.set((token != null && !token.isBlank()) ? token.strip() : null);
		try {
			return work.get();
		}
		finally {
			if (before != null) {
				MINE.set(before);
			}
			else {
				MINE.remove();
			}
		}
	}

	/** The token left out, or "" (no hold matches it). */
	public static String mine() {
		String token = MINE.get();
		return (token != null) ? token : "";
	}

	/** SQL: the seats of the ACTIVE holds of one option and day (params: product, option, date, now, mine). */
	public static final String SEATS_ONE_DAY = """
			SELECT coalesce(sum(seats), 0) FROM booking_holds
			WHERE product_id = ? AND option_id = ? AND trip_date = ? AND status = 'ACTIVE' AND expires_at > ?
			  AND token <> ?""";

}
