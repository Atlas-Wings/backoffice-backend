package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * People pricing per option (design/option-schedule-people-info, owner: existing options become Travelers):
 * <ul>
 * <li>every option without "people" gets {mode: travelers, types: []} and ONE price {peopleType: traveler},
 * taken from its Adult price (else its lowest price), with that same entry's oldPrice;</li>
 * <li>every extra with per-type prices (a meal per person) gets one price per person: its Adult price (else
 * its lowest), and no peopleTypePrices.</li>
 * </ul>
 * Bookings keep their stored lines. Safe to run twice (options with "people" are left alone).
 */
public class V42__option_people_travelers extends BaseJavaMigration {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Override
	public void migrate(Context context) throws Exception {
		Connection connection = context.getConnection();
		List<Object[]> changes = new ArrayList<>();
		try (Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("SELECT id, options::text, extras::text FROM products")) {
			while (rows.next()) {
				ArrayNode options = (ArrayNode) JSON.readTree(rows.getString(2));
				for (JsonNode node : options) {
					ObjectNode option = (ObjectNode) node;
					if (option.has("people") && !option.get("people").isNull()) {
						continue;
					}
					JsonNode chosen = pick(option.path("prices"), "peopleType", "price");
					ArrayNode prices = option.putArray("prices");
					if (chosen != null) {
						ObjectNode price = prices.addObject();
						price.put("peopleType", "traveler");
						price.set("price", chosen.get("price"));
						price.set("oldPrice", chosen.has("oldPrice") ? chosen.get("oldPrice") : JSON.nullNode());
					}
					ObjectNode people = option.putObject("people");
					people.put("mode", "travelers");
					people.putArray("types");
				}
				ArrayNode extras = (ArrayNode) JSON.readTree(rows.getString(3));
				for (JsonNode node : extras) {
					ObjectNode extra = (ObjectNode) node;
					JsonNode typePrices = extra.get("peopleTypePrices");
					if (typePrices != null && typePrices.isArray() && !typePrices.isEmpty()) {
						JsonNode chosen = pick(typePrices, "peopleType", "price");
						extra.set("price", (chosen != null) ? chosen.get("price") : JSON.nullNode());
						extra.putNull("peopleTypePrices");
					}
				}
				changes.add(new Object[] { options.toString(), extras.toString(), rows.getObject(1, UUID.class) });
			}
		}
		try (PreparedStatement update = connection
			.prepareStatement("UPDATE products SET options = ?::jsonb, extras = ?::jsonb WHERE id = ?")) {
			for (Object[] change : changes) {
				update.setString(1, (String) change[0]);
				update.setString(2, (String) change[1]);
				update.setObject(3, change[2]);
				update.executeUpdate();
			}
		}
	}

	/** The adult entry, else the one with the lowest price; null when there is none. */
	private static JsonNode pick(JsonNode entries, String typeKey, String priceKey) {
		JsonNode lowest = null;
		for (JsonNode entry : entries) {
			if ("adult".equals(entry.path(typeKey).isString() ? entry.path(typeKey).asString() : null)) {
				return entry;
			}
			JsonNode price = entry.get(priceKey);
			if (price != null && price.isNumber() && (lowest == null
					|| price.decimalValue().compareTo(lowest.get(priceKey).decimalValue()) < 0)) {
				lowest = entry;
			}
		}
		return lowest;
	}


}
