package ma.atlaswings.backoffice.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Categories as a tree with unlimited levels: deep trees, unique names per parent, order per
 * parent, visible through every ancestor, drag-and-drop moves (any level, no cycles).
 */
class SubCategoriesIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String PATH = "/api/config/categories";

	private Client client;

	@BeforeEach
	void owner() throws Exception {
		this.jdbc.update("DELETE FROM products");
		this.jdbc.update("DELETE FROM categories");
		user("owner@example.com", Role.OWNER);
		this.client = loggedIn("owner@example.com");
	}

	@Test
	void existingCategoriesBecomeTopLevelWithNoChildren() throws Exception {
		// A row as it was before sub-categories (no parent).
		this.jdbc.update("""
				INSERT INTO categories (id, name, display_order, active, created_at, updated_at)
				VALUES (gen_random_uuid(), 'Transport', 1, true, now(), now())""");

		JsonNode list = json(this.client.get(PATH));

		assertThat(list.size()).isEqualTo(1);
		assertThat(list.get(0).get("parentId").isNull()).isTrue();
		assertThat(list.get(0).get("visible").asBoolean()).isTrue();
		assertThat(list.get(0).get("children").size()).isZero();
	}

	@Test
	void deepTreeWithOrderPerParent() throws Exception {
		String transport = create(null, "Transport");
		String tours = create(null, "Tours");
		String airport = create(transport, "Airport");
		create(transport, "City");
		String terminal1 = create(airport, "Terminal 1");
		create(airport, "Terminal 2");
		String gateA = create(terminal1, "Gate A");

		JsonNode list = json(this.client.get(PATH));
		assertThat(names(list)).containsExactly("Transport", "Tours");
		JsonNode airportNode = list.get(0).get("children").get(0);
		assertThat(airportNode.get("name").asString()).isEqualTo("Airport");
		assertThat(names(airportNode.get("children"))).containsExactly("Terminal 1", "Terminal 2");
		JsonNode terminalNode = airportNode.get("children").get(0);
		assertThat(terminalNode.get("parentId").asString()).isEqualTo(airport);
		assertThat(names(terminalNode.get("children"))).containsExactly("Gate A");
		assertThat(terminalNode.get("children").get(0).get("displayOrder").asInt()).isEqualTo(1);
		assertThat(list.get(1).get("children").size()).isZero();

		// One item comes with everything below it.
		assertThat(names(json(this.client.get(PATH + "/" + airport)).get("children"))).containsExactly("Terminal 1",
				"Terminal 2");
		assertThat(json(this.client.get(PATH + "/" + gateA)).get("parentId").asString()).isEqualTo(terminal1);

		// Reorder inside one parent, at any level.
		String terminal2 = list.get(0).get("children").get(0).get("children").get(1).get("id").asString();
		assertThat(names(json(this.client.put(PATH + "/order",
				"{\"parentId\":\"" + airport + "\",\"ids\":[\"" + terminal2 + "\",\"" + terminal1 + "\"]}"))))
			.containsExactly("Terminal 2", "Terminal 1");
		assertError(this.client.put(PATH + "/order",
				"{\"parentId\":\"" + airport + "\",\"ids\":[\"" + terminal2 + "\",\"" + tours + "\"]}"), 400,
				"invalid_order");
	}

	@Test
	void namesAreUniqueInsideAParent() throws Exception {
		String transport = create(null, "Transport");
		String tours = create(null, "Tours");
		String privateRides = create(transport, "Private");

		assertThat(this.client.post(PATH, body(tours, "Private")).statusCode()).isEqualTo(201);
		assertThat(this.client.post(PATH, body(privateRides, "Private")).statusCode()).isEqualTo(201);
		assertError(this.client.post(PATH, body(transport, "PRIVATE")), 409, "category_name_taken");
		assertError(this.client.post(PATH, body(null, "tours")), 409, "category_name_taken");
		assertError(this.client.post(PATH, body(java.util.UUID.randomUUID().toString(), "Lost")), 400,
				"invalid_parent");
	}

	@Test
	void hiddenThroughAGrandparent() throws Exception {
		String transport = create(null, "Transport");
		String airport = create(transport, "Airport");
		String terminal = create(airport, "Terminal 1");

		JsonNode off = json(this.client.post(PATH + "/" + transport + "/deactivate", null));
		assertThat(off.get("visible").asBoolean()).isFalse();
		JsonNode terminalNode = json(this.client.get(PATH + "/" + terminal));
		assertThat(terminalNode.get("active").asBoolean()).isTrue();
		assertThat(terminalNode.get("visible").asBoolean()).isFalse();
		JsonNode tree = json(this.client.get(PATH)).get(0);
		assertThat(tree.get("children").get(0).get("visible").asBoolean()).isFalse();
		assertThat(tree.get("children").get(0).get("children").get(0).get("visible").asBoolean()).isFalse();

		// Back on: everything below is as it was.
		this.client.post(PATH + "/" + transport + "/activate", null);
		assertThat(json(this.client.get(PATH + "/" + terminal)).get("visible").asBoolean()).isTrue();
		// The middle one off: only what is below it is hidden.
		this.client.post(PATH + "/" + airport + "/deactivate", null);
		assertThat(json(this.client.get(PATH + "/" + transport)).get("visible").asBoolean()).isTrue();
		assertThat(json(this.client.get(PATH + "/" + terminal)).get("visible").asBoolean()).isFalse();
	}

	@Test
	void dragAndDropMovesAnywhereButNoCycles() throws Exception {
		String transport = create(null, "Transport");
		String tours = create(null, "Tours");
		String airport = create(transport, "Airport");
		String city = create(transport, "City");
		String terminal = create(airport, "Terminal 1");
		String gate = create(terminal, "Gate A");
		String desert = create(tours, "Desert");
		create(tours, "Atlas");

		// Cycles refused: under itself, under its child, under its grandchild.
		assertError(move(airport, airport, 0), 400, "invalid_parent");
		assertError(move(airport, terminal, 0), 400, "invalid_parent");
		assertError(move(transport, gate, 0), 400, "invalid_parent");

		// Into another parent at a place: both lists are numbered again.
		JsonNode moved = json(move(airport, tours, 1));
		assertThat(moved.get("parentId").asString()).isEqualTo(tours);
		assertThat(moved.get("displayOrder").asInt()).isEqualTo(2);
		assertThat(names(moved.get("children"))).containsExactly("Terminal 1");
		JsonNode tree = json(this.client.get(PATH));
		assertThat(names(tree.get(1).get("children"))).containsExactly("Desert", "Airport", "Atlas");
		assertThat(order(tree.get(1).get("children"))).containsExactly(1, 2, 3);
		assertThat(names(tree.get(0).get("children"))).containsExactly("City");
		assertThat(order(tree.get(0).get("children"))).containsExactly(1);

		// To the top level, first place.
		JsonNode top = json(move(gate, null, 0));
		assertThat(top.get("parentId").isNull()).isTrue();
		assertThat(names(json(this.client.get(PATH)))).containsExactly("Gate A", "Transport", "Tours");
		assertThat(order(json(this.client.get(PATH)))).containsExactly(1, 2, 3);

		// Inside the same parent: just a new place.
		assertThat(json(move(desert, tours, 5)).get("displayOrder").asInt()).isEqualTo(3);
		// A name already used in the new parent is refused.
		create(transport, "Desert");
		assertError(move(desert, transport, 0), 409, "category_name_taken");
		// The older endpoint (last place) still works, at any level.
		assertThat(json(this.client.put(PATH + "/" + city + "/parent", "{\"parentId\":\"" + terminal + "\"}"))
			.get("parentId").asString()).isEqualTo(terminal);

		assertThat(this.jdbc.queryForObject("""
				SELECT old_value::text || ' -> ' || new_value::text FROM audit_log
				WHERE action = 'CATEGORY_MOVED' AND target_id = ?""", String.class, airport))
			.isEqualTo("{\"parentId\": \"" + transport + "\", \"displayOrder\": 1} -> {\"parentId\": \"" + tours
					+ "\", \"displayOrder\": 2}");
	}

	@Test
	void noDeleteAndOwnerOnly() throws Exception {
		String transport = create(null, "Transport");
		String airport = create(transport, "Airport");

		assertThat(this.client.delete(PATH + "/" + airport).statusCode()).isEqualTo(405);
		user("manager@example.com", Role.MANAGER);
		Client manager = loggedIn("manager@example.com");
		assertThat(manager.post(PATH, body(transport, "City")).statusCode()).isEqualTo(403);
		assertThat(manager.put(PATH + "/" + airport + "/move", "{\"parentId\":null,\"index\":0}").statusCode())
			.isEqualTo(403);
		assertThat(manager.post(PATH + "/" + airport + "/deactivate", null).statusCode()).isEqualTo(403);
	}

	private HttpResponse<String> move(String id, String parentId, int index) throws Exception {
		return this.client.put(PATH + "/" + id + "/move",
				"{\"parentId\":" + ((parentId != null) ? "\"" + parentId + "\"" : "null") + ",\"index\":" + index + "}");
	}

	private String create(String parentId, String name) throws Exception {
		HttpResponse<String> response = this.client.post(PATH, body(parentId, name));
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body()).get("id").asString();
	}

	private static String body(String parentId, String name) {
		return "{" + ((parentId != null) ? "\"parentId\":\"" + parentId + "\"," : "") + "\"name\":\"" + name + "\"}";
	}

	private static List<String> names(JsonNode list) {
		List<String> names = new ArrayList<>();
		list.forEach((item) -> names.add(item.get("name").asString()));
		return names;
	}

	private static List<Integer> order(JsonNode list) {
		List<Integer> order = new ArrayList<>();
		list.forEach((item) -> order.add(item.get("displayOrder").asInt()));
		return order;
	}

	private static JsonNode json(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
