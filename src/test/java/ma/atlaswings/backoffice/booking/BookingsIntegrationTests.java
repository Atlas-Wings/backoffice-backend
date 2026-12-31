package ma.atlaswings.backoffice.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Module 4, Bookings: access, manual booking, price snapshot, rules, edit, statuses, assign, list, lock. */
class BookingsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	private BookingService bookingService;

	private LocalDate today;

	private String productId;

	private String groupOption;

	private String privateOption;

	private String lunch;

	private String guide;

	@BeforeEach
	void setUp() {
		clean();
		this.today = LocalDate.now(ZoneId.of("Africa/Casablanca"));
	}

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM bookings");
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		this.jdbc.update("DELETE FROM channels WHERE NOT built_in");
	}

	@Test
	void ownerAndManagerOnlyFleetSeesItsOwnTrips() throws Exception {
		user("manager@example.com", Role.MANAGER);
		User driver = fleet("driver@example.com", "+212650123456");
		User other = fleet("other@example.com", null);
		Client manager = loggedIn("manager@example.com");
		product(manager);
		String id = created(manager.post("/api/bookings", booking(this.today.plusDays(3), "{\"adult\":2}"))).get("id")
			.asString();

		Client driverClient = loggedIn("driver@example.com");
		for (String path : List.of("/api/bookings", "/api/bookings/" + id, "/api/bookings/fleet?date=" + this.today)) {
			assertThat(driverClient.get(path).statusCode()).as(path).isEqualTo(403);
			assertThat(client().get(path).statusCode()).as(path).isEqualTo(401);
		}
		assertThat(driverClient.post("/api/bookings", booking(this.today.plusDays(3), "{\"adult\":1}")).statusCode())
			.isEqualTo(403);
		assertThat(ok(driverClient.get("/api/fleet/trips"))).isEmpty();

		ok(manager.put("/api/bookings/" + id + "/assignment", "{\"userId\":\"" + driver.getId() + "\"}"));
		JsonNode trips = ok(driverClient.get("/api/fleet/trips"));
		assertThat(trips).hasSize(1);
		assertThat(trips.get(0).get("reference").asString()).matches("AW-[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{5}");
		assertThat(trips.get(0).get("customer").get("fullName").asString()).isEqualTo("Emma Laurent");
		assertThat(trips.get(0).get("leftToPay").decimalValue()).isEqualByComparingTo("40");
		assertThat(ok(driverClient.get("/api/fleet/trips/" + id)).get("id").asString()).isEqualTo(id);
		assertThat(ok(driverClient.get("/api/fleet/trips?when=past"))).isEmpty();

		// Another fleet member can't open it, even by URL.
		Client otherClient = loggedIn("other@example.com");
		assertError(otherClient.get("/api/fleet/trips/" + id), 403, "not_your_trip");
		assertError(otherClient.get("/api/fleet/trips/" + UUID.randomUUID()), 403, "not_your_trip");
		assertThat(ok(otherClient.get("/api/fleet/trips"))).isEmpty();

		// Reassign: it leaves the first driver's trips.
		ok(manager.put("/api/bookings/" + id + "/assignment", "{\"userId\":\"" + other.getId() + "\"}"));
		assertThat(ok(driverClient.get("/api/fleet/trips"))).isEmpty();
		assertThat(ok(otherClient.get("/api/fleet/trips"))).hasSize(1);
	}

	@Test
	void manualBookingTakesASnapshotOfTheDayPrice() throws Exception {
		User manager = user("manager@example.com", Role.MANAGER);
		Client client = loggedIn("manager@example.com");
		product(client);
		LocalDate day = this.today.plusDays(5);
		// The calendar raises that day by 20%: adult 20 -> 24, child 10 -> 12.
		ok(client.put("/api/products/" + this.productId + "/calendar/days", """
				{"dates":["%s"],"price":{"direction":"raise","type":"percent","value":20}}""".formatted(day)));
		String channel = channel("Phone", "phone");

		JsonNode booking = created(client.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"08:00",
				 "people":{"adult":2,"child":1},"extras":[{"id":"%s"},{"id":"%s","quantity":2}],
				 "pickupAddress":" Riad Yasmine ","flight":"AT 123",
				 "customer":{"fullName":" Emma Laurent ","phone":"+33 6 12 34 56 78","email":" Emma@Example.com "},
				 "channelId":"%s","internalNote":"Child seat"}""".formatted(this.productId, this.groupOption, day,
				this.lunch, this.guide, channel)));
		assertThat(booking.get("reference").asString()).matches("AW-[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{5}");
		assertThat(booking.get("status").asString()).isEqualTo("CONFIRMED");
		assertThat(booking.get("paymentStatus").asString()).isEqualTo("UNPAID");
		assertThat(booking.get("source").asString()).isEqualTo("MANUAL");
		assertThat(booking.get("createdBy").get("id").asString()).isEqualTo(manager.getId().toString());
		assertThat(booking.get("channel").get("name").asString()).isEqualTo("Phone");
		assertThat(booking.get("customer").get("phone").asString()).isEqualTo("+33612345678");
		// Every Row field is in the details too.
		assertThat(booking.get("customerName").asString()).isEqualTo("Emma Laurent");
		assertThat(booking.get("customerPhone").asString()).isEqualTo("+33612345678");
		assertThat(booking.get("total").decimalValue()).isEqualByComparingTo("150");
		assertThat(booking.get("customer").get("email").asString()).isEqualTo("emma@example.com");
		assertThat(booking.get("pickupAddress").asString()).isEqualTo("Riad Yasmine");
		assertThat(booking.get("peopleCount").asInt()).isEqualTo(3);
		assertThat(booking.get("seats").asInt()).isEqualTo(3);
		JsonNode price = booking.get("price");
		JsonNode adult = price.get("people").get(0);
		assertThat(adult.get("code").asString()).isEqualTo("adult");
		assertThat(adult.get("basePrice").decimalValue()).isEqualByComparingTo("20");
		assertThat(adult.get("unitPrice").decimalValue()).isEqualByComparingTo("24");
		assertThat(adult.get("amount").decimalValue()).isEqualByComparingTo("48");
		assertThat(price.get("people").get(1).get("amount").decimalValue()).isEqualByComparingTo("12");
		// Lunch per person (one price since V42): 10 x 3 people = 30. Guide per group x 2 = 60.
		assertThat(price.get("extras").get(0).get("amount").decimalValue()).isEqualByComparingTo("30");
		assertThat(price.get("extras").get(1).get("amount").decimalValue()).isEqualByComparingTo("60");
		assertThat(price.get("total").decimalValue()).isEqualByComparingTo("150");
		assertThat(price.get("depositDue").decimalValue()).isEqualByComparingTo("45");
		assertThat(price.get("leftToPay").decimalValue()).isEqualByComparingTo("150");
		assertThat(booking.get("seatsThatDay").get("taken").asInt()).isEqualTo(3);
		assertThat(booking.get("seatsThatDay").get("limit").asInt()).isEqualTo(30);
		assertThat(booking.get("cardText").asString()).contains("Ourika", "2 Adult, 1 Child", "Riad Yasmine",
				"Left to pay: 150.00 EUR");
		assertThat(booking.get("history").get(0).get("action").asString()).isEqualTo("BOOKING_CREATED");

		// The calendar and the products list now count it.
		JsonNode calendarDay = ok(client.get("/api/products/" + this.productId + "/calendar?from=" + day + "&to=" + day))
			.get("days")
			.get(0);
		assertThat(calendarDay.get("seatsTaken").asInt()).isEqualTo(3);
		assertThat(calendarDay.get("bookings").asInt()).isEqualTo(1);
		JsonNode row = ok(client.get("/api/products")).get("items").get(0);
		assertThat(row.get("requestCount").asLong()).isEqualTo(1);
		assertThat(row.get("requestsPerMonth").toString()).contains("1");
		assertError(client.delete("/api/products/" + this.productId), 409, "product_has_requests");

		// A product change never changes the booking.
		ok(client.put("/api/products/" + this.productId + "/calendar/days", """
				{"dates":["%s"],"price":{"direction":"raise","type":"percent","value":50}}""".formatted(day)));
		String id = booking.get("id").asString();
		assertThat(ok(client.get("/api/bookings/" + id)).get("price").get("total").decimalValue())
			.isEqualByComparingTo("150");

		assertThat(this.jdbc.queryForObject(
				"SELECT category FROM audit_log WHERE action = 'BOOKING_CREATED' AND target_id = ?", String.class, id))
			.isEqualTo("OPERATIONS");
	}

	@Test
	void theRulesAreChecked() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		product(client);
		LocalDate day = this.today.plusDays(2);

		HttpResponse<String> bad = client.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"10:00",
				 "people":{"adult":0,"infant":1,"senior":1},"extras":[{"id":"%s","quantity":3}],
				 "customer":{"fullName":"E","phone":"12","email":"nope"},"status":"DONE"}""".formatted(this.productId,
				this.groupOption, day, this.lunch));
		assertError(bad, 400, "invalid_booking");
		assertThat(bad.body()).contains("startTime: not a start time of this option",
				// V42: people are per option (no per-type min/max counts any more).
				"people.infant: not a people type of this option",
				"people.senior: not a people type of this option",
				"people: at least 1 person", "extras[0].quantity: 1 for a per person or included extra",
				"customer.fullName: 2 to 100 characters", "customer.phone", "customer.email",
				"status: CONFIRMED or NEW");
		assertError(client.post("/api/bookings", booking(this.today.minusDays(1), "{\"adult\":1}")), 400,
				"invalid_booking");
		assertError(client.post("/api/bookings", booking(day, "{\"adult\":17}")), 400, "invalid_booking");
		assertError(client.post("/api/bookings", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"08:00","people":{"adult":1},
				 "customer":{"fullName":"Emma","phone":"+33612345678"}}""".formatted(UUID.randomUUID(),
				this.groupOption, day)), 404, "product_not_found");

		// A closed day, then the seats limit.
		ok(client.put("/api/products/" + this.productId + "/calendar/days",
				"{\"dates\":[\"" + day + "\"],\"active\":false}"));
		HttpResponse<String> closed = client.post("/api/bookings", booking(day, "{\"adult\":1}"));
		assertError(closed, 400, "invalid_booking");
		assertThat(closed.body()).contains("tripDate: this day is closed");
		ok(client.put("/api/products/" + this.productId + "/calendar/days",
				"{\"dates\":[\"" + day + "\"],\"active\":true,\"seatsLimit\":5}"));
		created(client.post("/api/bookings", booking(day, "{\"adult\":3}")));
		HttpResponse<String> full = client.post("/api/bookings", booking(day, "{\"adult\":3}"));
		assertError(full, 409, "not_enough_seats");
		assertThat(full.body()).contains("2 seats left on " + day);
		JsonNode quote = ok(client.post("/api/bookings/quote", booking(day, "{\"adult\":3}")));
		assertThat(quote.get("ok").asBoolean()).isFalse();
		assertThat(quote.get("seatsLeft").asInt()).isEqualTo(2);
		assertThat(quote.get("problems").get(0).asString()).isEqualTo("2 seats left on " + day);
		assertThat(quote.get("price").get("total").decimalValue()).isEqualByComparingTo("60");
		JsonNode fits = ok(client.post("/api/bookings/quote", booking(day, "{\"adult\":2}")));
		assertThat(fits.get("ok").asBoolean()).isTrue();
		// A quote prices a draft: the customer may be empty.
		JsonNode noCustomer = ok(client.post("/api/bookings/quote", """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"08:00","people":{"adult":2}}"""
			.formatted(this.productId, this.groupOption, day)));
		assertThat(noCustomer.get("ok").asBoolean()).as(noCustomer.toString()).isTrue();
		assertThat(noCustomer.get("problems")).isEmpty();
		assertThat(noCustomer.get("price").get("total").decimalValue()).isEqualByComparingTo("40");
		created(client.post("/api/bookings", booking(day, "{\"adult\":2}")));
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM bookings", Integer.class)).isEqualTo(2);
	}

	@Test
	void editKeepsThePriceUnlessTheTripChanges() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		product(client);
		LocalDate day = this.today.plusDays(4);
		String id = created(client.post("/api/bookings", booking(day, "{\"adult\":2}"))).get("id").asString();

		// The product price goes up: a customer change keeps the booked price.
		ok(client.put("/api/products/" + this.productId + "/calendar/days", """
				{"dates":["%s","%s"],"price":{"direction":"raise","type":"amount","value":5}}""".formatted(day,
				day.plusDays(1))));
		JsonNode edited = ok(client.put("/api/bookings/" + id, booking(day, "{\"adult\":2}")
			.replace("Emma Laurent", "Emma L.")));
		assertThat(edited.get("customer").get("fullName").asString()).isEqualTo("Emma L.");
		assertThat(edited.get("price").get("total").decimalValue()).isEqualByComparingTo("40");

		// More people: calculated again with that day's price (25).
		JsonNode more = ok(client.put("/api/bookings/" + id, booking(day, "{\"adult\":3}").replace("Emma Laurent",
				"Emma L.")));
		assertThat(more.get("price").get("total").decimalValue()).isEqualByComparingTo("75");
		assertThat(more.get("status").asString()).isEqualTo("CONFIRMED");

		// History: old -> new, newest first.
		JsonNode history = more.get("history");
		assertThat(history.get(0).get("action").asString()).isEqualTo("BOOKING_UPDATED");
		assertThat(history.get(0).get("old").get("total").asString()).isEqualTo("40.00");
		assertThat(history.get(0).get("new").get("total").asString()).isEqualTo("75.00");
		assertThat(history.get(1).get("old").get("customerName").asString()).isEqualTo("Emma Laurent");
		assertThat(history.get(1).get("new").get("customerName").asString()).isEqualTo("Emma L.");
		assertThat(history.get(1).get("actor").get("name").asString()).isEqualTo("owner");

		// Cancelled: can't be edited.
		ok(client.post("/api/bookings/" + id + "/cancel", "{\"reason\":\"customer_request\"}"));
		assertError(client.put("/api/bookings/" + id, booking(day, "{\"adult\":3}")), 409, "invalid_status");
	}

	@Test
	void statusesAssignmentAndPayment() throws Exception {
		user("manager@example.com", Role.MANAGER);
		User rachid = fleet("rachid@example.com", "+212650123456");
		User youssef = fleet("youssef@example.com", "+212661234567");
		Client client = loggedIn("manager@example.com");
		product(client);
		LocalDate day = this.today.plusDays(6);
		String other = created(client.post("/api/bookings", booking(day, "{\"adult\":1}"))).get("id").asString();
		String id = created(client.post("/api/bookings", booking(day, "{\"adult\":2}").replace("\"people\"",
				"\"status\":\"NEW\",\"people\""))).get("id").asString();
		assertThat(ok(client.get("/api/bookings/" + id)).get("status").asString()).isEqualTo("NEW");

		assertError(client.post("/api/bookings/" + id + "/done", null), 409, "invalid_status");
		assertThat(ok(client.post("/api/bookings/" + id + "/confirm", null)).get("status").asString())
			.isEqualTo("CONFIRMED");
		assertError(client.post("/api/bookings/" + id + "/confirm", null), 409, "invalid_status");

		// Assign: Rachid is free, then busy with a second trip that day (allowed, flagged).
		JsonNode first = ok(client.put("/api/bookings/" + other + "/assignment",
				"{\"userId\":\"" + rachid.getId() + "\"}"));
		assertThat(first.get("busy").asBoolean()).isFalse();
		assertThat(first.get("whatsappUrl").asString()).startsWith("https://wa.me/212650123456?text=");
		assertThat(first.get("previous").isNull()).isTrue();
		String comfort = this.jdbc.queryForObject("SELECT id::text FROM vehicle_classes WHERE name = 'Comfort'",
				String.class);
		JsonNode busy = ok(client.put("/api/bookings/" + id + "/assignment",
				"{\"userId\":\"" + rachid.getId() + "\",\"vehicleClassId\":\"" + comfort + "\"}"));
		assertThat(busy.get("busy").asBoolean()).isTrue();
		assertThat(busy.get("busyTrips").get(0).get("bookingId").asString()).isEqualTo(other);
		assertThat(busy.get("booking").get("status").asString()).isEqualTo("ASSIGNED");
		assertThat(busy.get("booking").get("vehicleClass").get("name").asString()).isEqualTo("Comfort");
		JsonNode fleet = ok(client.get("/api/bookings/fleet?date=" + day));
		assertThat(fleet).hasSize(2);
		assertThat(fleet.get(0).get("name").asString()).isEqualTo("rachid");
		assertThat(fleet.get(0).get("trips")).hasSize(2);
		assertThat(fleet.get(1).get("trips")).isEmpty();

		// Reassign: the answer gives the first driver back, with a WhatsApp link.
		JsonNode reassigned = ok(client.put("/api/bookings/" + id + "/assignment",
				"{\"userId\":\"" + youssef.getId() + "\"}"));
		assertThat(reassigned.get("previous").get("id").asString()).isEqualTo(rachid.getId().toString());
		assertThat(reassigned.get("previous").get("whatsappUrl").asString())
			.startsWith("https://wa.me/212650123456?text=").contains("no%20longer%20yours");
		assertThat(reassigned.get("booking").get("assignedTo").get("name").asString()).isEqualTo("youssef");
		assertError(client.put("/api/bookings/" + id + "/assignment", "{\"userId\":\"" + UUID.randomUUID() + "\"}"),
				400, "invalid_assignment");
		assertThat(ok(client.delete("/api/bookings/" + id + "/assignment")).get("status").asString())
			.isEqualTo("CONFIRMED");

		// Payment by hand.
		JsonNode deposit = ok(client.put("/api/bookings/" + id + "/payment", "{\"method\":\"CASH\",\"paymentStatus\":\"DEPOSIT_PAID\"}"));
		assertThat(deposit.get("price").get("amountPaid").decimalValue()).isEqualByComparingTo("12");
		assertThat(deposit.get("price").get("leftToPay").decimalValue()).isEqualByComparingTo("28");
		assertError(client.put("/api/bookings/" + id + "/payment",
				"{\"method\":\"CASH\",\"paymentStatus\":\"FULLY_PAID\",\"amountPaid\":41}"), 400, "invalid_payment");

		// Cancel: the seats go back.
		assertError(client.post("/api/bookings/" + id + "/cancel", "{\"reason\":\"other\"}"), 400, "invalid_cancel");
		JsonNode cancelled = ok(client.post("/api/bookings/" + id + "/cancel",
				"{\"reason\":\"weather\",\"note\":\"Storm\"}"));
		assertThat(cancelled.get("status").asString()).isEqualTo("CANCELLED");
		assertThat(cancelled.get("cancel").get("reason").asString()).isEqualTo("weather");
		assertThat(cancelled.get("seatsThatDay").get("taken").asInt()).isEqualTo(1);
		assertError(client.post("/api/bookings/" + id + "/cancel", "{\"reason\":\"weather\"}"), 409,
				"invalid_status");

		assertThat(this.jdbc.queryForList("""
				SELECT action FROM audit_log WHERE target_type = 'BOOKING' AND target_id = ? AND category = 'OPERATIONS'
				ORDER BY id""", String.class, id)).containsExactly("BOOKING_CREATED", "BOOKING_CONFIRMED",
						"BOOKING_ASSIGNED", "BOOKING_ASSIGNED", "BOOKING_UNASSIGNED", "BOOKING_PAYMENT_CHANGED",
						"BOOKING_CANCELLED");
	}

	@Test
	void listSearchFiltersAndCounts() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = fleet("driver@example.com", null);
		Client client = loggedIn("owner@example.com");
		product(client);
		String a = created(client.post("/api/bookings", booking(this.today.plusDays(1), "{\"adult\":1}"))).get("id")
			.asString();
		String b = created(client.post("/api/bookings", booking(this.today.plusDays(10), "{\"adult\":2}")
			.replace("Emma Laurent", "Karim Benali")
			.replace("+33 6 12 34 56 78", "+212 650 999888")
			.replace("\"people\"", "\"status\":\"NEW\",\"people\""))).get("id").asString();
		ok(client.put("/api/bookings/" + a + "/assignment", "{\"userId\":\"" + driver.getId() + "\"}"));
		// A booking added by hand is seen by its author; one from the form is not (yet).
		assertThat(ok(client.get("/api/bookings")).get("items").get(0).get("seen").asBoolean()).isTrue();
		this.jdbc.update("UPDATE bookings SET seen_at = NULL WHERE id = ?::uuid", b);

		JsonNode all = ok(client.get("/api/bookings"));
		assertThat(all.get("totalItems").asLong()).isEqualTo(2);
		assertThat(all.get("items").get(0).get("id").asString()).isEqualTo(b);
		assertThat(all.get("items").get(0).get("seen").asBoolean()).isFalse();
		// Not a transfer (owner, 2026-12-31: the row says so for the details skeleton).
		assertThat(all.get("items").get(0).get("transfer").asBoolean()).isFalse();
		assertThat(all.get("counts").get("all").asLong()).isEqualTo(2);
		assertThat(all.get("counts").get("NEW").asLong()).isEqualTo(1);
		assertThat(all.get("counts").get("ASSIGNED").asLong()).isEqualTo(1);
		assertThat(all.get("counts").get("toCheck").asLong()).isZero();

		assertThat(ids(ok(client.get("/api/bookings?search=karim")))).containsExactly(b);
		assertThat(ids(ok(client.get("/api/bookings?search=650999")))).containsExactly(b);
		String reference = ok(client.get("/api/bookings/" + a)).get("reference").asString();
		// A search with 3+ digits also looks in phones: give B a phone made of one digit that is not in A's reference,
		// so the random reference can never match it.
		char unused = "0123456789".chars().mapToObj((c) -> (char) c).filter((c) -> reference.indexOf(c) < 0)
			.findFirst().orElseThrow();
		this.jdbc.update("UPDATE bookings SET customer_phone = ? WHERE id = ?::uuid", "+" + String.valueOf(unused).repeat(11),
				b);
		assertThat(ids(ok(client.get("/api/bookings?search=" + reference.toLowerCase())))).containsExactly(a);
		JsonNode onlyNew = ok(client.get("/api/bookings?status=NEW"));
		assertThat(ids(onlyNew)).containsExactly(b);
		assertThat(onlyNew.get("counts").get("all").asLong()).isEqualTo(2);
		assertThat(ids(ok(client.get("/api/bookings?assignedTo=none")))).containsExactly(b);
		assertThat(ids(ok(client.get("/api/bookings?assignedTo=" + driver.getId())))).containsExactly(a);
		assertThat(ids(ok(client.get("/api/bookings?from=" + this.today.plusDays(5) + "&sort=tripDate"))))
			.containsExactly(b);
		assertThat(ids(ok(client.get("/api/bookings?productId=" + this.productId + "&sort=tripDate"))))
			.containsExactly(a, b);
		assertThat(ids(ok(client.get("/api/bookings?categoryId=" + parentCategory())))).hasSize(2);
		assertThat(ok(client.get("/api/bookings/" + b)).get("seen").asBoolean()).isTrue();
		assertError(client.get("/api/bookings?status=LOST"), 400, "invalid_filter");
		assertError(client.get("/api/bookings?sort=price"), 400, "invalid_filter");
	}

	@Test
	void doneBookingsAreOnlyInTheArchive() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		product(client);
		String open = created(client.post("/api/bookings", booking(this.today.plusDays(1), "{\"adult\":1}")))
			.get("id").asString();
		String fresh = created(client.post("/api/bookings", booking(this.today.plusDays(2), "{\"adult\":1}")
			.replace("\"people\"", "\"status\":\"NEW\",\"people\""))).get("id").asString();
		String doneEmma = created(client.post("/api/bookings", booking(this.today.plusDays(3), "{\"adult\":1}")))
			.get("id").asString();
		String doneKarim = created(client.post("/api/bookings", booking(this.today.plusDays(9), "{\"adult\":1}")
			.replace("Emma Laurent", "Karim Benali"))).get("id").asString();
		this.jdbc.update("UPDATE bookings SET status = 'DONE' WHERE id IN (?::uuid, ?::uuid)", doneEmma, doneKarim);

		// The normal list: never DONE, in the items or the counts (status=DONE = empty).
		JsonNode all = ok(client.get("/api/bookings?sort=tripDate"));
		assertThat(ids(all)).containsExactly(open, fresh);
		assertThat(all.get("totalItems").asLong()).isEqualTo(2);
		assertThat(all.get("counts").get("all").asLong()).isEqualTo(2);
		assertThat(all.get("counts").get("DONE").asLong()).isZero();
		assertThat(all.get("counts").get("NEW").asLong()).isEqualTo(1);
		assertThat(all.get("counts").get("archived").asLong()).isEqualTo(2);
		JsonNode doneTab = ok(client.get("/api/bookings?status=DONE"));
		assertThat(doneTab.get("items")).isEmpty();
		assertThat(doneTab.get("totalItems").asLong()).isZero();
		assertThat(ids(ok(client.get("/api/bookings?search=karim")))).isEmpty();
		assertThat(ok(client.get("/api/bookings?search=karim")).get("counts").get("archived").asLong()).isEqualTo(1);

		// The archive: only DONE, with the same filters, paging and sort.
		JsonNode archive = ok(client.get("/api/bookings?archived=true&sort=tripDate"));
		assertThat(ids(archive)).containsExactly(doneEmma, doneKarim);
		assertThat(archive.get("totalItems").asLong()).isEqualTo(2);
		assertThat(archive.get("counts").get("all").asLong()).isEqualTo(2);
		assertThat(archive.get("counts").get("DONE").asLong()).isEqualTo(2);
		assertThat(archive.get("counts").get("NEW").asLong()).isZero();
		assertThat(archive.get("counts").get("archived").asLong()).isEqualTo(2);
		assertThat(ids(ok(client.get("/api/bookings?archived=true&sort=-tripDate")))).containsExactly(doneKarim, doneEmma);
		assertThat(ids(ok(client.get("/api/bookings?archived=true&search=karim")))).containsExactly(doneKarim);
		assertThat(ids(ok(client.get("/api/bookings?archived=true&from=" + this.today.plusDays(5))))).containsExactly(
				doneKarim);
		assertThat(ids(ok(client.get("/api/bookings?archived=true&productId=" + this.productId)))).hasSize(2);
		assertThat(ids(ok(client.get("/api/bookings?archived=true&assignedTo=none")))).hasSize(2);
		JsonNode paged = ok(client.get("/api/bookings?archived=true&sort=tripDate&size=1&page=1"));
		assertThat(ids(paged)).containsExactly(doneKarim);
		assertThat(paged.get("totalPages").asInt()).isEqualTo(2);
		assertThat(ids(ok(client.get("/api/bookings?archived=true&status=NEW")))).isEmpty();
		// archived=false is the normal list.
		assertThat(ids(ok(client.get("/api/bookings?archived=false&sort=tripDate")))).containsExactly(open, fresh);
		// A DONE booking still opens by id.
		assertThat(ok(client.get("/api/bookings/" + doneEmma)).get("status").asString()).isEqualTo("DONE");
	}

	@Test
	void theAmountPaidIsTheTruthAndTheStatusFollows() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		product(client);
		LocalDate day = this.today.plusDays(6);
		// 2 adults x 20 = 40, deposit 30 % = 12.
		String id = created(client.post("/api/bookings", booking(day, "{\"adult\":2}"))).get("id").asString();
		String path = "/api/bookings/" + id + "/payment";

		// "Other amount": the status is derived.
		JsonNode partly = ok(client.put(path, "{\"method\":\"CASH\",\"amountPaid\":25}"));
		assertThat(partly.get("paymentStatus").asString()).isEqualTo("PARTIALLY_PAID");
		assertThat(partly.get("price").get("amountPaid").decimalValue()).isEqualByComparingTo("25");
		assertThat(partly.get("price").get("leftToPay").decimalValue()).isEqualByComparingTo("15");
		assertThat(ok(client.put(path, "{\"method\":\"CASH\",\"amountPaid\":12}")).get("paymentStatus").asString()).isEqualTo("DEPOSIT_PAID");
		assertThat(ok(client.put(path, "{\"method\":\"CASH\",\"amountPaid\":40}")).get("paymentStatus").asString()).isEqualTo("FULLY_PAID");
		assertThat(ok(client.put(path, "{\"method\":\"CASH\",\"amountPaid\":0}")).get("paymentStatus").asString()).isEqualTo("UNPAID");
		// A menu choice sets the amount; a status that contradicts the amount is refused.
		assertThat(ok(client.put(path, "{\"method\":\"CASH\",\"paymentStatus\":\"FULLY_PAID\"}")).get("price").get("amountPaid")
			.decimalValue()).isEqualByComparingTo("40");
		assertError(client.put(path, "{\"method\":\"CASH\",\"paymentStatus\":\"DEPOSIT_PAID\",\"amountPaid\":20}"), 400,
				"payment_mismatch");
		assertError(client.put(path, "{\"method\":\"CASH\",\"paymentStatus\":\"PARTIALLY_PAID\"}"), 400, "invalid_payment");
		assertError(client.put(path, "{}"), 400, "invalid_payment");
		assertThat(ok(client.put(path, "{\"method\":\"CASH\",\"paymentStatus\":\"PARTIALLY_PAID\",\"amountPaid\":30}"))
			.get("paymentStatus").asString()).isEqualTo("PARTIALLY_PAID");
		// Every change is logged with old -> new amount and status.
		assertThat(this.jdbc.queryForObject("""
				SELECT new_value::text FROM audit_log WHERE action = 'BOOKING_PAYMENT_CHANGED' AND target_id = ?
				ORDER BY id DESC LIMIT 1""", String.class, id)).contains("\"amountPaid\": \"30.00\"",
						"\"paymentStatus\": \"PARTIALLY_PAID\"");
		// The same payment again: no new entry.
		int entries = this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'BOOKING_PAYMENT_CHANGED' AND target_id = ?", Integer.class, id);
		ok(client.put(path, "{\"method\":\"CASH\",\"amountPaid\":30}"));
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'BOOKING_PAYMENT_CHANGED' AND target_id = ?", Integer.class,
				id)).isEqualTo(entries);

		// The total changes (an edit): the status follows the amount paid. 30 of 20 = fully paid (capped).
		JsonNode edited = ok(client.put("/api/bookings/" + id, booking(day, "{\"adult\":1}")));
		assertThat(edited.get("paymentStatus").asString()).isEqualTo("FULLY_PAID");
		assertThat(edited.get("price").get("amountPaid").decimalValue()).isEqualByComparingTo("20");
		assertThat(ok(client.get("/api/bookings?paymentStatus=FULLY_PAID")).get("items")).hasSize(1);
		assertThat(ok(client.get("/api/bookings?paymentStatus=PARTIALLY_PAID")).get("items")).isEmpty();

		// Cancelled: no payment change, nothing left to pay.
		JsonNode cancelled = ok(client.post("/api/bookings/" + id + "/cancel", "{\"reason\":\"weather\"}"));
		assertThat(cancelled.get("price").get("leftToPay").isNull()).isTrue();
		assertThat(cancelled.get("cardText").asString()).doesNotContain("Left to pay");
		assertError(client.put(path, "{\"method\":\"CASH\",\"amountPaid\":0}"), 400, "booking_cancelled");
	}

	@Test
	void theDayAfterTheTripTheBookingLocks() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = fleet("driver@example.com", null);
		Client client = loggedIn("owner@example.com");
		product(client);
		LocalDate day = this.today.plusDays(1);
		String assigned = created(client.post("/api/bookings", booking(day, "{\"adult\":2}"))).get("id").asString();
		ok(client.put("/api/bookings/" + assigned + "/assignment", "{\"userId\":\"" + driver.getId() + "\"}"));
		ok(client.put("/api/bookings/" + assigned + "/payment", "{\"method\":\"CASH\",\"paymentStatus\":\"DEPOSIT_PAID\"}"));
		String fresh = created(client.post("/api/bookings", booking(day, "{\"adult\":1}")
			.replace("\"people\"", "\"status\":\"NEW\",\"people\""))).get("id").asString();
		String cancelled = created(client.post("/api/bookings", booking(day, "{\"adult\":1}"))).get("id").asString();
		ok(client.post("/api/bookings/" + cancelled + "/cancel", "{\"reason\":\"duplicate\"}"));
		// The trip was yesterday.
		this.jdbc.update("UPDATE bookings SET trip_date = ?", java.sql.Date.valueOf(this.today.minusDays(1)));

		// Before the job runs, a passed booking is already read only.
		assertError(client.post("/api/bookings/" + assigned + "/cancel", "{\"reason\":\"weather\"}"), 409,
				"booking_locked");

		assertThat(this.bookingService.lockPast()).isEqualTo(2);
		JsonNode locked = ok(client.get("/api/bookings/" + assigned));
		assertThat(locked.get("status").asString()).isEqualTo("DONE");
		assertThat(locked.get("paymentStatus").asString()).isEqualTo("FULLY_PAID");
		assertThat(locked.get("paidBySystem").asBoolean()).isTrue();
		assertThat(locked.get("price").get("leftToPay").decimalValue()).isEqualByComparingTo("0");
		assertThat(locked.get("locked").asBoolean()).isTrue();
		assertThat(locked.get("history").get(0).get("action").asString()).isEqualTo("BOOKING_LOCKED");
		assertThat(locked.get("history").get(0).get("system").asBoolean()).isTrue();
		assertError(client.put("/api/bookings/" + assigned + "/payment", "{\"method\":\"CASH\",\"paymentStatus\":\"UNPAID\"}"), 409,
				"booking_locked");
		JsonNode cancelledNow = ok(client.get("/api/bookings/" + cancelled));
		assertThat(cancelledNow.get("status").asString()).isEqualTo("CANCELLED");
		assertThat(cancelledNow.get("paymentStatus").asString()).isEqualTo("UNPAID");
		assertThat(cancelledNow.get("locked").asBoolean()).isTrue();

		// NEW after the trip: "to check", not locked; it can still be cancelled.
		JsonNode toCheck = ok(client.get("/api/bookings/" + fresh));
		assertThat(toCheck.get("status").asString()).isEqualTo("NEW");
		assertThat(toCheck.get("toCheck").asBoolean()).isTrue();
		assertThat(toCheck.get("locked").asBoolean()).isFalse();
		assertThat(ok(client.get("/api/bookings")).get("counts").get("toCheck").asLong()).isEqualTo(1);
		assertThat(ids(ok(client.get("/api/bookings?toCheck=true")))).containsExactly(fresh);
		assertThat(this.bookingService.lockPast()).isZero();

		// The driver sees it in the past trips.
		Client driverClient = loggedIn("driver@example.com");
		assertThat(ok(driverClient.get("/api/fleet/trips?when=past")).get(0).get("status").asString())
			.isEqualTo("DONE");
		assertThat(this.jdbc.queryForObject(
				"SELECT actor_type FROM audit_log WHERE action = 'BOOKING_LOCKED' AND target_id = ?", String.class,
				assigned)).isEqualTo("SYSTEM");
	}

	// ---------------------------------------------------------------- helpers

	private User fleet(String email, String phone) {
		User user = user(email, Role.FLEET);
		if (phone != null) {
			this.jdbc.update("UPDATE users SET phone = ? WHERE id = ?", phone, user.getId());
		}
		return user;
	}

	/** A product: adult 20 / child 10 (group), 60 / 30 (private), lunch per person, guide per group. */
	private void product(Client client) throws Exception {
		String tours = category("Tours", null);
		String dayTrips = category("Day trips", tours);
		JsonNode product = created(client.post("/api/products", """
				{"name":"Ourika valley day trip","categoryId":"%s",
				 "peopleTypes":[{"code":"adult","enabled":true,"minAge":18,"maxAge":99,"minCount":1,"maxCount":16},
				                {"code":"child","enabled":true,"minAge":10,"maxAge":17}],
				 "options":[
				   {"name":"Group tour","tier":"CLASSIC","privacy":"shared","startTimes":["08:00","09:30"],
				    "prices":[{"peopleType":"adult","price":20},{"peopleType":"child","price":10}]},
				   {"name":"Private tour","tier":"CLASSIC","privacy":"shared","startTimes":["08:00"],
				    "prices":[{"peopleType":"adult","price":60},{"peopleType":"child","price":30}]}],
				 "pickup":{"available":true},
				 "capacity":{"minPeople":1,"maxPeople":16,"seatsPerDay":30},
				 "payment":{"depositType":"percent","depositValue":30,"allowFullPayment":true},
				 "extras":[{"name":"Lunch","type":"food_drinks","item":"lunch","pricing":"perPerson","price":10},
				           {"name":"Guide","type":"other","pricing":"perGroup","price":30}]}""".formatted(dayTrips)));
		this.productId = product.get("id").asString();
		this.groupOption = product.get("options").get(0).get("id").asString();
		this.privateOption = product.get("options").get(1).get("id").asString();
		this.lunch = product.get("extras").get(0).get("id").asString();
		this.guide = product.get("extras").get(1).get("id").asString();
	}

	private String booking(LocalDate day, String people) {
		return """
				{"productId":"%s","optionId":"%s","tripDate":"%s","startTime":"08:00","people":%s,
				 "customer":{"fullName":"Emma Laurent","phone":"+33 6 12 34 56 78"}}""".formatted(this.productId,
				this.groupOption, day, people);
	}

	private String category(String name, String parentId) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, parent_id, created_at, updated_at)
				VALUES (?, ?, 1, true, ?::uuid, now(), now())""", id, name, parentId);
		return id.toString();
	}

	private String parentCategory() {
		return this.jdbc.queryForObject("SELECT id::text FROM categories WHERE parent_id IS NULL", String.class);
	}

	private String channel(String name, String code) {
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO channels (id, name, code, active, built_in, created_at, updated_at)
				VALUES (?, ?, ?, true, false, now(), now())""", id, name, code);
		return id.toString();
	}

	private static List<String> ids(JsonNode page) {
		List<String> ids = new java.util.ArrayList<>();
		page.get("items").forEach((item) -> ids.add(item.get("id").asString()));
		return ids;
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
