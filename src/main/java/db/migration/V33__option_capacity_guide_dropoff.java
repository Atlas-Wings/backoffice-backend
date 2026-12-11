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
 * Option capacity, guide and drop-off (design/option-capacity-guide-dropoff), inside products.options:
 * <ul>
 * <li>every option gets capacity = a copy of its product's (min_people, max_people, seats_per_day);</li>
 * <li>a product with a "guide" extra: every option gets guide {provided: true, type: local, languages: [],
 * included: false, price: that extra's price}, and the guide extra leaves extras; else guide {provided: false};</li>
 * <li>every option gets dropoff {mode: none}.</li>
 * </ul>
 * The product-level capacity columns stay as they are. Bookings keep their stored copies.
 */
public class V33__option_capacity_guide_dropoff extends BaseJavaMigration {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Override
	public void migrate(Context context) throws Exception {
		Connection connection = context.getConnection();
		List<Object[]> changes = new ArrayList<>();
		try (Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery(
						"SELECT id, options::text, extras::text, min_people, max_people, seats_per_day FROM products")) {
			while (rows.next()) {
				ArrayNode options = (ArrayNode) JSON.readTree(rows.getString(2));
				JsonNode extrasNode = JSON.readTree(rows.getString(3));
				ArrayNode extras = JSON.createArrayNode();
				JsonNode guideExtra = null;
				for (JsonNode extra : extrasNode) {
					if (extra.path("type").isString() && "guide".equals(extra.path("type").asString())) {
						if (guideExtra == null) {
							guideExtra = extra;
						}
					}
					else {
						extras.add(extra);
					}
				}
				for (JsonNode node : options) {
					ObjectNode option = (ObjectNode) node;
					if (!option.has("capacity") || option.get("capacity").isNull()) {
						ObjectNode capacity = option.putObject("capacity");
						capacity.put("minPeople", rows.getInt(4));
						capacity.put("maxPeople", rows.getInt(5));
						capacity.put("seatsPerDay", rows.getInt(6));
					}
					if (!option.has("guide") || option.get("guide").isNull()) {
						ObjectNode guide = option.putObject("guide");
						guide.put("provided", guideExtra != null);
						if (guideExtra != null) {
							guide.put("type", "local");
							guide.putArray("languages");
							guide.putNull("otherLanguage");
							guide.put("included", false);
							JsonNode price = guideExtra.get("price");
							if (price != null && price.isNumber()) {
								guide.put("price", price.decimalValue());
							}
							else {
								guide.put("price", java.math.BigDecimal.ZERO.setScale(2));
							}
						}
						else {
							guide.putNull("type");
							guide.putArray("languages");
							guide.putNull("otherLanguage");
							guide.putNull("included");
							guide.putNull("price");
						}
					}
					if (!option.has("dropoff") || option.get("dropoff").isNull()) {
						ObjectNode dropoff = option.putObject("dropoff");
						dropoff.put("mode", "none");
						dropoff.putNull("place");
						dropoff.putNull("address");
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

}
