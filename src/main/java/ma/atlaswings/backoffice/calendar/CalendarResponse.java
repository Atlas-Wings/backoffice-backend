package ma.atlaswings.backoffice.calendar;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** What the Calendar API answers (Module 5). See design/calendar/api-contract.md. */
public final class CalendarResponse {

	private CalendarResponse() {
	}

	public record CalendarRange(LocalDate from, LocalDate to, LocalDate today, String currency, List<Day> days) {
	}

	/**
	 * @param busiest the option with the highest seats taken / limit (the top border); null = no seats taken
	 * @param fullProducts how many options are full that day
	 * @param products one line per option with seats taken (and every option of the filtered product)
	 * @param stopped a stop rule hits the day for the filtered scope
	 * @param raise the newest raise for the filtered scope, or null
	 * @param rules every rule on this day
	 */
	public record Day(LocalDate date, boolean past, int bookingCount, int peopleCount, Busiest busiest,
			int fullProducts, boolean stopped, Raise raise, List<RuleRef> rules, List<DayBooking> bookings,
			List<ProductSeats> products) {
	}

	/** The fullest option of the day (seats are per option since V34; unlimited options are left out). */
	public record Busiest(UUID productId, String productName, UUID optionId, String optionName, int seatsTaken,
			int seatsLimit, double ratio) {
	}

	/** The day's price rule. @param value signed: more than 0 = raise, less than 0 = lower (a promo) */
	public record Raise(UUID ruleId, String type, BigDecimal value) {
	}

	/** @param optionId OPTION only (batch 12) */
	public record RuleRef(UUID id, String kind, String scope, UUID optionId, String scopeName) {
	}

	public record FleetRef(UUID id, String name, String fleetType) {
	}

	/** @param startsNextDay / scheduleMode / scheduleWindows: as on the booking (option times, 2026-12-30) */
	public record DayBooking(UUID id, String reference, String startTime, String status, String paymentStatus,
			UUID productId, String productName, String optionName, int peopleCount, String customerName,
			FleetRef assignedTo, boolean startsNextDay, String scheduleMode,
			List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows) {
	}

	/**
	 * One option of a product on a day (seats are per option since V34).
	 * @param open bookings can be made (product on, the option's day active, not stopped)
	 * @param seatsLimit null = unlimited (never full)
	 */
	public record ProductSeats(UUID productId, String productName, UUID optionId, String optionName, int seatsTaken,
			Integer seatsLimit, boolean full, boolean open) {
	}

	public record Ref(UUID id, String name) {
	}

	/**
	 * @param type percent or amount (EUR)
	 * @param value signed, 2 decimals at most, not 0: more than 0 = raise (at most 1000% / 1000000 EUR),
	 * less than 0 = lower (percent: -100 at most; amount: the price is cut at 0 EUR)
	 */
	public record PriceChange(String type, BigDecimal value) {
	}

	/**
	 * @param scopeId the category, brand or product (OPTION: the product); null for ALL
	 * @param optionId OPTION only: the option of that product (batch 12)
	 * @param scopeName OPTION: "option name · product name"
	 * @param past the last day is before today
	 */
	public record Rule(UUID id, String kind, String scope, UUID scopeId, UUID optionId, String scopeName, LocalDate from,
			LocalDate to, PriceChange priceChange, String reason, Instant createdAt, Ref createdBy, boolean past) {
	}

	/**
	 * @param example RAISE: the adult price of the cheapest option of one product, normal → changed
	 * (raisedPrice is the changed price, lower too); else null
	 */
	public record RulePreview(long bookingsKept, long productsAffected, Example example) {
	}

	/** @param optionName OPTION: the option the price is from (batch 12); else null */
	public record Example(UUID productId, String productName, BigDecimal price, BigDecimal raisedPrice,
			String optionName) {
	}

	/**
	 * POST body (also the preview).
	 * @param scope ALL, CATEGORY, BRAND, PRODUCT or OPTION (batch 12: scopeId = the product + optionId)
	 */
	public record RuleInput(String kind, String scope, UUID scopeId, UUID optionId, String from, String to,
			PriceChange priceChange, String reason) {

		/** Before batch 12 (no option). */
		public RuleInput(String kind, String scope, UUID scopeId, String from, String to, PriceChange priceChange,
				String reason) {
			this(kind, scope, scopeId, null, from, to, priceChange, reason);
		}

	}

}
