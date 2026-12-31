package ma.atlaswings.backoffice.booking;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.booking.BookingPricing.ExtraLine;
import ma.atlaswings.backoffice.booking.BookingPricing.PeopleLine;
import ma.atlaswings.backoffice.product.ProductRequest.Payment;
import tools.jackson.databind.JsonNode;

/** What the Bookings API answers. Money: EUR. See the API contract (design/bookings/api-contract.md). */
public final class BookingResponse {

	private BookingResponse() {
	}

	public record Ref(UUID id, String name) {
	}

	public record FleetRef(UUID id, String name, String fleetType) {
	}

	public record ProductRef(UUID id, String name, String mainImageUrl) {
	}

	public record PeopleCount(String code, String label, int count) {
	}

	/**
	 * One row of the list.
	 * @param seen false = nobody opened it yet (the amber dot)
	 * @param locked trip day + 1 passed: read only
	 * @param toCheck still NEW after the trip date (not locked)
	 * @param transfer true for a transfer form booking (owner, 2026-12-31: the details skeleton keeps the map's place)
	 */
	public record Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
			LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
			List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
			String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod, String promoCode,
			String paymentCardBrand, String paymentLast4, Ref paymentRecordedBy, boolean pickupLater,
			boolean startsNextDay, String scheduleMode,
			List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows, GuideCopy guide,
			boolean transfer) {

		/** Without the transfer flag (false). */
		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod, String promoCode,
				String paymentCardBrand, String paymentLast4, Ref paymentRecordedBy, boolean pickupLater,
				boolean startsNextDay, String scheduleMode,
				List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows, GuideCopy guide) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck,
					paymentMethod, promoCode, paymentCardBrand, paymentLast4, paymentRecordedBy, pickupLater,
					startsNextDay, scheduleMode, scheduleWindows, guide, false);
		}

		/** Without the guide (owner, 2026-12-30: the booking's guide copy, as in the booking answer; null = none). */
		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod, String promoCode,
				String paymentCardBrand, String paymentLast4, Ref paymentRecordedBy, boolean pickupLater,
				boolean startsNextDay, String scheduleMode,
				List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck,
					paymentMethod, promoCode, paymentCardBrand, paymentLast4, paymentRecordedBy, pickupLater,
					startsNextDay, scheduleMode, scheduleWindows, null);
		}

		/** Without the next-day flag (owner, 2026-12-30: true = the start time is on the day after tripDate). */
		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod, String promoCode,
				String paymentCardBrand, String paymentLast4, Ref paymentRecordedBy, boolean pickupLater) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck,
					paymentMethod, promoCode, paymentCardBrand, paymentLast4, paymentRecordedBy, pickupLater, false, null,
					null);
		}

		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod, String promoCode,
				String paymentCardBrand, String paymentLast4, Ref paymentRecordedBy) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck,
					paymentMethod, promoCode, paymentCardBrand, paymentLast4, paymentRecordedBy, false);
		}

		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod, String promoCode) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck,
					paymentMethod, promoCode, null, null, null);
		}

		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck, String paymentMethod) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck,
					paymentMethod, null);
		}

		/** Without the payment method (batch 16b). */
		public Row(UUID id, String reference, Instant createdAt, ProductRef product, String optionName,
				LocalDate tripDate, String startTime, String customerName, String customerPhone, int peopleCount,
				List<PeopleCount> people, FleetRef assignedTo, String status, String paymentStatus, BigDecimal total,
				String currency, boolean seen, boolean locked, boolean toCheck) {
			this(id, reference, createdAt, product, optionName, tripDate, startTime, customerName, customerPhone,
					peopleCount, people, assignedTo, status, paymentStatus, total, currency, seen, locked, toCheck, null,
					null);
		}

	}

	/** @param counts per status (keys NEW...CANCELLED), plus "all" and "toCheck" */
	public record Page(List<Row> items, int page, int size, long totalItems, int totalPages, Map<String, Long> counts) {
	}

	public record ProductDetails(UUID id, String name, String mainImageUrl, List<String> categoryPath,
			boolean pickupAvailable) {
	}

	public record Customer(String fullName, String phone, String email) {
	}

	/** @param limit null = unlimited */
	public record SeatsThatDay(int taken, Integer limit) {
	}

	/**
	 * @param pickupPrice the pickup zone price (part of the total); null = no pickup zone
	 * @param guidePrice the added guide's price (part of the total); null = no paid guide
	 * @param dropoffPrice batch 13: the drop-off ring price (part of the total); null = no drop-off zone
	 */
	public record Price(List<PeopleLine> people, List<ExtraLine> extras, BigDecimal total, BigDecimal depositDue,
			BigDecimal amountPaid, BigDecimal leftToPay, Payment paymentRule, BigDecimal pickupPrice,
			BigDecimal guidePrice, BigDecimal dropoffPrice, PromoCopy promo, BigDecimal totalBeforePromo,
			List<BookingPricing.SafetyLine> safety, BigDecimal computedTotal, BigDecimal customTotal,
			BigDecimal customDeposit, Ref customPriceSetBy, Instant customPriceSetAt) {

		/** Without an agreed price (batch 20: computedTotal = what the lines give; customTotal = what staff agreed). */
		public Price(List<PeopleLine> people, List<ExtraLine> extras, BigDecimal total, BigDecimal depositDue,
				BigDecimal amountPaid, BigDecimal leftToPay, Payment paymentRule, BigDecimal pickupPrice,
				BigDecimal guidePrice, BigDecimal dropoffPrice, PromoCopy promo, BigDecimal totalBeforePromo,
				List<BookingPricing.SafetyLine> safety) {
			this(people, extras, total, depositDue, amountPaid, leftToPay, paymentRule, pickupPrice, guidePrice,
					dropoffPrice, promo, totalBeforePromo, safety, total, null, null, null, null);
		}

		/** Without safety items (batch 19). */
		public Price(List<PeopleLine> people, List<ExtraLine> extras, BigDecimal total, BigDecimal depositDue,
				BigDecimal amountPaid, BigDecimal leftToPay, Payment paymentRule, BigDecimal pickupPrice,
				BigDecimal guidePrice, BigDecimal dropoffPrice, PromoCopy promo, BigDecimal totalBeforePromo) {
			this(people, extras, total, depositDue, amountPaid, leftToPay, paymentRule, pickupPrice, guidePrice,
					dropoffPrice, promo, totalBeforePromo, List.of());
		}

		/** Without a promo (batch 17: promo = the code taken off; totalBeforePromo = total when none). */
		public Price(List<PeopleLine> people, List<ExtraLine> extras, BigDecimal total, BigDecimal depositDue,
				BigDecimal amountPaid, BigDecimal leftToPay, Payment paymentRule, BigDecimal pickupPrice,
				BigDecimal guidePrice, BigDecimal dropoffPrice) {
			this(people, extras, total, depositDue, amountPaid, leftToPay, paymentRule, pickupPrice, guidePrice,
					dropoffPrice, null, total);
		}

	}

	/**
	 * The guide copied on a booking (V35): an included guide, or one the customer added. A copy: a guide changed or
	 * turned off later doesn't change it.
	 * @param price per booking, part of the total; null when included
	 * @param id owner, 2026-12-30: the option's guide it was copied from (null on bookings from before)
	 * @param name null = the type's label ("Local guide"; null on bookings from before)
	 * @param extra null or the guide's extra ("Teaches you how to cook"), text only
	 */
	public record GuideCopy(String type, List<String> languages, String otherLanguage, boolean included,
			BigDecimal price, java.util.UUID id, String name, String extra) {

		/** Before 2026-12-30: no id, name or extra. */
		public GuideCopy(String type, List<String> languages, String otherLanguage, boolean included,
				BigDecimal price) {
			this(type, languages, otherLanguage, included, price, null, null, null);
		}

	}

	public record CancelInfo(String reason, String note, Instant at, Ref by) {
	}

	/** @param system true = done by the system (the lock job) */
	public record HistoryEntry(Instant at, String action, Ref actor, boolean system, JsonNode old,
			@com.fasterxml.jackson.annotation.JsonProperty("new") JsonNode newValue) {
	}

	/**
	 * The booking details (side panel). formDetails: only for source FORM (messaging app, language,
	 * the product name from the link, tracking, browser), else null. pickupZone: the pickup point,
	 * zone and price copied when booked (null = the option had no pickup zones). guide and dropoff:
	 * copies of the option's guide (included or added) and drop-off (null = none). optionPrivacy: the
	 * option's privacy when booked (private, shared, both; null = not set).
	 */
	public record Booking(UUID id, String reference, Instant createdAt, ProductDetails product, UUID optionId,
			String optionName, LocalDate tripDate, String startTime, int peopleCount, List<PeopleCount> people,
			int seats, SeatsThatDay seatsThatDay, String pickupAddress, String flight, Ref vehicleClass,
			String customerName, String customerPhone, Customer customer, Price price, BigDecimal total,
			String currency, String status, String paymentStatus,
			boolean paidBySystem, String source, Ref createdBy, Ref brand, Ref channel, FleetRef assignedTo,
			Instant assignedAt, String internalNote, CancelInfo cancel, boolean seen, boolean locked, Instant lockedAt,
			boolean toCheck, Instant updatedAt, Ref updatedBy, String cardText, List<String> warnings,
			tools.jackson.databind.JsonNode formDetails, List<HistoryEntry> history,
			ma.atlaswings.backoffice.product.PickupZones.Zone pickupZone, GuideCopy guide,
			ma.atlaswings.backoffice.product.ProductRequest.OptionDropoff dropoff, String optionPrivacy,
			tools.jackson.databind.JsonNode transfer, List<PaymentRecord> payments,
			ma.atlaswings.backoffice.payment.OnlinePaymentService.Link paymentLink,
			ma.atlaswings.backoffice.product.PickupZones.Zone dropoffZone, boolean pickupLater,
			ma.atlaswings.backoffice.billing.Billing.BookingDocs billing, boolean startsNextDay, String scheduleMode,
			List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows,
			String customerEmail) {

		/** Without the create answer's customerEmail (null: every answer but create). */
		public Booking(UUID id, String reference, Instant createdAt, ProductDetails product, UUID optionId,
				String optionName, LocalDate tripDate, String startTime, int peopleCount, List<PeopleCount> people,
				int seats, SeatsThatDay seatsThatDay, String pickupAddress, String flight, Ref vehicleClass,
				String customerName, String customerPhone, Customer customer, Price price, BigDecimal total,
				String currency, String status, String paymentStatus,
				boolean paidBySystem, String source, Ref createdBy, Ref brand, Ref channel, FleetRef assignedTo,
				Instant assignedAt, String internalNote, CancelInfo cancel, boolean seen, boolean locked, Instant lockedAt,
				boolean toCheck, Instant updatedAt, Ref updatedBy, String cardText, List<String> warnings,
				tools.jackson.databind.JsonNode formDetails, List<HistoryEntry> history,
				ma.atlaswings.backoffice.product.PickupZones.Zone pickupZone, GuideCopy guide,
				ma.atlaswings.backoffice.product.ProductRequest.OptionDropoff dropoff, String optionPrivacy,
				tools.jackson.databind.JsonNode transfer, List<PaymentRecord> payments,
				ma.atlaswings.backoffice.payment.OnlinePaymentService.Link paymentLink,
				ma.atlaswings.backoffice.product.PickupZones.Zone dropoffZone, boolean pickupLater,
				ma.atlaswings.backoffice.billing.Billing.BookingDocs billing, boolean startsNextDay, String scheduleMode,
				List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows) {
			this(id, reference, createdAt, product, optionId, optionName, tripDate, startTime, peopleCount, people, seats, seatsThatDay, pickupAddress, flight, vehicleClass, customerName, customerPhone, customer, price, total, currency, status, paymentStatus, paidBySystem, source, createdBy, brand, channel, assignedTo, assignedAt, internalNote, cancel, seen, locked, lockedAt, toCheck, updatedAt, updatedBy, cardText, warnings, formDetails, history, pickupZone, guide, dropoff, optionPrivacy, transfer, payments, paymentLink, dropoffZone, pickupLater, billing, startsNextDay, scheduleMode, scheduleWindows, null);
		}

		/**
		 * Owner, 2026-12-31: the create answer says what happened to the client's email: "queued" (sent after the save)
		 * or "no_address".
		 */
		public Booking withCustomerEmail(String value) {
			return new Booking(this.id, this.reference, this.createdAt, this.product, this.optionId, this.optionName, this.tripDate, this.startTime, this.peopleCount, this.people, this.seats, this.seatsThatDay, this.pickupAddress, this.flight, this.vehicleClass, this.customerName, this.customerPhone, this.customer, this.price, this.total, this.currency, this.status, this.paymentStatus, this.paidBySystem, this.source, this.createdBy, this.brand, this.channel, this.assignedTo, this.assignedAt, this.internalNote, this.cancel, this.seen, this.locked, this.lockedAt, this.toCheck, this.updatedAt, this.updatedBy, this.cardText, this.warnings, this.formDetails, this.history, this.pickupZone, this.guide, this.dropoff, this.optionPrivacy, this.transfer, this.payments, this.paymentLink, this.dropoffZone, this.pickupLater, this.billing, this.startsNextDay, this.scheduleMode, this.scheduleWindows, value);
		}


		/** When the trip starts, for the free-cancellation deadline: see {@link BookingResponse#tripStart}. */
		public java.time.LocalDateTime tripStart() {
			return BookingResponse.tripStart(this.tripDate, this.startTime, this.startsNextDay, this.scheduleMode,
					this.scheduleWindows);
		}

		/** The time as shown (owner, 2026-12-30): see {@link BookingResponse#timeText}. */
		public String timeText() {
			return BookingResponse.timeText(this.startTime, this.startsNextDay, this.scheduleMode, this.scheduleWindows);
		}

	}

	/**
	 * A booking's time as shown in texts (owner, 2026-12-30): "09:00"; "01:00 (next day)"; open = "Time slot: 18:00–03:00
	 * (next day)"; "No time" = null (only the date is shown). Old bookings (mode null) without a time: null here.
	 */
	public static String timeText(String startTime, boolean nextDay, String mode, List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> windows) {
		if (startTime != null && !startTime.isBlank()) {
			return nextDay ? startTime + " (next day)" : startTime;
		}
		if ("open".equals(mode) && windows != null && !windows.isEmpty()) {
			// Owner, 2026-12-30: "Time slot" (not "Open").
			return "Time slot: " + String.join(", ", windows.stream().map(BookingResponse::window).toList());
		}
		return null;
	}

	/**
	 * When a booking's trip starts (the free-cancellation deadline counts back from it; owner, 2026-12-30): the start
	 * time (the next day for a start after midnight); a time slot ("open") = its first window's start, as the booking
	 * form tells the client; "No time" and old bookings without a time = 00:00 of the trip date.
	 */
	public static java.time.LocalDateTime tripStart(java.time.LocalDate date, String startTime, boolean nextDay,
			String mode, List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> windows) {
		java.time.LocalTime at = java.time.LocalTime.MIDNIGHT;
		try {
			if (startTime != null && !startTime.isBlank()) {
				at = java.time.LocalTime.parse(startTime.strip());
			}
			else if ("open".equals(mode) && windows != null && !windows.isEmpty()) {
				at = java.time.LocalTime.parse(windows.stream()
					.map(ma.atlaswings.backoffice.product.ProductRequest.TimeWindow::from)
					.min(String::compareTo)
					.orElseThrow());
			}
		}
		catch (RuntimeException ex) {
			at = java.time.LocalTime.MIDNIGHT;
		}
		java.time.LocalDateTime start = date.atTime(at);
		return (nextDay && startTime != null && !startTime.isBlank()) ? start.plusDays(1) : start;
	}

	/** "18:00–03:00 (next day)" when it ends after midnight; "18:00–00:00" (ends at midnight) as it is. */
	public static String window(ma.atlaswings.backoffice.product.ProductRequest.TimeWindow w) {
		boolean nextDay = w.to().compareTo(w.from()) <= 0 && !"00:00".equals(w.to());
		return w.from() + "–" + w.to() + (nextDay ? " (next day)" : "");
	}

	/**
	 * An online payment or refund (batch 11).
	 * @param provider stripe
	 * @param kind payment or refund
	 * @param dashboardUrl the payment in the provider's dashboard, or null
	 * @param method batch 16b: CARD, GOOGLE_PAY, APPLE_PAY, LINK, PAYPAL, OTHER (stripe), or CARD, GOOGLE_PAY,
	 * APPLE_PAY, PAYPAL, CASH (provider "manual", entered in the back office); null = an older online payment (a card)
	 * @param cardBrand visa, mastercard… (cards and wallets), else null
	 * @param last4 the card's last 4 digits, else null
	 * @param recordedBy the staff user who entered a manual payment; null online
	 */
	public record PaymentRecord(UUID id, String provider, String kind, BigDecimal amount, String currency,
			Instant createdAt, String dashboardUrl, String method, String cardBrand, String last4, Ref recordedBy) {

		public PaymentRecord(UUID id, String provider, String kind, BigDecimal amount, String currency,
				Instant createdAt, String dashboardUrl) {
			this(id, provider, kind, amount, currency, createdAt, dashboardUrl, null, null, null, null);
		}

	}

	/**
	 * @param problems the reasons a save would give; empty = it can be saved
	 * @param warnings allowed, but show them (e.g. brand_stopped)
	 * @param seatsLeft null = unlimited
	 */
	public record Quote(boolean ok, List<String> problems, List<String> warnings, Price price, int seats, SeatsThatDay seatsThatDay,
			Integer seatsLeft, boolean dayOpen) {
	}

	public record TripRef(UUID bookingId, String reference, String startTime, String productName) {
	}

	public record FleetMember(UUID id, String name, String fleetType, String phone, List<TripRef> trips) {
	}

	public record Previous(UUID id, String name, String phone, String whatsappUrl) {
	}

	/**
	 * @param busy the fleet member has other trips that day (allowed)
	 * @param whatsappUrl the booking card for the new fleet member (null without a phone)
	 * @param previous reassign: the first fleet member, with a "no longer yours" link; else null
	 */
	public record Assignment(Booking booking, boolean busy, List<TripRef> busyTrips, String whatsappUrl,
			Previous previous) {
	}

	/** A trip for the FLEET user it is assigned to (read only). */
	public record Trip(UUID id, String reference, LocalDate tripDate, String startTime, String status,
			String productName, String optionName, List<PeopleCount> people, int peopleCount, String pickupAddress,
			String flight, String vehicleClass, String internalNote, Customer customer, BigDecimal leftToPay,
			String currency, boolean startsNextDay, String scheduleMode,
			List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> scheduleWindows) {
	}

}
