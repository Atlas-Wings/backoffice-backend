package ma.atlaswings.backoffice.permission;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.IntegrationTestBase;
import ma.atlaswings.backoffice.user.Role;
import ma.atlaswings.backoffice.user.User;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Permissions module: catalogue, per-key checks, owner and fleet, defaults, implied view, action log. */
class PermissionsIntegrationTests extends IntegrationTestBase {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	@org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
	private RequestMappingHandlerMapping mappings;

	@AfterEach
	void clean() {
		this.jdbc.update("DELETE FROM calendar_rules");
		this.jdbc.update("DELETE FROM brands WHERE public_id LIKE 'brand_perm%'");
	}

	@Test
	void everyBackOfficeEndpointNamesItsPermission() {
		List<String> missing = new ArrayList<>();
		for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : this.mappings.getHandlerMethods().entrySet()) {
			HandlerMethod method = entry.getValue();
			for (String path : entry.getKey().getPatternValues()) {
				boolean open = !path.startsWith("/api/") || path.startsWith("/api/auth") || path.equals("/api/me")
						|| path.startsWith("/api/me/") || path.startsWith("/api/public/")
						|| path.startsWith("/api/fleet/") || path.equals("/api/ping");
				boolean named = method.hasMethodAnnotation(RequiresPermission.class)
						|| method.getBeanType().isAnnotationPresent(RequiresPermission.class);
				if (!open && !named) {
					missing.add(path + " " + method.getMethod().getName());
				}
				RequiresPermission required = method.getMethodAnnotation(RequiresPermission.class);
				if (required != null) {
					for (String key : required.value()) {
						assertThat(PermissionCatalog.isKey(key)).as(key).isTrue();
					}
				}
			}
		}
		assertThat(missing).isEmpty();
	}

	@Test
	void theDayOneMigrationGivesExactlyTheDefaults() throws Exception {
		String sql = Files.readString(Path.of("src/main/resources/db/migration/V24__manager_permissions.sql"));
		List<String> keys = new ArrayList<>();
		Matcher matcher = Pattern.compile("\\('([a-z.-]+)'\\)").matcher(sql);
		while (matcher.find()) {
			keys.add(matcher.group(1));
		}
		assertThat(keys).containsExactlyElementsOf(PermissionCatalog.MANAGER_DEFAULTS);
		assertThat(PermissionCatalog.KEYS).hasSize(47).doesNotHaveDuplicates();
		assertThat(PermissionCatalog.MANAGER_DEFAULTS).hasSize(16);
	}

	@Test
	void catalogueAndManagerKeysAreForTheOwnerOnly() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		JsonNode catalogue = ok(owner.get("/api/permissions/catalogue"));
		assertThat(catalogue.get("total").asInt()).isEqualTo(47);
		List<String> groups = new ArrayList<>();
		catalogue.get("groups").forEach((g) -> groups.add(g.get("label").asString()));
		assertThat(groups).containsExactly("Overview", "Workspace", "Products", "Management", "Configuration");
		JsonNode calendar = catalogue.get("groups").get(1).get("pages").get(0);
		assertThat(calendar.get("id").asString()).isEqualTo("calendar");
		assertThat(calendar.get("actions").get(0).get("key").asString()).isEqualTo("calendar.view");
		assertThat(calendar.get("actions").get(2).get("label").asString()).isEqualTo("Change prices");
		assertThat(catalogue.get("managerDefaults")).hasSize(16);

		assertThat(keys(ok(owner.get("/api/users/" + manager.getId() + "/permissions"))))
			.containsExactlyElementsOf(PermissionCatalog.MANAGER_DEFAULTS);

		Client managerClient = loggedIn("manager@example.com");
		assertError(managerClient.get("/api/permissions/catalogue"), 403, "owner_only");
		assertError(managerClient.get("/api/users/" + manager.getId() + "/permissions"), 403, "owner_only");
		assertError(managerClient.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[]}"), 403,
				"owner_only");
		String ownerId = this.jdbc.queryForObject("SELECT id::text FROM users WHERE role = 'OWNER'", String.class);
		assertError(owner.get("/api/users/" + ownerId + "/permissions"), 409, "not_a_manager");
		assertError(owner.get("/api/users/" + UUID.randomUUID() + "/permissions"), 404, "user_not_found");
		assertError(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[\"bookings.fly\"]}"),
				400, "invalid_permissions");
	}

	@Test
	void eachKeyOpensItsActionOnTheNextRequestAndTheOwnerAlwaysPasses() throws Exception {
		user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		Client client = loggedIn("manager@example.com");
		String day = LocalDate.now(ZoneId.of("Africa/Casablanca")).plusDays(3).toString();
		String stop = "{\"kind\":\"STOP\",\"scope\":\"ALL\",\"from\":\"" + day + "\",\"to\":\"" + day + "\"}";
		String lower = "{\"kind\":\"RAISE\",\"scope\":\"ALL\",\"from\":\"" + day + "\",\"to\":\"" + day
				+ "\",\"priceChange\":{\"type\":\"percent\",\"value\":-10}}";

		// Day one: what managers always had, and nothing more.
		assertThat(client.get("/api/bookings").statusCode()).isEqualTo(200);
		assertThat(client.get("/api/products").statusCode()).isEqualTo(200);
		assertThat(client.get("/api/calendar/rules").statusCode()).isEqualTo(200);
		for (String path : List.of("/api/config/brands", "/api/config/categories", "/api/config/channels",
				"/api/config/vehicle-classes", "/api/config/form-settings", "/api/users", "/api/audit")) {
			assertError(client.get(path), 403, "missing_permission");
		}

		// Only calendar.price: a price rule yes, a stop no. No logout: the same session.
		replace(owner, manager, "\"calendar.price\"");
		assertThat(client.get("/api/calendar/rules").statusCode()).isEqualTo(200);
		assertThat(client.post("/api/calendar/rules", lower).statusCode()).isEqualTo(201);
		assertError(client.post("/api/calendar/rules", stop), 403, "missing_permission");
		assertError(client.post("/api/calendar/rules/preview", stop), 403, "missing_permission");
		assertError(client.get("/api/bookings"), 403, "missing_permission");
		assertError(client.get("/api/products"), 403, "missing_permission");
		String ruleId = this.jdbc.queryForObject("SELECT id::text FROM calendar_rules LIMIT 1", String.class);
		assertError(client.delete("/api/calendar/rules/" + ruleId), 403, "missing_permission");

		// Configuration and management pages, by key.
		replace(owner, manager, "\"brands.view\",\"form-settings.edit\",\"action-log.view\",\"users.view\"");
		assertThat(client.get("/api/config/brands").statusCode()).isEqualTo(200);
		assertError(client.post("/api/config/brands", "{\"name\":\"X\",\"websiteUrl\":\"https://x.example\"}"), 403,
				"missing_permission");
		assertThat(client.get("/api/config/form-settings").statusCode()).isEqualTo(200);
		assertThat(client.get("/api/audit").statusCode()).isEqualTo(200);
		assertThat(client.get("/api/users").statusCode()).isEqualTo(200);
		assertError(client.get("/api/config/channels"), 403, "missing_permission");
		assertError(client.post("/api/users/invitations",
				"{\"email\":\"d@example.com\",\"displayName\":\"D\",\"role\":\"FLEET\",\"fleetType\":\"DRIVER\"}"), 403,
				"missing_permission");
		// Owner-only stays owner-only, whatever the keys.
		replace(owner, manager, String.join(",",
				PermissionCatalog.KEYS.stream().map((key) -> "\"" + key + "\"").toList()));
		User driver = user("driver@example.com", Role.FLEET);
		assertError(client.put("/api/users/" + driver.getId() + "/role", "{\"role\":\"MANAGER\"}"), 403, "owner_only");
		assertError(client.get("/api/users/" + driver.getId() + "/sign-ins"), 403, "owner_only");

		// The owner always passes, and has every key in /me.
		for (String path : List.of("/api/bookings", "/api/config/brands", "/api/users", "/api/audit",
				"/api/config/form-settings")) {
			assertThat(owner.get(path).statusCode()).as(path).isEqualTo(200);
		}
		assertThat(ok(owner.get("/api/auth/me")).get("permissions")).hasSize(47);
	}

	@Test
	void anyActionAddsItsViewAndEveryChangeIsLogged() throws Exception {
		User ownerUser = user("owner@example.com", Role.OWNER);
		User manager = user("manager@example.com", Role.MANAGER);
		Client owner = loggedIn("owner@example.com");
		JsonNode saved = ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"bookings.cancel\",\"brands.edit\",\"dashboard.view\"]}"));
		assertThat(keys(saved)).containsExactly("dashboard.view", "bookings.view", "bookings.cancel", "brands.view",
				"brands.edit");
		JsonNode entry = JSON.readTree(this.jdbc.queryForObject("""
				SELECT new_value::text FROM audit_log WHERE action = 'PERMISSIONS_CHANGED' AND target_id = ?
				ORDER BY id DESC LIMIT 1""", String.class, manager.getId().toString()));
		assertThat(this.jdbc.queryForObject("""
				SELECT actor_id::text FROM audit_log WHERE action = 'PERMISSIONS_CHANGED' AND target_id = ?
				ORDER BY id DESC LIMIT 1""", String.class, manager.getId().toString()))
			.isEqualTo(ownerUser.getId().toString());
		assertThat(entry.get("added").toString()).isEqualTo("[\"brands.view\",\"brands.edit\"]");
		assertThat(entry.get("removed")).hasSize(13).anyMatch((k) -> k.asString().equals("calendar.stop"));
		// Saving the same set again writes nothing.
		ok(owner.put("/api/users/" + manager.getId() + "/permissions",
				"{\"permissions\":[\"bookings.cancel\",\"brands.edit\",\"dashboard.view\"]}"));
		assertThat(this.jdbc.queryForObject(
				"SELECT count(*) FROM audit_log WHERE action = 'PERMISSIONS_CHANGED' AND target_id = ?", Integer.class,
				manager.getId().toString())).isEqualTo(1);
		// The manager sees their keys in /me.
		assertThat(keys(ok(loggedIn("manager@example.com").get("/api/auth/me")))).containsExactly("dashboard.view",
				"bookings.view", "bookings.cancel", "brands.view", "brands.edit");
	}

	@Test
	void fleetIsUnchangedAndNewManagersGetTheInviteSetOrTheDefaults() throws Exception {
		user("owner@example.com", Role.OWNER);
		User driver = user("driver@example.com", Role.FLEET);
		Client fleet = loggedIn("driver@example.com");
		assertThat(fleet.get("/api/fleet/trips").statusCode()).isEqualTo(200);
		assertThat(fleet.get("/api/bookings").statusCode()).isEqualTo(403);
		assertThat(fleet.get("/api/config/brands").statusCode()).isEqualTo(403);
		assertThat(ok(fleet.get("/api/auth/me")).get("permissions")).isEmpty();

		Client owner = loggedIn("owner@example.com");
		JsonNode withSet = created(owner.post("/api/users/invitations", """
				{"email":"sara@example.com","displayName":"Sara","role":"MANAGER","permissions":["bookings.export"]}"""));
		assertThat(keys(ok(owner.get("/api/users/" + withSet.get("id").asString() + "/permissions"))))
			.containsExactly("bookings.view", "bookings.export");
		JsonNode defaults = created(owner.post("/api/users/invitations",
				"{\"email\":\"nadia@example.com\",\"displayName\":\"Nadia\",\"role\":\"MANAGER\"}"));
		assertThat(keys(ok(owner.get("/api/users/" + defaults.get("id").asString() + "/permissions"))))
			.containsExactlyElementsOf(PermissionCatalog.MANAGER_DEFAULTS);
		assertError(owner.post("/api/users/invitations", """
				{"email":"x@example.com","displayName":"X","role":"FLEET","fleetType":"DRIVER","permissions":[]}"""),
				400, "invalid_permissions");
		assertError(owner.post("/api/users/invitations", """
				{"email":"y@example.com","displayName":"Y","role":"MANAGER","permissions":["nope"]}"""), 400,
				"invalid_permissions");

		// Fleet -> manager: the defaults. Manager -> fleet: no keys left.
		ok(owner.put("/api/users/" + driver.getId() + "/role", "{\"role\":\"MANAGER\"}"));
		assertThat(keys(ok(owner.get("/api/users/" + driver.getId() + "/permissions"))))
			.containsExactlyElementsOf(PermissionCatalog.MANAGER_DEFAULTS);
		ok(owner.put("/api/users/" + driver.getId() + "/role", "{\"role\":\"FLEET\",\"fleetType\":\"DRIVER\"}"));
		assertThat(this.jdbc.queryForObject("SELECT count(*) FROM user_permissions WHERE user_id = ?", Integer.class,
				driver.getId())).isZero();
	}

	// ---------------------------------------------------------------- helpers

	private static void replace(Client owner, User manager, String keys) throws Exception {
		ok(owner.put("/api/users/" + manager.getId() + "/permissions", "{\"permissions\":[" + keys + "]}"));
	}

	private static List<String> keys(JsonNode body) {
		List<String> keys = new ArrayList<>();
		body.get("permissions").forEach((key) -> keys.add(key.asString()));
		return keys;
	}

	private static JsonNode ok(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return JSON.readTree(response.body());
	}

	private static JsonNode created(HttpResponse<String> response) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		return JSON.readTree(response.body());
	}

	private static void assertError(HttpResponse<String> response, int status, String error) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(response.body()).contains("\"error\":\"" + error + "\"");
	}

}
