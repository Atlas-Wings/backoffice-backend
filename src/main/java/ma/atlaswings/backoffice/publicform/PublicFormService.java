package ma.atlaswings.backoffice.publicform;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.booking.BookingInput;
import ma.atlaswings.backoffice.booking.BookingService;
import ma.atlaswings.backoffice.booking.BookingService.FormOutcome;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.common.Emails;
import ma.atlaswings.backoffice.common.PhoneNumbers;
import ma.atlaswings.backoffice.configuration.FormSettingsService;
import ma.atlaswings.backoffice.configuration.FormSettingsService.FormSettings;
import ma.atlaswings.backoffice.product.ProductCalendarService;
import ma.atlaswings.backoffice.product.ProductCalendarService.FormDay;
import ma.atlaswings.backoffice.product.OptionDefaults;
import ma.atlaswings.backoffice.product.PickupZones;
import ma.atlaswings.backoffice.product.ProductCatalog;
import ma.atlaswings.backoffice.product.ProductImageService;
import ma.atlaswings.backoffice.product.ProductRequest;
import ma.atlaswings.backoffice.product.ProductRequest.Option;
import ma.atlaswings.backoffice.product.ProductRequest.OptionPrice;
import ma.atlaswings.backoffice.product.ProductRequest.PeopleType;
import ma.atlaswings.backoffice.product.ProductService;
import ma.atlaswings.backoffice.publicform.PublicFormResponse.Availability;
import ma.atlaswings.backoffice.publicform.PublicFormResponse.Day;
import ma.atlaswings.backoffice.publicform.PublicFormResponse.OptionDay;
import ma.atlaswings.backoffice.publicform.PublicFormResponse.Form;
import ma.atlaswings.backoffice.publicform.PublicFormResponse.Ref;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The public booking form (book.atlaswings.ma), no login: the form (brand, settings, product),
 * the open days of a month, and sending a request (a NEW booking, source FORM). The same rules as
 * the back office: product and day switches, Module 5 stops (the brand's too), seats, day prices.
 * The price is always calculated here; the form never sends one.
 */
@Service
public class PublicFormService {

	private static final Logger logger = LoggerFactory.getLogger(PublicFormService.class);

	private static final Pattern DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

	private static final Pattern TIME = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");

	private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	private static final String REFERENCE_LETTERS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

	/** A send this soon after the form was ready is a bot. */
	static final Duration MIN_FILL_TIME = Duration.ofSeconds(3);

	private static final List<String> TRACKING_KEYS = List.of("utm_source", "utm_medium", "utm_campaign", "utm_term",
			"utm_content", "aw_ch", "firstSeenAt");

	private final JdbcTemplate jdbc;

	private final ProductCalendarService calendar;

	private final FormSettingsService formSettings;

	private final BookingService bookings;

	private final ProductImageService images;

	private final Clock clock;

	private final ZoneId zone;

	private final SecureRandom random = new SecureRandom();

	private final ma.atlaswings.backoffice.payment.OnlinePaymentService payments;

	private final RequestClaims claims;

	private final ma.atlaswings.backoffice.booking.BookingEmails bookingEmails;

	private final SpotHolds holds;

	/** Batch 21: the unfinished bookings. */
	private final BookingLeads leads;

	private final org.springframework.transaction.support.TransactionTemplate transactions;

	public PublicFormService(JdbcTemplate jdbc, ProductCalendarService calendar, FormSettingsService formSettings,
			BookingService bookings, ProductImageService images, Clock clock,
			@Value("${app.time-zone}") String timeZone, ma.atlaswings.backoffice.payment.OnlinePaymentService payments,
			RequestClaims claims, ma.atlaswings.backoffice.booking.BookingEmails bookingEmails, SpotHolds holds,
			org.springframework.transaction.PlatformTransactionManager transactions, BookingLeads leads,
			ma.atlaswings.backoffice.visits.VisitService visits) {
		this.visits = visits;
		this.holds = holds;
		this.leads = leads;
		this.transactions = new org.springframework.transaction.support.TransactionTemplate(transactions);
		this.bookingEmails = bookingEmails;
		this.payments = payments;
		this.claims = claims;
		this.jdbc = jdbc;
		this.images = images;
		this.calendar = calendar;
		this.formSettings = formSettings;
		this.bookings = bookings;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	// ---------------------------------------------------------------- GET form

	/** formSettings.payment: with the Stripe.js key and mode when the form can take cards (batch 14). */
	private PublicFormResponse.OnlinePayment onlinePayment(FormSettings settings) {
		boolean available = this.formSettings.bookingFormPaymentAvailable(settings);
		// Owner, 2026-12-31: the hold time is the only one; timeToPayMinutes stays for old open forms, = the hold time.
		return new PublicFormResponse.OnlinePayment(available, settings.payment().holdMinutes(),
				available ? this.formSettings.publishableKey() : null, available ? this.formSettings.paymentMode() : null,
				settings.payment().holdMinutes());
	}

	/**
	 * @throws PublicFormException 400 brand_required / product_required, 404 brand_not_found /
	 * product_not_found, 410 brand_inactive / product_inactive (product errors carry the brand)
	 */
	@Transactional(readOnly = true)
	public Form form(String brandParam, String productParam) {
		return form(brandParam, productParam, false);
	}

	/** The same data for the website catalog: shown even when the form is off (form-off contract). */
	@Transactional(readOnly = true)
	public Form catalogForm(String brandParam, String productParam) {
		return form(brandParam, productParam, true);
	}

	private Form form(String brandParam, String productParam, boolean evenIfOff) {
		BrandRow brand = brand(brandParam);
		Found found = product(productParam, brand, evenIfOff);
		FormSettings settings = this.formSettings.current();
		return new Form(brand.view(), new PublicFormResponse.Settings(settings.dates(), settings.tickets(),
				settings.contact(), settings.help(), FormSettingsService.MESSAGING_APPS,
				onlinePayment(settings), settings.appearance(), settings.guideFlagOnReceipt()),
				view(found, settings.tickets().infantsCountTowardMax(), imageUrl(found.id(), brand),
						destinations(found.id()), vehicleNames(), vehicleImages(), settings.payment().defaultRule(),
						settings.dates().minNoticeHours()));
	}

	/**
	 * The product's main image (no other image), with the same checks as {@link #form}.
	 * @throws PublicFormException the brand and product errors of {@link #form}, 404 image_not_found
	 */
	@Transactional(readOnly = true)
	public ProductImageService.Image mainImage(String productParam, String brandParam) {
		BrandRow brand = brand(brandParam);
		// The photo starts nothing: the catalog and an open page keep it when the form is off.
		Found found = product(productParam, brand, true);
		UUID imageId = this.images.mainImageId(found.id());
		if (imageId != null) {
			try {
				return this.images.read(found.id(), imageId);
			}
			catch (ApiException ex) {
				// The file is missing from the storage: like no image.
			}
		}
		throw new PublicFormException(HttpStatus.NOT_FOUND, "image_not_found", "This product has no image");
	}

	/** The public path of the main image; v changes when the main image changes (caches). */
	private String imageUrl(UUID productId, BrandRow brand) {
		UUID imageId = this.images.mainImageId(productId);
		return (imageId != null) ? "/api/public/products/" + productId + "/image?brand=" + brand.publicId() + "&v="
				+ imageId.toString().substring(0, 8) : null;
	}

	// ---------------------------------------------------------------- GET availability

	/**
	 * The days of one month: open, closed or full, and the day prices of the open days.
	 * @param month YYYY-MM, left out = this month; this month to the last bookable month
	 * @param brandParam optional: the brand's stops close days too
	 * @throws PublicFormException 400 invalid_month, and the brand and product errors of {@link #form}
	 */
	@Transactional(readOnly = true)
	/** Batch 16: the same, with the caller's own spot hold left out of the seat counts. */
	public Availability availability(String productParam, String month, String brandParam, String holdToken) {
		return ma.atlaswings.backoffice.product.HoldScope.excluding(holdToken,
				() -> availability(productParam, month, brandParam));
	}

	public Availability availability(String productParam, String month, String brandParam) {
		BrandRow brand = (blank(brandParam)) ? null : brand(brandParam);
		Found found = product(productParam, brand);
		FormSettings settings = this.formSettings.current();
		ZonedDateTime now = ZonedDateTime.now(this.clock.withZone(this.zone));
		LocalDate today = now.toLocalDate();
		LocalDate lastDay = today.plusMonths(settings.dates().maxMonthsAhead());
		YearMonth ym;
		try {
			ym = blank(month) ? YearMonth.from(today) : YearMonth.parse(month.strip());
		}
		catch (DateTimeParseException ex) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "invalid_month", "month: \"YYYY-MM\"");
		}
		if (ym.isBefore(YearMonth.from(today)) || ym.isAfter(YearMonth.from(lastDay))) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "invalid_month",
					"month: from " + YearMonth.from(today) + " to " + YearMonth.from(lastDay));
		}
		ProductRequest product = found.product();
		BigDecimal priceFrom = ProductService.priceFrom(product);
		UUID brandId = (brand != null) ? brand.id() : null;
		// Seats are per option (V34): each option has its own days; the day is open when one option is.
		Map<UUID, List<FormDay>> byOption = new LinkedHashMap<>();
		for (Option option : product.options()) {
			byOption.put(option.id(),
					this.calendar.formDays(found.id(), product, option, brandId, ym.atDay(1), ym.atEndOfMonth()));
		}
		List<Day> days = new ArrayList<>();
		int count = ym.lengthOfMonth();
		for (int i = 0; i < count; i++) {
			LocalDate date = ym.atDay(i + 1);
			boolean inRange = !date.isBefore(today) && !date.isAfter(lastDay);
			Map<UUID, OptionDay> optionDays = new LinkedHashMap<>();
			Map<UUID, Map<String, BigDecimal>> prices = new LinkedHashMap<>();
			FormDay priced = null;
			boolean anyFull = false;
			for (Option option : product.options()) {
				FormDay day = byOption.get(option.id()).get(i);
				int minSeats = Math.max(1, OptionDefaults.capacity(product, option).minPeople());
				// Owner, 2026-12-30: each option its own minimum notice (else the Form settings one).
				Instant earliest = now
					.plusHours(OptionDefaults.minNoticeHours(option, settings.dates().minNoticeHours()))
					.toInstant();
				boolean bookable = day.open() && inRange && hasTimeAfter(option, date, earliest);
				String status = !bookable ? "closed" : !day.hasSeats(minSeats) ? "full" : "open";
				// Unlimited (Update 3): open with seatsLeft null.
				optionDays.put(option.id(), new OptionDay(status, "open".equals(status) ? day.seatsLeft() : Integer.valueOf(0)));
				anyFull |= "full".equals(status);
				if ("open".equals(status)) {
					Map<String, BigDecimal> byType = new LinkedHashMap<>();
					for (OptionPrice price : option.prices()) {
						byType.put(price.peopleType(), day.price(price.price()));
					}
					// bySeat (batch 13): each range's seat price that day, keyed "vehicleClassId:from".
					if (OptionDefaults.byVehicle(product, option)) {
						for (ProductRequest.VehicleRow row : OptionDefaults.people(product, option).vehicles()) {
							// bySeat (batch 13) seat ranges; byVehicle (batch 18) people ranges, the whole vehicle.
							List<ProductRequest.SeatRange> ranges = (row.priceRanges() != null) ? row.priceRanges()
									: (row.seatRanges() != null) ? row.seatRanges() : List.<ProductRequest.SeatRange>of();
							for (ProductRequest.SeatRange range : ranges) {
								byType.put(row.vehicleClassId() + ":" + range.from(), day.price(range.price()));
							}
						}
					}
					// Travelers ranges (batch 15): each range's ticket price that day, keyed "traveler:from".
					List<ProductRequest.SeatRange> ticketRanges = OptionDefaults.people(product, option).priceRanges();
					if (ticketRanges != null) {
						for (ProductRequest.SeatRange range : ticketRanges) {
							byType.put(ProductCatalog.TRAVELER + ":" + range.from(), day.price(range.price()));
						}
					}
					prices.put(option.id(), byType);
					priced = (priced == null) ? day : priced;
				}
			}
			if (priced != null) {
				days.add(new Day(date, "open", (priceFrom != null) ? priced.price(priceFrom) : null, prices, optionDays));
			}
			else {
				days.add(new Day(date, anyFull ? "full" : "closed", null, null, optionDays));
			}
		}
		return new Availability(found.id().toString(), ym.toString(), today, ProductService.CURRENCY, days);
	}

	/** At least one start time of the option on that day is after the minimum notice (open: a window end). */
	private boolean hasTimeAfter(Option option, LocalDate date, Instant earliest) {
		if (OptionDefaults.noStartTime(option)) {
			// Open hours: the latest window end (the next day past midnight); no time: the end of the day.
			return !OptionDefaults.dayEnd(option, date).atZone(this.zone).toInstant().isBefore(earliest);
		}
		List<String> times = option.startTimes();
		for (String time : times) {
			if (!OptionDefaults.start(date, time, OptionDefaults.nextDay(option, time)).atZone(this.zone).toInstant()
				.isBefore(earliest)) {
				return true;
			}
		}
		return false;
	}

	// ---------------------------------------------------------------- POST request

	/**
	 * Checks and saves a request. A filled honeypot or a send under 3 s gets a reference that
	 * looks real, and nothing is saved.
	 * @throws PublicFormException 400 invalid_request {reasons: {field: code}}, and the brand and
	 * product errors of {@link #form}
	 */
	public PublicFormResponse.Created request(PublicRequest in) {
		return request(in, null).answer();
	}

	/** What POST /requests answers: a repeat (same Idempotency-Key, or the same request within 60 s) is 200. */
	public record Sent(PublicFormResponse.Created answer, boolean repeat) {
	}

	/**
	 * {@link #request(PublicRequest)} once per click: a request with the same Idempotency-Key (24 h), or without one
	 * the same request (all fields but startedAt, browser and channel) within 60 s, gets the first booking's answer (same
	 * reference, same checkout) and books nothing. Safe when both come at the same moment (V59).
	 * @throws PublicFormException 400 invalid_request {reasons: {idempotencyKey: invalid}}, 409 request_in_progress
	 */
	public Sent request(PublicRequest in, String idempotencyKey) {
		if (in == null) {
			throw PublicFormException.invalid(Map.of("body", "required"));
		}
		String spam = spam(in);
		if (spam != null) {
			logger.info("Public booking form: a request was dropped as spam ({})", spam);
			return new Sent(new PublicFormResponse.Created(fakeReference()), false);
		}
		RequestClaims.Claim claim = this.claims.claim(RequestClaims.keyOf(idempotencyKey, in));
		if (!claim.mine()) {
			logger.info("Public booking form: a repeated request got booking {} again", claim.answer().reference());
			return new Sent(claim.answer(), true);
		}
		PublicFormResponse.Created answer = null;
		try {
			answer = ma.atlaswings.backoffice.product.HoldScope.excluding(in.holdToken(), () -> book(in));
			this.claims.done(claim, answer);
			return new Sent(answer, false);
		}
		finally {
			if (answer == null) {
				this.claims.release(claim);
			}
		}
	}

	// ---------------------------------------------------------------- spot holds (batch 16)

	/**
	 * The time to pay after the Pay click at least. Owner (2026-12-22): none, the pay deadline is the hold's end
	 * (a card declined at the end: "Hold again"); a PaymentIntent still processing gets 5 more minutes (the job).
	 */
	static final java.time.Duration PAY_FLOOR = java.time.Duration.ZERO;

	private static java.time.Instant max(java.time.Instant a, java.time.Instant b) {
		return a.isAfter(b) ? a : b;
	}

	/** What POST /holds asks. */
	public record HoldRequest(String productId, String optionId, String date, String time,
			Map<String, Object> tickets, String replaceToken) {
	}

	/** 201: the new hold; seatsLeft after it (null = no daily limit). */
	public record HoldCreated(String token, java.time.Instant expiresAt, java.time.Instant serverNow, int holdMinutes,
			Integer seatsLeft) {
	}

	/** GET /holds/{token}. */
	public record HoldStatus(String status, java.time.Instant expiresAt, java.time.Instant serverNow) {
	}

	/**
	 * Holds the spots of a trip for holdMinutes (design/batch-16/spot-hold-contract.md). replaceToken (the
	 * customer's previous hold) is released in the same transaction, so its seats count for this one.
	 * @param visitor sha-256 of the IP and the browser
	 * @throws PublicFormException 400 invalid_request {reasons}, 409 not_enough {seatsLeft} / full, 429
	 * too_many_holds, and the brand and product errors of /form
	 */
	public HoldCreated hold(String brandParam, HoldRequest in, String visitor) {
		if (in == null) {
			throw PublicFormException.invalid(Map.of("body", "required"));
		}
		BrandRow brand = brand(brandParam);
		Found found = product(in.productId(), brand);
		ProductRequest product = found.product();
		FormSettings settings = this.formSettings.current();
		Map<String, String> reasons = new LinkedHashMap<>();
		Option option = option(product, in.optionId(), reasons);
		found.inactive(in.optionId(), reasons);
		When when = when(option, in.date(), in.time(), settings, reasons);
		Map<String, Integer> people = new LinkedHashMap<>();
		int counted = tickets(product, option, in.tickets(), settings, people, reasons);
		if (!reasons.isEmpty()) {
			throw PublicFormException.invalid(reasons);
		}
		java.time.Instant now = this.clock.instant();
		java.time.Instant expiresAt = now.plusSeconds(settings.payment().holdMinutes() * 60L)
			.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		return this.transactions.execute((tx) -> {
			this.holds.lockDay(found.id(), option.id(), when.date());
			if (!blank(in.replaceToken())) {
				this.holds.release(in.replaceToken());
			}
			if (this.holds.activeFor(visitor) >= SpotHolds.MAX_PER_VISITOR) {
				throw new PublicFormException(HttpStatus.TOO_MANY_REQUESTS, "too_many_holds",
						"You are already holding spots. Finish or release them first.");
			}
			FormDay day = this.calendar.formDays(found.id(), product, option, brand.id(), when.date(), when.date())
				.get(0);
			if (!day.open()) {
				throw PublicFormException.invalid(Map.of("date", "closed"));
			}
			Integer left = day.seatsLeft();
			if (left != null && left < counted) {
				throw (left == 0) ? new PublicFormException(HttpStatus.CONFLICT, "full", "This time is full")
						.with("seatsLeft", 0)
						: new PublicFormException(HttpStatus.CONFLICT, "not_enough", "Only " + left + " spots left")
							.with("seatsLeft", left);
			}
			String token = this.holds.create(brand.id(), found.id(), option.id(), when.date(), when.time(), people,
					counted, visitor, expiresAt);
			return new HoldCreated(token, expiresAt, now, settings.payment().holdMinutes(),
					(left != null) ? left - counted : null);
		});
	}

	// ---------------------------------------------------------------- batch 21: unfinished bookings

	/**
	 * What the form sends about an unfinished booking (all optional on an update).
	 * @param pickup zone, address or later
	 * @param step 2 (trip chosen) or 3 (filling the details)
	 */
	public record LeadRequest(String productId, String optionId, String date, String time,
			Map<String, Object> tickets, List<PublicRequest.Extra> extras, List<PublicRequest.Safety> safety,
			String pickup, java.math.BigDecimal estimatedTotal, String fullName, String email,
			PublicRequest.Phone phone, String language, Integer step, String vehicleClassId) {

		public LeadRequest(String productId, String optionId, String date, String time, Map<String, Object> tickets,
				List<PublicRequest.Extra> extras, List<PublicRequest.Safety> safety, String pickup,
				java.math.BigDecimal estimatedTotal, String fullName, String email, PublicRequest.Phone phone,
				String language, Integer step) {
			this(productId, optionId, date, time, tickets, extras, safety, pickup, estimatedTotal, fullName, email,
					phone, language, step, null);
		}

	}

	/** @param created false = the visitor's open lead for this product and day was updated (same token) */
	public record LeadSaved(String token, @com.fasterxml.jackson.annotation.JsonIgnore boolean created) {
	}

	/**
	 * Step 2 done: saves the trip (checked like a hold, no seat check). The visitor's open lead for the same product
	 * and day is updated instead.
	 * @throws PublicFormException 400 invalid_request {reasons}, the brand and product errors of /form
	 */
	public LeadSaved createLead(String brandParam, LeadRequest in, String visitor) {
		if (in == null) {
			throw PublicFormException.invalid(Map.of("body", "required"));
		}
		BrandRow brand = brand(brandParam);
		Map<String, String> reasons = new LinkedHashMap<>();
		BookingLeads.Values values = leadValues(brand, in, null, reasons);
		BookingLeads.Lead open = this.leads.openFor(visitor, values.productId(), values.date());
		if (open != null) {
			this.leads.update(open.id(), leadValues(brand, in, open, new LinkedHashMap<>()));
			return new LeadSaved(open.token(), false);
		}
		return new LeadSaved(this.leads.create(values, visitor), true);
	}

	/**
	 * Step 3: what was sent replaces what was stored (left out = kept). A converted lead: nothing changes.
	 * @throws PublicFormException 404 lead_not_found, 400 invalid_request {reasons}
	 */
	public void updateLead(String token, LeadRequest in) {
		BookingLeads.Lead lead = this.leads.find(token);
		if (lead == null) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "lead_not_found", "No such lead");
		}
		if (BookingLeads.CONVERTED.equals(lead.status()) || in == null) {
			return;
		}
		String publicId = this.jdbc.queryForList("SELECT public_id FROM brands WHERE id = ?", String.class,
				lead.brandId()).stream().findFirst().orElse(null);
		this.leads.update(lead.id(), leadValues(brand(publicId), in, lead, new LinkedHashMap<>()));
	}

	/** The lead's values: what was sent, else what was stored; everything checked. */
	private BookingLeads.Values leadValues(BrandRow brand, LeadRequest in, BookingLeads.Lead stored,
			Map<String, String> reasons) {
		String productId = (in.productId() != null || stored == null) ? in.productId() : stored.productId().toString();
		String optionId = (in.optionId() != null || stored == null) ? in.optionId() : stored.optionId().toString();
		String date = (in.date() != null || stored == null) ? in.date() : stored.date().toString();
		String time = (in.time() != null || stored == null) ? in.time() : stored.time();
		Map<String, Object> given = (in.tickets() != null || stored == null) ? in.tickets()
				: new LinkedHashMap<>(stored.tickets());
		Found found = product(productId, brand);
		ProductRequest product = found.product();
		FormSettings settings = this.formSettings.current();
		Option option = option(product, optionId, reasons);
		found.inactive(optionId, reasons);
		When when = (option != null) ? when(option, date, time, settings, reasons) : null;
		Map<String, Integer> people = new LinkedHashMap<>();
		if (option != null) {
			tickets(product, option, given, settings, people, reasons);
		}
		// The choices summary: replaced one by one when sent.
		Map<String, Object> choices = new LinkedHashMap<>((stored != null) ? stored.choices() : Map.of());
		if (in.extras() != null) {
			List<Map<String, Object>> extras = new ArrayList<>();
			for (PublicRequest.Extra e : in.extras()) {
				if (e == null || blank(e.id()) || e.id().length() > 64 || e.quantity() == null || e.quantity() < 1
						|| e.quantity() > 99) {
					reasons.putIfAbsent("extras", "invalid");
					continue;
				}
				// Batch 21 fix: the name at capture time (the add-on may be renamed or removed later).
				ProductRequest.Extra known = (product.extras() == null) ? null : product.extras()
					.stream()
					.filter((x) -> x.id() != null && x.id().toString().equals(e.id().strip()))
					.findFirst()
					.orElse(null);
				if (known == null) {
					reasons.putIfAbsent("extras", "invalid");
					continue;
				}
				extras.add(Map.of("id", e.id().strip(), "name", known.name(), "quantity", e.quantity()));
			}
			choices.put("extras", extras);
		}
		if (in.safety() != null) {
			List<Map<String, Object>> safety = new ArrayList<>();
			for (PublicRequest.Safety s : in.safety()) {
				if (s == null || s.kind() == null || !ma.atlaswings.backoffice.product.SafetyKinds.NAMES.containsKey(
						s.kind()) || s.quantity() == null || s.quantity() < 1
						|| s.quantity() > ma.atlaswings.backoffice.product.SafetyKinds.MAX_QUANTITY) {
					reasons.putIfAbsent("safety", "invalid");
					continue;
				}
				safety.add(Map.of("kind", s.kind(), "name", ma.atlaswings.backoffice.product.SafetyKinds.name(s.kind()),
						"quantity", s.quantity()));
			}
			choices.put("safety", safety);
		}
		if (in.pickup() != null) {
			if (!List.of("zone", "address", "later").contains(in.pickup())) {
				reasons.put("pickup", "invalid");
			}
			else {
				choices.put("pickup", in.pickup());
			}
		}
		if (in.vehicleClassId() != null) {
			UUID vehicleId = null;
			try {
				vehicleId = UUID.fromString(in.vehicleClassId().strip());
			}
			catch (IllegalArgumentException ex) {
				vehicleId = null;
			}
			String name = (vehicleId != null) ? vehicleNames().get(vehicleId) : null;
			if (name == null) {
				reasons.put("vehicleClassId", "invalid");
			}
			else {
				choices.put("vehicle", Map.of("vehicleClassId", vehicleId.toString(), "name", name));
			}
		}
		if (choices.size() > 4 || (in.extras() != null && in.extras().size() > 30)
				|| (in.safety() != null && in.safety().size() > 10)) {
			reasons.putIfAbsent("extras", "invalid");
		}
		java.math.BigDecimal total = (stored != null) ? stored.estimatedTotal() : null;
		if (in.estimatedTotal() != null) {
			if (in.estimatedTotal().signum() < 0 || in.estimatedTotal().compareTo(new java.math.BigDecimal("1000000")) > 0
					|| in.estimatedTotal().stripTrailingZeros().scale() > 2) {
				reasons.put("estimatedTotal", "invalid");
			}
			else {
				total = in.estimatedTotal().setScale(2, java.math.RoundingMode.HALF_UP);
			}
		}
		String fullName = (stored != null) ? stored.fullName() : null;
		if (in.fullName() != null) {
			String value = in.fullName().strip();
			if (value.isEmpty() || value.length() > 100) {
				reasons.put("fullName", "invalid");
			}
			else {
				fullName = value;
			}
		}
		String email = (stored != null) ? stored.email() : null;
		if (in.email() != null) {
			String value = in.email().strip();
			if (value.length() > 254 || !EMAIL.matcher(value).matches()) {
				reasons.put("email", "invalid");
			}
			else {
				email = value;
			}
		}
		String phone = (stored != null) ? stored.phone() : null;
		if (in.phone() != null) {
			String value = (in.phone().e164() != null) ? in.phone().e164().strip() : "";
			if (!value.matches("^\\+[1-9][0-9]{6,14}$")) {
				reasons.put("phone.e164", "invalid");
			}
			else {
				phone = value;
			}
		}
		String language = (stored != null) ? stored.language() : null;
		if (in.language() != null) {
			String value = in.language().strip();
			if (!value.matches("^[A-Za-z]{2,5}$")) {
				reasons.put("language", "invalid");
			}
			else {
				language = value.toLowerCase(Locale.ROOT);
			}
		}
		int step = (stored != null) ? stored.lastStep() : 2;
		if (in.step() != null) {
			if (in.step() != 2 && in.step() != 3) {
				reasons.put("step", "invalid");
			}
			else {
				step = in.step();
			}
		}
		if (!reasons.isEmpty()) {
			throw PublicFormException.invalid(reasons);
		}
		return new BookingLeads.Values(brand.id(), found.id(), option.id(), option.name(), when.date(), when.time(),
				people, choices, total, fullName, email, phone, language, step);
	}

	/** @throws PublicFormException 404 hold_not_found */
	public HoldStatus holdStatus(String token) {
		SpotHolds.Hold hold = this.holds.find(token);
		if (hold == null) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "hold_not_found", "No such hold");
		}
		java.time.Instant now = this.clock.instant();
		return new HoldStatus(hold.statusAt(now), hold.expiresAt(), now);
	}

	/** The customer leaves or changes their choice: the spots are free at once (unknown token: nothing). */
	public void releaseHold(String token) {
		this.holds.release(token);
	}

	/** A checked date and start time (null = open hours or an error in reasons). */
	private record When(LocalDate date, String time) {
	}

	/** The date and the start time of a request or a hold: reasons date / time as the booking form shows them. */
	private When when(Option option, String dateText, String timeText, FormSettings settings,
			Map<String, String> reasons) {
		ZonedDateTime now = ZonedDateTime.now(this.clock.withZone(this.zone));
		LocalDate today = now.toLocalDate();
		LocalDate date = null;
		if (blank(dateText)) {
			reasons.put("date", "required");
		}
		else {
			try {
				date = DATE.matcher(dateText.strip()).matches() ? LocalDate.parse(dateText.strip()) : null;
			}
			catch (DateTimeParseException ex) {
				date = null;
			}
			if (date == null) {
				reasons.put("date", "invalid");
			}
			else if (date.isBefore(today)) {
				reasons.put("date", "too_soon");
			}
			else if (date.isAfter(today.plusMonths(settings.dates().maxMonthsAhead()))) {
				reasons.put("date", "too_far");
			}
		}
		String time = blank(timeText) ? null : timeText.strip();
		boolean open = OptionDefaults.noStartTime(option);
		if (open) {
			// Open hours (batch 6) or no time (2026-12-30): no start time (a sent one is ignored); the notice counts
			// to the end of the latest window (the next day past midnight), or to the end of the day.
			time = null;
			if (date != null && !reasons.containsKey("date")
					&& OptionDefaults.dayEnd(option, date).atZone(this.zone)
						.isBefore(now.plusHours(OptionDefaults.minNoticeHours(option, settings.dates().minNoticeHours())))) {
				reasons.put("date", "too_soon");
			}
		}
		else if (time == null) {
			reasons.put("time", "required");
		}
		else if (!TIME.matcher(time).matches()) {
			reasons.put("time", "invalid");
		}
		else if (option != null && !option.startTimes().contains(time)) {
			reasons.put("time", "not_offered");
		}
		if (!open && date != null && !reasons.containsKey("date") && !reasons.containsKey("time")
				&& OptionDefaults.start(date, time, OptionDefaults.nextDay(option, time)).atZone(this.zone)
					.isBefore(now.plusHours(OptionDefaults.minNoticeHours(option, settings.dates().minNoticeHours())))) {
			reasons.put("date", "too_soon");
		}
		return new When(date, time);
	}

	private PublicFormResponse.Created book(PublicRequest in) {
		BrandRow brand = brand(in.brandId());
		// A hold made while the form was on still finishes until it ends (form-off contract); else off = refused.
		SpotHolds.Hold started = blank(in.holdToken()) ? null : this.holds.find(in.holdToken());
		Found found = product(in.productRef(), brand, started != null && started.activeAt(this.clock.instant()));
		ProductRequest product = found.product();
		FormSettings settings = this.formSettings.current();
		Map<String, String> reasons = new LinkedHashMap<>();

		// Option, date and time.
		Option option = option(product, in.optionId(), reasons);
		found.inactive(in.optionId(), reasons);
		When when = when(option, in.date(), in.time(), settings, reasons);
		LocalDate date = when.date();
		String time = when.time();

		// Tickets.
		Map<String, Integer> people = new LinkedHashMap<>();
		int counted = tickets(product, option, in.tickets(), settings, people, reasons);
		UUID vehicleClassId = vehicle(product, option, in.vehicleClassId(), people, reasons);

		// Batch 16: the spot hold must still be ACTIVE and be for this trip (its spots are the customer's).
		SpotHolds.Hold hold = null;
		if (!blank(in.holdToken())) {
			hold = this.holds.find(in.holdToken());
			if (hold == null || !hold.activeAt(this.clock.instant())) {
				throw new PublicFormException(HttpStatus.CONFLICT, "hold_expired",
						"Your time to book ran out. Hold your spot again.");
			}
			if (reasons.isEmpty() && (!hold.productId().equals(found.id()) || option == null
					|| !hold.optionId().equals(option.id()) || !hold.date().equals(date)
					|| !java.util.Objects.equals(hold.time(), time) || !hold.tickets().equals(people))) {
				throw new PublicFormException(HttpStatus.CONFLICT, "hold_mismatch",
						"Your choices changed after the spot was held. Hold your spot again.");
			}
		}

		// Contact.
		String fullName = blank(in.fullName()) ? null : in.fullName().strip().replaceAll("\\s+", " ");
		if (fullName == null || fullName.length() < 2) {
			reasons.put("fullName", "required");
		}
		else if (fullName.length() > 100) {
			reasons.put("fullName", "too_long");
		}
		String phone = (in.phone() == null || blank(in.phone().e164())) ? null : in.phone().e164().strip();
		if (phone == null) {
			reasons.put("phone", "required");
		}
		else if (PhoneNumbers.toE164(phone).isEmpty()) {
			reasons.put("phone", "invalid");
		}
		String email = blank(in.email()) ? null : Emails.normalize(in.email());
		if (email == null) {
			reasons.put("email", "required");
		}
		else if (email.length() > 254) {
			reasons.put("email", "too_long");
		}
		else if (!EMAIL.matcher(email).matches()) {
			reasons.put("email", "invalid");
		}
		String app = (in.messaging() != null && !blank(in.messaging().app()))
				? in.messaging().app().strip().toLowerCase(Locale.ROOT) : null;
		String handle = (in.messaging() != null && !blank(in.messaging().handle())) ? in.messaging().handle().strip()
				: null;
		// Optional (owner): no messaging, or no app = nothing saved. When an app is sent, it is checked.
		if (app == null) {
			handle = null;
		}
		else if (!FormSettingsService.MESSAGING_APPS.contains(app)) {
			reasons.put("messaging", "invalid_app");
		}
		else if ("other".equals(app) && handle == null) {
			reasons.put("messaging", "handle_required");
		}
		else if (handle != null && handle.length() > 100) {
			reasons.put("messaging", "too_long");
		}
		List<String> offered = settings.contact().languages();
		String language = blank(in.language()) ? offered.get(0) : in.language().strip().toLowerCase(Locale.ROOT);
		if (!FormSettingsService.LANGUAGES.contains(language)) {
			reasons.put("language", "invalid");
		}
		else if (!offered.contains(language)) {
			reasons.put("language", "not_offered");
		}
		String pickup = blank(in.pickupAddress()) ? null : in.pickupAddress().strip();
		if (pickup != null && pickup.length() > 200) {
			reasons.put("pickupAddress", "too_long");
		}
		// Batch 19: the safety items: active on the option, each once, 1..its limit.
		List<BookingInput.SafetyChoice> safety = new ArrayList<>();
		if (in.safety() != null && option != null) {
			java.util.Set<String> seen = new java.util.HashSet<>();
			for (PublicRequest.Safety s : in.safety()) {
				if (s == null || s.kind() == null || s.quantity() == null || s.quantity() < 1 || !seen.add(s.kind())
						|| !ma.atlaswings.backoffice.product.SafetyKinds.NAMES.containsKey(s.kind())) {
					reasons.putIfAbsent("safety", "invalid");
					continue;
				}
				ProductRequest.SafetyItem item = option.activeSafety()
					.stream()
					.filter((x) -> x.kind().equals(s.kind()))
					.findFirst()
					.orElse(null);
				if (item == null) {
					reasons.putIfAbsent("safety", "not_offered");
					continue;
				}
				int max = (item.maxQuantity() != null) ? item.maxQuantity()
						: ma.atlaswings.backoffice.product.SafetyKinds.MAX_QUANTITY;
				if (s.quantity() > max) {
					reasons.putIfAbsent("safety", "over_max");
					continue;
				}
				safety.add(new BookingInput.SafetyChoice(s.kind(), s.quantity()));
			}
		}
		// Batch 16: the customer's note (step 3): trimmed, at most 500 characters, none when empty.
		String note = blank(in.note()) ? null : in.note().strip();
		if (note != null && note.length() > 500) {
			reasons.put("note", "too_long");
		}
		List<BookingInput.ExtraChoice> extras = extras(in.extras(), reasons);
		if (option != null) {
			extras = withRequired(extras, product, option);
		}
		// V70: pickup {"mode":"later"} when the option offers pickup (zones or an address); no charge.
		boolean pickupLater = false;
		if (in.pickup() != null && in.pickup().mode() != null && option != null) {
			boolean offersPickup = PickupZones.offered(option.pickup())
					|| (product.pickup() != null && Boolean.TRUE.equals(product.pickup().available()));
			if (!"later".equals(in.pickup().mode())) {
				reasons.put("pickup", "invalid");
			}
			else if (!offersPickup) {
				reasons.put("pickup", "not_offered");
			}
			else {
				pickupLater = true;
				pickup = null;
			}
		}
		BookingInput.PickupPoint pickupPoint = (option != null && !pickupLater && !reasons.containsKey("pickup"))
				? pickupPoint(option, in.pickup(), reasons) : null;
		BookingInput.PickupPoint dropoffPoint = (option != null) ? dropoffPoint(option, in.dropoff(), reasons) : null;
		// The guide (owner, 2026-12-30, design/multiple-guides): {id, languages: [one]}; the old shapes true and
		// {languages: [..]} = the default guide. Left out: none (an included one is still copied, see BookingService).
		boolean wantsGuide = Boolean.TRUE.equals(in.guide());
		List<String> guideLanguages = null;
		UUID guideId = null;
		if (in.guide() instanceof Map<?, ?> choice) {
			wantsGuide = true;
			Object given = choice.get("languages");
			if (given instanceof List<?> list && list.stream().allMatch(String.class::isInstance)) {
				guideLanguages = list.stream().map(String.class::cast).toList();
			}
			else if (given != null) {
				reasons.put("guide", "invalid");
			}
			Object id = choice.get("id");
			if (id instanceof String text && !text.isBlank()) {
				try {
					guideId = UUID.fromString(text.strip());
				}
				catch (IllegalArgumentException ex) {
					reasons.put("guide", "not_offered");
				}
			}
			else if (id != null) {
				reasons.put("guide", "invalid");
			}
		}
		else if (in.guide() != null && !(in.guide() instanceof Boolean)) {
			reasons.put("guide", "invalid");
		}
		if (option != null && wantsGuide && !reasons.containsKey("guide")) {
			List<ProductRequest.Guide> guides = OptionDefaults.guides(option);
			UUID asked = guideId;
			ProductRequest.Guide chosen = (asked != null)
					? guides.stream().filter((g) -> g.isActive() && g.id().equals(asked)).findFirst().orElse(null)
					: OptionDefaults.defaultActiveGuide(guides);
			if (chosen == null) {
				reasons.put("guide", "not_offered");
			}
			else if (guideLanguages != null
					&& ma.atlaswings.backoffice.booking.BookingService.guideLanguagesProblem(chosen, guideLanguages) != null) {
				reasons.put("guide", "invalid_languages");
			}
			else {
				guideId = chosen.id();
			}
		}
		boolean outOfZone = pickupPoint != null
				&& PickupZones.match(option.pickup(), pickupPoint.placeId(), pickupPoint.lat(), pickupPoint.lng()) == null;
		if (outOfZone && !reasons.isEmpty()) {
			reasons.put("pickup", "out_of_zone");
		}

		// Online payment (batch 11): "deposit" or "full" when the rule and the server allow it.
		ma.atlaswings.backoffice.product.ProductRequest.Payment rule = ma.atlaswings.backoffice.product.PaymentRules
			.effective(product.payment(), settings.payment().defaultRule());
		String choice = blank(in.payment()) ? null : in.payment().strip();
		String paymentProblem = ma.atlaswings.backoffice.payment.OnlinePaymentService.check(choice,
				this.formSettings.bookingFormPaymentAvailable(settings), rule);
		if (paymentProblem != null) {
			reasons.put("payment", paymentProblem);
		}

		// The day: open, seats left (a quick check; the booking checks again with the product locked).
		if (date != null && option != null && !reasons.containsKey("date") && !reasons.containsKey("tickets")) {
			FormDay day = this.calendar.formDays(found.id(), product, option, brand.id(), date, date).get(0);
			if (!day.open()) {
				reasons.put("date", "closed");
			}
			else if (!day.hasSeats(Math.max(1, OptionDefaults.capacity(product, option).minPeople()))) {
				reasons.put("date", "full");
			}
			else if (!day.hasSeats(counted)) {
				reasons.put("tickets", "not_enough_seats");
			}
		}
		if (!reasons.isEmpty()) {
			throw PublicFormException.invalid(reasons);
		}
		if (outOfZone) {
			throw outOfZone();
		}

		Map<String, Object> details = new LinkedHashMap<>();
		if (app != null) {
			details.put("messaging", (handle != null) ? Map.of("app", app, "handle", handle) : Map.of("app", app));
		}
		details.put("language", language);
		if (note != null) {
			details.put("note", note);
		}
		if (!blank(in.productName())) {
			details.put("productName", cut(in.productName().strip().replaceAll("\\s+", " "), 120));
		}
		Map<String, String> tracking = tracking(in.channel());
		if (!tracking.isEmpty()) {
			details.put("tracking", tracking);
		}
		Map<String, String> browser = browser(in.browser());
		if (!browser.isEmpty()) {
			details.put("browser", browser);
		}
		BookingInput booking = new BookingInput(found.id(), option.id(), date.toString(), time, people, extras, pickup,
				null, new BookingInput.Customer(fullName, phone, email), brand.id(), channel(tracking), "NEW", null,
				pickupPoint, wantsGuide, vehicleClassId, dropoffPoint, safety, null, pickupLater, guideLanguages, guideId);
		FormOutcome outcome;
		try {
			outcome = this.bookings.createFromForm(booking, details, in.promoCode());
		}
		catch (ma.atlaswings.backoffice.promo.PromoService.Rejected ex) {
			// Batch 17: 409 promo_invalid {reason, min?}, the same as the check.
			throw ma.atlaswings.backoffice.promo.PublicPromoController.invalid(ex);
		}
		// Batch 21: the unfinished booking is done (never fails the booking).
		if (outcome.reference() != null && !blank(in.leadToken())) {
			try {
				this.leads.convert(in.leadToken(), this.jdbc.queryForObject(
						"SELECT id FROM bookings WHERE reference = ?", UUID.class, outcome.reference()));
			}
			catch (RuntimeException ex) {
				logger.warn("Could not mark the lead of {} converted", outcome.reference(), ex);
			}
		}
		if (outcome.reference() != null && hold != null) {
			this.holds.convert(hold.token(), this.jdbc.queryForObject("SELECT id FROM bookings WHERE reference = ?",
					UUID.class, outcome.reference()));
		}
		if (outcome.reference() != null) {
			if (choice == null) {
				// Batch 15: "New booking" to the staff (a "Pay" booking tells them when it is paid).
				this.bookingEmails.staff(this.jdbc.queryForObject("SELECT id FROM bookings WHERE reference = ?",
						UUID.class, outcome.reference()));
				return new PublicFormResponse.Created(outcome.reference());
			}
			Map<String, Object> saved = this.jdbc.queryForMap("SELECT id, total FROM bookings WHERE reference = ?",
					outcome.reference());
			// Batch 14: paid on the form's own page (a PaymentIntent the form confirms), no Checkout redirect.
			// Batch 16: the time to pay is the hold's (no new clock; PAY_FLOOR is 0); without a hold (an older form),
			// the hold time from now.
			java.time.Instant deadline = (hold != null) ? max(hold.expiresAt(), this.clock.instant().plus(PAY_FLOOR))
					: this.clock.instant().plusSeconds(settings.payment().holdMinutes() * 60L);
			ma.atlaswings.backoffice.payment.OnlinePaymentService.Start start = this.payments.startIntent(
					List.of((UUID) saved.get("id")), outcome.reference(), choice, rule, (java.math.BigDecimal) saved.get("total"),
					email, product.name() + " - " + option.name() + " (" + outcome.reference() + ")", deadline);
			return new PublicFormResponse.Created(outcome.reference(), start);
		}
		throw rejected(outcome);
	}

	/** Why the booking rules said no (they run again with the product locked). */
	private static PublicFormException rejected(FormOutcome outcome) {
		if (outcome.reasons().contains(BookingService.PICKUP_OUT_OF_ZONE)) {
			return outOfZone();
		}
		Map<String, String> reasons = new LinkedHashMap<>();
		if (outcome.notEnoughSeats()) {
			reasons.put(outcome.seatsLeft() > 0 ? "tickets" : "date",
					outcome.seatsLeft() > 0 ? "not_enough_seats" : "full");
		}
		for (String reason : outcome.reasons()) {
			if (reason.startsWith("tripDate")) {
				reasons.putIfAbsent("date", "closed");
			}
			else if (reason.startsWith("startTime")) {
				reasons.putIfAbsent("time", "not_offered");
			}
			else if (reason.startsWith("vehicleClassId")) {
				if (reason.contains("no vehicle fits")) {
					reasons.putIfAbsent("tickets", "no_vehicle_fits");
				}
				else {
					reasons.putIfAbsent("vehicle", "not_offered");
				}
			}
			else if (reason.startsWith("people")) {
				reasons.putIfAbsent("tickets", "invalid");
			}
			else if (reason.startsWith("extras")) {
				reasons.putIfAbsent("extras", "invalid");
			}
			else if (reason.startsWith("safety")) {
				reasons.putIfAbsent("safety", reason.contains("not offered") ? "not_offered" : "invalid");
			}
			else if (reason.startsWith("guide")) {
				reasons.putIfAbsent("guide", "not_offered");
			}
			else if (reason.startsWith("dropoff")) {
				reasons.putIfAbsent("dropoff", reason.equals(BookingService.DROPOFF_OUT_OF_ZONE) ? "out_of_zone"
						: reason.startsWith("dropoff: lat and lng") ? "required"
								: reason.startsWith("dropoff.address") ? "too_long" : "invalid");
			}
			else if (reason.startsWith("pickup")) {
				reasons.putIfAbsent("pickup", reason.startsWith("pickup: required") ? "required" : "invalid");
			}
			else {
				reasons.putIfAbsent("request", "invalid");
			}
		}
		return PublicFormException.invalid(reasons);
	}

	/**
	 * The pickup point, for an option with pickup zones (else null: nothing is kept). Reasons:
	 * pickup → required (left out), invalid (bad point or unknown place), too_long (address).
	 */
	private static BookingInput.PickupPoint pickupPoint(Option option, PublicRequest.Pickup in,
			Map<String, String> reasons) {
		if (!PickupZones.offered(option.pickup())) {
			return null;
		}
		if (in == null) {
			reasons.put("pickup", "required");
			return null;
		}
		String address = blank(in.address()) ? null : in.address().strip();
		if (address != null && address.length() > 200) {
			reasons.put("pickup", "too_long");
			return null;
		}
		boolean pointSent = in.lat() != null || in.lng() != null;
		if (pointSent && !PickupZones.validPoint(in.lat(), in.lng())) {
			reasons.put("pickup", "invalid");
			return null;
		}
		ProductRequest.OptionPickup zones = PickupZones.of(option.pickup());
		UUID placeId = null;
		if (PickupZones.PLACES.equals(zones.mode())) {
			try {
				placeId = blank(in.placeId()) ? null : UUID.fromString(in.placeId().strip());
			}
			catch (IllegalArgumentException ex) {
				placeId = null;
			}
			UUID chosen = placeId;
			if (chosen == null || zones.places().stream().noneMatch((place) -> chosen.equals(place.id()))) {
				reasons.put("pickup", (chosen == null && blank(in.placeId())) ? "required" : "invalid");
				return null;
			}
		}
		else if (!pointSent) {
			reasons.put("pickup", "required");
			return null;
		}
		return new BookingInput.PickupPoint(in.lat(), in.lng(), placeId, address);
	}

	/**
	 * Batch 13: the drop-off point of an option with drop-off mode radius ({lat, lng, address?}, like pickup).
	 * Reasons under "dropoff": required, invalid, too_long or out_of_zone. Other modes: ignored (null).
	 */
	private static BookingInput.PickupPoint dropoffPoint(Option option, PublicRequest.Pickup in,
			Map<String, String> reasons) {
		ProductRequest.OptionDropoff dropoff = OptionDefaults.dropoff(option.dropoff());
		if (!PickupZones.RADIUS.equals(dropoff.mode())) {
			return null;
		}
		if (in == null || in.lat() == null || in.lng() == null) {
			reasons.put("dropoff", "required");
			return null;
		}
		String address = blank(in.address()) ? null : in.address().strip();
		if (address != null && address.length() > 200) {
			reasons.put("dropoff", "too_long");
			return null;
		}
		if (!PickupZones.validPoint(in.lat(), in.lng())) {
			reasons.put("dropoff", "invalid");
			return null;
		}
		if (PickupZones.dropoff(dropoff, in.lat(), in.lng(), address) == null) {
			reasons.put("dropoff", "out_of_zone");
			return null;
		}
		return new BookingInput.PickupPoint(in.lat(), in.lng(), null, address);
	}

	/** 400 pickup_out_of_zone: the form shows "Contact us on WhatsApp" (form settings number). */
	private static PublicFormException outOfZone() {
		return new PublicFormException(HttpStatus.BAD_REQUEST, "pickup_out_of_zone",
				"This pickup point is outside our pickup zones");
	}

	private static Option option(ProductRequest product, String optionId, Map<String, String> reasons) {
		if (blank(optionId)) {
			if (product.options().size() == 1) {
				return product.options().get(0);
			}
			reasons.put("optionId", "required");
			return null;
		}
		for (Option option : product.options()) {
			if (option.id() != null && option.id().toString().equalsIgnoreCase(optionId.strip())) {
				return option;
			}
		}
		reasons.put("optionId", "invalid");
		return null;
	}

	/**
	 * People per type. Codes: invalid (unknown type, not a whole number 0 to 500), none,
	 * under_min / over_max (the type's counts, the product's people per booking, the form's max).
	 * @return the people that count (infants only when the form settings say so)
	 */
	private static int tickets(ProductRequest product, Option option, Map<String, Object> given, FormSettings settings,
			Map<String, Integer> people, Map<String, String> reasons) {
		ProductRequest.Capacity capacity = OptionDefaults.capacity(product, option);
		boolean infantsCount = settings.tickets().infantsCountTowardMax();
		// The public booking site may still send {"adult": 2, "child": 1} for a travelers option.
		given = OptionDefaults.travelersCompat(product, option, given, (n) -> n);
		if (given == null || given.isEmpty()) {
			reasons.put("tickets", "none");
			return 0;
		}
		// The option's codes (V42): "traveler", or its types.
		List<String> codes = (option != null) ? OptionDefaults.peopleCodes(product, option)
				: product.peopleTypes()
					.stream()
					.filter((t) -> Boolean.TRUE.equals(t.enabled()))
					.map(PeopleType::code)
					.toList();
		for (Map.Entry<String, Object> entry : given.entrySet()) {
			Integer count = (entry.getValue() instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())
					&& n.doubleValue() >= 0 && n.doubleValue() <= 500) ? n.intValue() : null;
			if (count == null || (!codes.contains(entry.getKey()) && count > 0)) {
				reasons.put("tickets", "invalid");
				return 0;
			}
			if (count > 0) {
				people.put(entry.getKey(), count);
			}
		}
		int total = people.values().stream().mapToInt(Integer::intValue).sum();
		if (total == 0) {
			reasons.put("tickets", "none");
			return 0;
		}
		int counted = 0;
		for (Map.Entry<String, Integer> entry : people.entrySet()) {
			boolean infant = ProductCatalog.anyPeopleType(entry.getKey()).map((d) -> d.infant()).orElse(false);
			counted += (!infant || infantsCount) ? entry.getValue() : 0;
		}
		Integer lastTicket = (option != null) ? OptionDefaults.people(product, option).lastPricedTicket() : null;
		if (counted > settings.tickets().maxPerBooking() || counted > capacity.maxPeople()
				|| (lastTicket != null && total > lastTicket)) {
			reasons.putIfAbsent("tickets", "over_max");
		}
		if (counted < capacity.minPeople()) {
			reasons.putIfAbsent("tickets", "under_min");
		}
		return counted;
	}

	/**
	 * byVehicle (batch 6): the vehicle for these people. Every row too small: tickets "no_vehicle_fits"
	 * (the form offers WhatsApp). Given: one of the option's rows that fits ("not_offered" / "too_small"),
	 * left out: the cheapest that fits. Other options: null.
	 */
	private static UUID vehicle(ProductRequest product, Option option, String given, Map<String, Integer> people,
			Map<String, String> reasons) {
		if (option == null || !OptionDefaults.byVehicle(product, option) || reasons.containsKey("tickets")) {
			return null;
		}
		int total = people.values().stream().mapToInt(Integer::intValue).sum();
		List<ProductRequest.VehicleRow> rows = OptionDefaults.people(product, option).vehicles();
		String seatRule = OptionDefaults.bySeat(product, option) ? OptionDefaults.people(product, option).seatRule()
				: null;
		// bySeat (batch 13): the cards whose ranges reach these seats, the lowest total first.
		List<ProductRequest.VehicleRow> fits = (seatRule != null) ? rows.stream()
			.filter((row) -> ma.atlaswings.backoffice.booking.BookingPricing.seatTotal(row, total) != null)
			.sorted(java.util.Comparator.comparing((ProductRequest.VehicleRow row) -> ma.atlaswings.backoffice.booking
				.BookingPricing.seatTotal(row, total)))
			.toList()
				: rows.stream()
					.filter((row) -> row.priceFor(total) != null)
					.sorted(java.util.Comparator.comparing((ProductRequest.VehicleRow row) -> row.priceFor(total)))
					.toList();
		// Owner, 2026-12-31: a vehicle under its min passengers is not offered ("too_few_people", never trust the form).
		List<ProductRequest.VehicleRow> roomy = fits;
		fits = fits.stream().filter((row) -> !row.underMinimum(total)).toList();
		if (fits.isEmpty()) {
			reasons.put("tickets", roomy.isEmpty() ? "no_vehicle_fits" : "too_few_people");
			return null;
		}
		if (blank(given)) {
			return fits.get(0).vehicleClassId();
		}
		UUID id;
		try {
			id = UUID.fromString(given.strip());
		}
		catch (IllegalArgumentException ex) {
			reasons.put("vehicle", "not_offered");
			return null;
		}
		if (rows.stream().noneMatch((row) -> id.equals(row.vehicleClassId()))) {
			reasons.put("vehicle", "not_offered");
			return null;
		}
		if (fits.stream().noneMatch((row) -> id.equals(row.vehicleClassId()))) {
			reasons.put("vehicle", roomy.stream().anyMatch((row) -> id.equals(row.vehicleClassId())) ? "too_few_people"
					: "too_small");
			return null;
		}
		return id;
	}

	/**
	 * The client's add-ons plus every required one this option offers (batch 12), even when the client did not send
	 * it (quantity 1; priced like any add-on).
	 */
	static List<BookingInput.ExtraChoice> withRequired(List<BookingInput.ExtraChoice> chosen,
			ProductRequest product, Option option) {
		List<UUID> offered = OptionDefaults.perkIds(product, option);
		List<BookingInput.ExtraChoice> all = new ArrayList<>(chosen);
		for (ma.atlaswings.backoffice.product.ProductRequest.Extra extra : product.extras()) {
			if (Boolean.TRUE.equals(extra.required()) && !"included".equals(extra.pricing())
					&& offered.contains(extra.id()) && all.stream().noneMatch((c) -> extra.id().equals(c.id()))) {
				all.add(new BookingInput.ExtraChoice(extra.id(), 1));
			}
		}
		return all;
	}

	private static List<BookingInput.ExtraChoice> extras(List<PublicRequest.Extra> given, Map<String, String> reasons) {
		List<BookingInput.ExtraChoice> extras = new ArrayList<>();
		if (given == null) {
			return extras;
		}
		for (PublicRequest.Extra extra : given) {
			try {
				extras.add(new BookingInput.ExtraChoice(UUID.fromString(extra.id().strip()), extra.quantity()));
			}
			catch (RuntimeException ex) {
				reasons.put("extras", "invalid");
				return List.of();
			}
		}
		return extras;
	}

	/** The honeypot is filled, or the form was sent too soon after it was ready. */
	private String spam(PublicRequest in) {
		if (!blank(in.website())) {
			return "honeypot";
		}
		if (!blank(in.startedAt())) {
			try {
				Duration elapsed = Duration.between(OffsetDateTime.parse(in.startedAt().strip()).toInstant(),
						this.clock.instant());
				// A clock ahead of ours gives a negative time: that is not counted as a bot.
				if (!elapsed.isNegative() && elapsed.compareTo(MIN_FILL_TIME) < 0) {
					return "too_fast";
				}
			}
			catch (DateTimeParseException ex) {
				// Not a date: ignored.
			}
		}
		return null;
	}

	private String fakeReference() {
		StringBuilder reference = new StringBuilder("AW-");
		for (int i = 0; i < 5; i++) {
			reference.append(REFERENCE_LETTERS.charAt(this.random.nextInt(REFERENCE_LETTERS.length())));
		}
		return reference.toString();
	}

	/** The tracking values the form kept from the link (text only, 200 characters each). */
	private static Map<String, String> tracking(Map<String, Object> channel) {
		Map<String, String> tracking = new LinkedHashMap<>();
		if (channel == null) {
			return tracking;
		}
		for (String key : TRACKING_KEYS) {
			if (channel.get(key) instanceof String value && !value.isBlank()) {
				tracking.put(key, cut(value.strip(), 200));
			}
		}
		return tracking;
	}

	private static Map<String, String> browser(Map<String, Object> browser) {
		Map<String, String> values = new LinkedHashMap<>();
		if (browser == null) {
			return values;
		}
		if (browser.get("language") instanceof String language && !language.isBlank()) {
			values.put("language", cut(language.strip(), 35));
		}
		if (browser.get("timeZone") instanceof String timeZone && !timeZone.isBlank()) {
			values.put("timeZone", cut(timeZone.strip(), 64));
		}
		return values;
	}

	/**
	 * The channel: aw_ch, else utm_source, when it is the code of an active channel; utm_medium=referral → utm_source
	 * is a referrer host (visit rules). Else Direct. The raw values stay in the form details.
	 */
	private UUID channel(Map<String, String> tracking) {
		// Owner, 2026-12-26 (channels/visits-contract.md): the visits' rules; unknown or inactive = Direct.
		return this.visits.bookingChannel(tracking);
	}

	private final ma.atlaswings.backoffice.visits.VisitService visits;

	// ---------------------------------------------------------------- brand and product

	private BrandRow brand(String publicId) {
		if (blank(publicId)) {
			throw new PublicFormException(HttpStatus.BAD_REQUEST, "brand_required", "The link has no brand");
		}
		List<BrandRow> found = this.jdbc.query(
				"SELECT id, public_id, name, website_url, active FROM brands WHERE public_id = ?",
				(rs, n) -> new BrandRow(rs.getObject("id", UUID.class), rs.getString("public_id"), rs.getString("name"),
						rs.getString("website_url"), rs.getBoolean("active")),
				cut(publicId.strip(), 40));
		if (found.isEmpty()) {
			throw new PublicFormException(HttpStatus.NOT_FOUND, "brand_not_found", "This booking page does not exist");
		}
		if (!found.get(0).active()) {
			throw new PublicFormException(HttpStatus.GONE, "brand_inactive", "This booking page is not available");
		}
		return found.get(0);
	}

	/**
	 * The product, if people can book it: the product is on and its category and every category
	 * above it are on.
	 */
	private Found product(String ref, BrandRow brand) {
		return product(ref, brand, false);
	}

	/**
	 * @param evenIfOff true = the product's booking form being off does not matter (the catalog, a hold already
	 * made); false = off gives 410 form_off (form-off contract)
	 */
	private Found product(String ref, BrandRow brand, boolean evenIfOff) {
		if (blank(ref)) {
			throw productError(HttpStatus.BAD_REQUEST, "product_required", "The link has no product", brand);
		}
		UUID id;
		try {
			id = UUID.fromString(ref.strip());
		}
		catch (IllegalArgumentException ex) {
			// Website catalog (owner, 2026-12-26): a link may carry the product's slug (?p=ouzoud-waterfalls).
			List<UUID> bySlug = this.jdbc.queryForList(
					"SELECT id FROM products WHERE slug = ? AND type = 'DAY_TRIP' AND system_key IS NULL", UUID.class,
					cut(ref.strip().toLowerCase(java.util.Locale.ROOT), 120));
			if (bySlug.isEmpty()) {
				throw productError(HttpStatus.NOT_FOUND, "product_not_found", "This product does not exist", brand);
			}
			id = bySlug.get(0);
		}
		// System products (the transfer form's "Transfer", V51) and transfer products are never on the booking form.
		if (!this.jdbc.queryForList("SELECT id FROM products WHERE id = ? AND (system_key IS NOT NULL OR type <> 'DAY_TRIP')",
				UUID.class, id)
			.isEmpty()) {
			throw productError(HttpStatus.NOT_FOUND, "product_not_found", "This product does not exist", brand);
		}
		ProductRequest product;
		try {
			product = this.calendar.product(id);
		}
		catch (ApiException ex) {
			if (ex.getStatus() == HttpStatus.NOT_FOUND) {
				throw productError(HttpStatus.NOT_FOUND, "product_not_found", "This product does not exist", brand);
			}
			throw ex;
		}
		List<Ref> path = new ArrayList<>();
		boolean visible = Boolean.TRUE.equals(product.active());
		PublicFormResponse.BookingForm form = null;
		boolean formOn = true;
		// The form shown is the one of the deepest category that has a form. Owner, 2026-12-30 (form-off): a form
		// that is off no longer hides its categories or products; it refuses new requests (410 form_off).
		for (Map<String, Object> row : this.jdbc.queryForList("""
				WITH RECURSIVE path AS (SELECT id, parent_id, name, active, booking_form_key, 0 AS depth
				                        FROM categories WHERE id = ?
				  UNION ALL SELECT c.id, c.parent_id, c.name, c.active, c.booking_form_key, path.depth + 1
				  FROM categories c JOIN path ON c.id = path.parent_id WHERE path.depth < 20)
				SELECT path.id, path.name, path.active, path.booking_form_key, f.name AS form_name,
				       f.description AS form_description, f.active AS form_active, f.url AS form_url
				FROM path LEFT JOIN booking_forms f ON f.key = path.booking_form_key
				ORDER BY path.depth DESC""", product.categoryId())) {
			path.add(new Ref((UUID) row.get("id"), (String) row.get("name")));
			visible &= Boolean.TRUE.equals(row.get("active"));
			if (row.get("form_name") != null) {
				formOn = !Boolean.FALSE.equals(row.get("form_active"));
				form = new PublicFormResponse.BookingForm((String) row.get("booking_form_key"),
						(String) row.get("form_name"), (String) row.get("form_description"), (String) row.get("form_url"));
			}
		}
		if (!visible) {
			throw productError(HttpStatus.GONE, "product_inactive", "This product is not available", brand);
		}
		if (!formOn && !evenIfOff) {
			throw formOff(brand);
		}
		// Batch 17: options turned off are not on the form (times, prices, holds, requests); all off = inactive.
		List<Option> on = product.options().stream().filter(Option::isActive).toList();
		java.util.Set<UUID> off = product.options()
			.stream()
			.filter((o) -> !o.isActive() && o.id() != null)
			.map(Option::id)
			.collect(java.util.stream.Collectors.toSet());
		if (on.isEmpty() && !product.options().isEmpty()) {
			throw productError(HttpStatus.GONE, "product_inactive", "This product is not available", brand);
		}
		return new Found(id, product.withOptions(on), path.isEmpty() ? null : path.get(0),
				(path.size() > 1) ? path.get(path.size() - 1) : null, form, off);
	}

	/**
	 * 410 form_off (design/form-off): what the off page needs (brand, appearance, languages, the help WhatsApp
	 * number); no prices, no product data.
	 */
	private PublicFormException formOff(BrandRow brand) {
		FormSettings settings = this.formSettings.current();
		return productError(HttpStatus.GONE, "form_off", "We're not taking requests at the moment", brand)
			.with("appearance", settings.appearance())
			.with("languages", settings.contact().languages())
			.with("helpWhatsapp", (settings.help() != null) ? settings.help().whatsappNumber() : null);
	}

	/**
	 * For the promo check (form-off): 410 form_off when this product's form (or, without a product, the booking
	 * form) is off, unless the client holds an active hold.
	 */
	@Transactional(readOnly = true)
	public void requireOpen(String brandParam, UUID productId, String holdToken) {
		SpotHolds.Hold started = blank(holdToken) ? null : this.holds.find(holdToken);
		if (started != null && started.activeAt(this.clock.instant())) {
			return;
		}
		BrandRow brand = blank(brandParam) ? null : brandOrNull(brandParam);
		if (productId != null) {
			try {
				product(productId.toString(), brand, false);
			}
			catch (PublicFormException ex) {
				if ("form_off".equals(ex.getCode())) {
					throw ex;
				}
			}
			return;
		}
		List<Boolean> on = this.jdbc.queryForList("SELECT active FROM booking_forms WHERE key = 'booking'",
				Boolean.class);
		if (!on.isEmpty() && !Boolean.TRUE.equals(on.get(0))) {
			throw formOff(brand);
		}
	}

	private BrandRow brandOrNull(String publicId) {
		try {
			return brand(publicId);
		}
		catch (PublicFormException ex) {
			return null;
		}
	}

	/** Product errors carry the brand, so the form can still show it. */
	private static PublicFormException productError(HttpStatus status, String code, String message, BrandRow brand) {
		PublicFormException error = new PublicFormException(status, code, message);
		return (brand != null) ? error.with("brand", brand.view()) : error;
	}

	/** Vehicle class names by id (byVehicle options, batch 6). */
	private Map<UUID, String> vehicleNames() {
		Map<UUID, String> names = new java.util.HashMap<>();
		this.jdbc.query("SELECT id, name FROM vehicle_classes", (rs) -> {
			names.put(rs.getObject("id", UUID.class), rs.getString("name"));
		});
		return names;
	}

	/** Vehicle class cover images by id: the public URL the transfer form uses too; classes without one left out. */
	private Map<UUID, String> vehicleImages() {
		Map<UUID, String> urls = new java.util.HashMap<>();
		this.jdbc.query("""
				SELECT DISTINCT ON (vehicle_class_id) vehicle_class_id, id FROM vehicle_class_images
				ORDER BY vehicle_class_id, position""", (rs) -> {
			UUID classId = rs.getObject("vehicle_class_id", UUID.class);
			urls.put(classId, "/api/public/vehicle-classes/" + classId + "/images/" + rs.getObject("id", UUID.class));
		});
		return urls;
	}

	/** The product's destinations that are on (batch 5), A to Z: {name, colour}. */
	private List<PublicFormResponse.Destination> destinations(UUID productId) {
		return this.jdbc.query("""
				SELECT d.name, d.colour FROM product_destinations pd JOIN destinations d ON d.id = pd.destination_id
				WHERE pd.product_id = ? AND d.active ORDER BY lower(d.name), d.id""",
				(rs, n) -> new PublicFormResponse.Destination(rs.getString("name"), rs.getString("colour")),
				productId);
	}

	private static PublicFormResponse.Product view(Found found, boolean infantsCount, String imageUrl,
			List<PublicFormResponse.Destination> destinations, Map<UUID, String> vehicleNames,
			Map<UUID, String> vehicleImages,
			ma.atlaswings.backoffice.product.ProductRequest.Payment defaultRule, int generalNotice) {
		ProductRequest p = found.product();
		List<PublicFormResponse.Option> options = p.options()
			.stream()
			.map((o) -> new PublicFormResponse.Option(o.id(), o.name(), o.description(), o.durationMinutes(),
					o.startTimes(), o.included(), o.notIncluded(), o.prices(), PickupZones.of(o.pickup()),
					capacityOf(p, o), OptionDefaults.publicGuideView(o), OptionDefaults.dropoff(o.dropoff()), o.privacy(),
					OptionDefaults.itinerary(o.itinerary()), OptionDefaults.schedule(o).weekdays(),
					peopleOf(p, o, infantsCount, vehicleNames, vehicleImages), OptionDefaults.schedule(o).mode(),
					OptionDefaults.open(o) ? OptionDefaults.schedule(o).windows() : List.of(),
					OptionDefaults.perkIds(p, o),
					o.activeSafety().stream()
						.map((s) -> new PublicFormResponse.Safety(s.kind(),
								ma.atlaswings.backoffice.product.SafetyKinds.name(s.kind()), s.price(), s.maxQuantity()))
						.toList(), o.tier(), o.ribbon(), o.ribbonColor(), o.ribbonFont(),
					(o.startTimes() != null) ? o.startTimes().stream().filter((t) -> OptionDefaults.nextDay(o, t)).toList()
							: List.of(),
					OptionDefaults.guides(o).stream().filter(ProductRequest.Guide::isActive)
						.map(PublicFormResponse.Guide::of).toList(),
					OptionDefaults.minNoticeHours(o, generalNotice), o.ribbonTextColor()))
			.toList();
		List<PublicFormResponse.PeopleType> types = p.peopleTypes()
			.stream()
			.filter((t) -> Boolean.TRUE.equals(t.enabled()))
			.map((t) -> {
				ProductCatalog.PeopleTypeDef def = ProductCatalog.peopleType(t.code()).orElse(null);
				boolean infant = def != null && def.infant();
				return new PublicFormResponse.PeopleType(t.code(), (def != null) ? def.label() : t.code(), t.minAge(),
						t.maxAge(), t.minCount(), t.maxCount(), !infant || infantsCount);
			})
			.toList();
		boolean pickup = p.pickup() != null && Boolean.TRUE.equals(p.pickup().available());
		return new PublicFormResponse.Product(found.id().toString(), p.name(), true, found.category(),
				found.subCategory(), p.overview(), ProductService.CURRENCY, ProductService.priceFrom(p), options, types,
				new PublicFormResponse.Capacity(p.capacity().minPeople(), p.capacity().maxPeople()),
				(p.extras() != null) ? p.extras() : List.of(),
				ma.atlaswings.backoffice.product.PaymentRules.effective(p.payment(), defaultRule),
				new PublicFormResponse.Pickup(pickup, pickup ? p.pickup().note() : null), p.freeCancellationHours(),
				imageUrl, (p.faqs() != null) ? p.faqs() : List.of(), p.slug(),
				ProductCatalog.trustSignals(p.trustSignals()),
				OptionDefaults.accessibility(p.accessibility()),
				(p.additionalInfo() != null) ? new PublicFormResponse.AdditionalInfo(p.additionalInfo().html()) : null,
				ProductCatalog.PERK_TYPES, destinations, found.bookingForm());
	}

	/** The option's people (V42): travelers or its types with label, ages and whether they count in seats. */
	private static PublicFormResponse.OptionPeople peopleOf(ProductRequest product, Option option,
			boolean infantsCount, Map<UUID, String> vehicleNames, Map<UUID, String> vehicleImages) {
		ProductRequest.OptionPeople people = OptionDefaults.people(product, option);
		List<PublicFormResponse.OptionPeopleType> types = people.types()
			.stream()
			.map((t) -> {
				ProductCatalog.PeopleTypeDef def = ProductCatalog.anyPeopleType(t.code()).orElse(null);
				boolean infant = def != null && def.infant();
				return new PublicFormResponse.OptionPeopleType(t.code(), (def != null) ? def.label() : t.code(),
						t.minAge(), t.maxAge(), !infant || infantsCount);
			})
			.toList();
		List<PublicFormResponse.Vehicle> vehicles = new ArrayList<>();
		if (people.withVehicles() && people.vehicles() != null) {
			boolean bySeat = "bySeat".equals(people.mode());
			people.vehicles()
				.stream()
				.sorted(java.util.Comparator.comparing(ProductRequest.VehicleRow::price,
						java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
				.forEach((row) -> vehicles.add(new PublicFormResponse.Vehicle(row.vehicleClassId(),
						vehicleNames.get(row.vehicleClassId()), row.maxPeople(), row.price(),
						bySeat ? row.seatRanges() : null, row.priceRanges(), vehicleImages.get(row.vehicleClassId()),
						row.minCapacity())));
		}
		return new PublicFormResponse.OptionPeople(people.mode(), types, vehicles, people.seatRule(),
				people.priceRanges());
	}

	/** The option's people per booking (the form's people pickers use it). */
	private static PublicFormResponse.Capacity capacityOf(ProductRequest product, Option option) {
		ProductRequest.Capacity capacity = OptionDefaults.capacity(product, option);
		return new PublicFormResponse.Capacity(capacity.minPeople(), capacity.maxPeople());
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	private static String cut(String value, int max) {
		return (value.length() > max) ? value.substring(0, max) : value;
	}

	private record BrandRow(UUID id, String publicId, String name, String websiteUrl, boolean active) {

		PublicFormResponse.Brand view() {
			return new PublicFormResponse.Brand(this.publicId, this.name, "/api/public/brands/" + this.publicId + "/logo",
					this.websiteUrl);
		}

	}

	/** @param offOptions batch 17: the options turned off (left out of product) */
	private record Found(UUID id, ProductRequest product, Ref category, Ref subCategory,
			PublicFormResponse.BookingForm bookingForm, java.util.Set<UUID> offOptions) {

		/** reasons.optionId "inactive" (not "invalid") for an option that is off. */
		void inactive(String optionId, Map<String, String> reasons) {
			if ("invalid".equals(reasons.get("optionId")) && optionId != null) {
				try {
					if (this.offOptions.contains(UUID.fromString(optionId.strip()))) {
						reasons.put("optionId", "inactive");
					}
				}
				catch (IllegalArgumentException ex) {
					// not a UUID: invalid
				}
			}
		}

	}

}
