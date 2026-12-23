package ma.atlaswings.backoffice.booking;

import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import ma.atlaswings.backoffice.permission.RequiresPermission;
import ma.atlaswings.backoffice.auth.AuthUser;
import ma.atlaswings.backoffice.booking.BookingResponse.Assignment;
import ma.atlaswings.backoffice.booking.BookingResponse.Booking;
import ma.atlaswings.backoffice.booking.BookingResponse.FleetMember;
import ma.atlaswings.backoffice.booking.BookingResponse.Quote;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Bookings", description = "Module 4. OWNER and MANAGER (BKG-01); FLEET gets 403 and uses "
		+ "/api/fleet/trips. Every change is in the action log, category OPERATIONS. Money: EUR. Contract: "
		+ "design/bookings/api-contract.md.")
@RestController
@RequestMapping("/api/bookings")
@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
public class BookingController {

	private final BookingService bookings;

	private final ma.atlaswings.backoffice.permission.PermissionService permissions;

	public BookingController(BookingService bookings, ma.atlaswings.backoffice.permission.PermissionService permissions) {
		this.bookings = bookings;
		this.permissions = permissions;
	}

	/** Batch 20: a price agreed with the client needs bookings.edit (also on create and quote). */
	private void customPriceAllowed(AuthUser actor, BookingInput body) {
		if (body != null && body.customPrice() != null) {
			this.permissions.require(actor.id(), actor.role(), "bookings.edit");
		}
	}

	@Operation(summary = "The bookings list", description = "Newest first. Filters: search, status, toCheck, "
			+ "paymentStatus, from, to (trip date), productId, categoryId, brandId, channelId, assignedTo (id or "
			+ "none), type (transfer = transfer form bookings). sort: -createdAt, createdAt, tripDate, -tripDate. "
			+ "counts = the tab counts. Archive: DONE bookings are never in the normal list or its counts "
			+ "(status=DONE = an empty page); archived=true lists only them, with the same filters. "
			+ "counts.archived = the DONE bookings (same filters). pickupLater=true: the client sends the pickup "
			+ "place later (V70).")
	@RequiresPermission("bookings.view")
	@GetMapping
	public BookingResponse.Page list(@RequestParam(required = false) String search,
			@RequestParam(required = false) String status, @RequestParam(required = false) Boolean toCheck,
			@RequestParam(required = false) String paymentStatus, @RequestParam(required = false) String from,
			@RequestParam(required = false) String to, @RequestParam(required = false) UUID productId,
			@RequestParam(required = false) UUID categoryId, @RequestParam(required = false) UUID brandId,
			@RequestParam(required = false) UUID channelId, @RequestParam(required = false) String assignedTo,
			@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
			@RequestParam(required = false) String sort, @RequestParam(required = false) String type,
			@RequestParam(required = false) Boolean archived, @RequestParam(required = false) String promoCode,
			@RequestParam(required = false) Boolean pickupLater) {
		return this.bookings.list(new BookingService.Filters(search, status, toCheck, paymentStatus, from, to,
				productId, categoryId, brandId, channelId, assignedTo, page, size, sort, type, archived, promoCode,
				pickupLater));
	}

	@Operation(summary = "The Assign dialog", description = "Active drivers and cars, with their trips that day.")
	@RequiresPermission("bookings.assign")
	@GetMapping("/fleet")
	public List<FleetMember> fleet(@RequestParam(required = false) String date) {
		return this.bookings.fleet(date);
	}

	@Operation(summary = "A booking", description = "Details + history. Marks it as seen. 404 booking_not_found.")
	@RequiresPermission("bookings.view")
	@GetMapping("/{id}")
	public Booking get(@PathVariable UUID id) {
		return this.bookings.get(id);
	}

	@Operation(summary = "Price and seats of a draft", description = "Never saves. bookingId: the booking being "
			+ "edited (its own seats are not counted).")
	@RequiresPermission({ "bookings.create", "bookings.edit" })
	@PostMapping("/quote")
	public Quote quote(@AuthenticationPrincipal AuthUser actor, @RequestBody(required = false) BookingInput body,
			@RequestParam(required = false) UUID bookingId) {
		customPriceAllowed(actor, body);
		return this.bookings.quote(body, bookingId);
	}

	@Operation(summary = "Add a booking by hand", description = "Same rules as the form. CONFIRMED by default. "
			+ "400 invalid_booking, 409 not_enough_seats.")
	@RequiresPermission("bookings.create")
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public Booking create(@AuthenticationPrincipal AuthUser actor, @RequestBody(required = false) BookingInput body) {
		customPriceAllowed(actor, body);
		return this.bookings.create(actor.id(), body);
	}

	@Operation(summary = "Edit a booking", description = "Until locked. Prices change only when the date, option "
			+ "or people change. 400 invalid_booking, 409 booking_locked / invalid_status / not_enough_seats.")
	@RequiresPermission("bookings.edit")
	@PutMapping("/{id}")
	public Booking update(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) BookingInput body) {
		return this.bookings.update(actor.id(), id, body);
	}

	@Operation(summary = "Confirm (NEW → CONFIRMED)")
	@RequiresPermission("bookings.edit")
	@PostMapping("/{id}/confirm")
	public Booking confirm(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.bookings.confirm(actor.id(), id);
	}

	@Operation(summary = "Mark as done", description = "CONFIRMED / ASSIGNED, from the trip date.")
	@RequiresPermission("bookings.edit")
	@PostMapping("/{id}/done")
	public Booking done(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.bookings.done(actor.id(), id);
	}

	@Operation(summary = "Cancel", description = "Body {reason, note}. The seats go back. 400 invalid_cancel.")
	@RequiresPermission("bookings.cancel")
	@PostMapping("/{id}/cancel")
	public Booking cancel(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) BookingInput.Cancel body) {
		return this.bookings.cancel(actor.id(), id, body);
	}

	@Operation(summary = "Set the payment by hand", description = "Body {paymentStatus, amountPaid?}.")
	@RequiresPermission("bookings.edit")
	@PutMapping("/{id}/payment")
	public Booking payment(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) BookingInput.PaymentChange body) {
		return this.bookings.payment(actor.id(), id, body);
	}

	@Operation(summary = "Assign or reassign", description = "Body {userId, vehicleClassId?}. Busy is allowed "
			+ "(busy flag). Returns wa.me links for the new and the previous fleet member.")
	@RequiresPermission("bookings.assign")
	@PutMapping("/{id}/assignment")
	public Assignment assign(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id,
			@RequestBody(required = false) BookingInput.Assign body) {
		return this.bookings.assign(actor.id(), id, body);
	}

	@Operation(summary = "Unassign (ASSIGNED → CONFIRMED)")
	@RequiresPermission("bookings.assign")
	@DeleteMapping("/{id}/assignment")
	public Booking unassign(@AuthenticationPrincipal AuthUser actor, @PathVariable UUID id) {
		return this.bookings.unassign(actor.id(), id);
	}

}
