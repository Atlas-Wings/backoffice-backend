package ma.atlaswings.backoffice.transfer;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The system product "Transfer" (V51): transfer bookings point to it, one option per type. Hidden from the products
 * list and the booking form; it can't be edited or deleted. Made again here when missing (a fresh test database).
 */
@Component
public class TransferCatalog {

	public static final String SYSTEM_KEY = "transfer";

	static final UUID PRODUCT_ID = UUID.fromString("5e000000-0000-4000-8000-000000000001");

	static final UUID CATEGORY_ID = UUID.fromString("5d000000-0000-4000-8000-000000000001");

	/** type -> {option id, option name}. */
	static final Map<String, Option> OPTIONS = Map.of(
			"airport", new Option(UUID.fromString("5a000000-0000-4000-8000-000000000001"), "Airport transfer"),
			"cityToCity", new Option(UUID.fromString("5a000000-0000-4000-8000-000000000002"), "City to city"),
			"inCity", new Option(UUID.fromString("5a000000-0000-4000-8000-000000000003"), "In the city"),
			"golf", new Option(UUID.fromString("5a000000-0000-4000-8000-000000000004"), "Golf transfer"));

	static final List<String> TYPES = List.of("airport", "cityToCity", "inCity", "golf");

	private static final String OPTIONS_JSON = """
			[{"id": "5a000000-0000-4000-8000-000000000001", "name": "Airport transfer", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}, {"id": "5a000000-0000-4000-8000-000000000002", "name": "City to city", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}, {"id": "5a000000-0000-4000-8000-000000000003", "name": "In the city", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}, {"id": "5a000000-0000-4000-8000-000000000004", "name": "Golf transfer", "description": null, "durationMinutes": null, "startTimes": [], "included": [], "notIncluded": [], "prices": [{"peopleType": "traveler", "price": 0.0, "oldPrice": null}], "pickup": {"mode": "none", "note": null, "places": [], "center": null, "rings": []}, "capacity": {"minPeople": 1, "maxPeople": 60, "seatsPerDay": null}, "guide": {"provided": false, "type": null, "languages": [], "otherLanguage": null, "included": null, "price": null}, "dropoff": {"mode": "none", "place": null, "address": null}, "privacy": "private", "itinerary": null, "schedule": {"weekdays": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"], "mode": "open", "times": [], "windows": [{"from": "00:00", "to": "23:59"}], "everyMinutes": null}, "people": {"mode": "travelers", "types": [], "vehicles": []}, "perkIds": []}]""";

	private final JdbcTemplate jdbc;

	public TransferCatalog(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	record Option(UUID id, String name) {
	}

	/** The system product's id; made (with its category) when missing. */
	UUID productId() {
		List<UUID> found = this.jdbc.queryForList("SELECT id FROM products WHERE system_key = ?", UUID.class, SYSTEM_KEY);
		if (!found.isEmpty()) {
			return found.get(0);
		}
		List<UUID> categories = this.jdbc.queryForList(
				"SELECT id FROM categories WHERE lower(name) = 'transfers' ORDER BY created_at LIMIT 1", UUID.class);
		UUID category;
		if (categories.isEmpty()) {
			boolean form = !this.jdbc.queryForList("SELECT key FROM booking_forms WHERE key = 'transfer'", String.class)
				.isEmpty();
			this.jdbc.update("""
					INSERT INTO categories (id, name, description, display_order, active, parent_id, booking_form_key,
					                        created_at, updated_at)
					VALUES (?, 'Transfers', 'Airport, city and golf transfers (transfer form).',
					        coalesce((SELECT max(display_order) FROM categories WHERE parent_id IS NULL), 0) + 1, TRUE,
					        NULL, ?, now(), now())""", CATEGORY_ID, form ? "transfer" : null);
			category = CATEGORY_ID;
		}
		else {
			category = categories.get(0);
		}
		this.jdbc.update("""
				INSERT INTO products (id, name, category_id, overview, highlights, included, not_included, need_to_know,
				                      trust_signals, people_types, options, pickup, min_people, max_people, seats_per_day,
				                      price_from, payment, extras, active, created_at, updated_at, slug, system_key)
				VALUES (?, 'Transfer', ?, 'Bookings from the transfer form (system product).', '[]', '[]', '[]',
				        '{"whatToBring":[],"notAllowed":[],"accessibility":[],"additionalInfo":[]}', '[]', '[]',
				        ?::jsonb, '{"available":false,"note":null}', 1, 60, NULL, 0.00,
				        '{"depositType":"none","depositValue":null,"allowFullPayment":true}', '[]', TRUE, now(), now(),
				        CASE WHEN EXISTS (SELECT 1 FROM products WHERE slug = 'transfer') THEN 'transfer-system'
				             ELSE 'transfer' END, ?)
				ON CONFLICT DO NOTHING""", PRODUCT_ID, category, OPTIONS_JSON.strip(), SYSTEM_KEY);
		return this.jdbc.queryForObject("SELECT id FROM products WHERE system_key = ?", UUID.class, SYSTEM_KEY);
	}

}
