package ma.atlaswings.backoffice.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import ma.atlaswings.backoffice.IntegrationTestBase;
import org.junit.jupiter.api.Test;

/** Appearance settings per user: GET/PUT /api/me/preferences and in the "me" answers. */
class PreferencesIntegrationTests extends IntegrationTestBase {

	private static final String DEFAULTS = """
			{"version":4,"theme":"system","template":"atlas","accent":"auto","shape":"rounded","sidebar":"inset",\
			"font":"geist","textSize":"md","iconSet":"iconsax","iconStyle":"bulk","density":"comfortable",\
			"reduceMotion":false,"activeMarker":false,"menuOpenOnHover":false,"stickyHeaders":true,"showTooltips":true,\
			"showNavCounts":true}""";

	private static final String CUSTOM = """
			{"version":4,"theme":"dark","template":"ocean-breeze","accent":"emerald","shape":"pill","sidebar":"lined",\
			"font":"dm-sans","textSize":"lg","iconSet":"iconsax","iconStyle":"bulk","density":"compact",\
			"reduceMotion":true,"activeMarker":true,"menuOpenOnHover":true,"stickyHeaders":false,"showTooltips":false,\
			"showNavCounts":false}""";

	@Test
	void newUserGetsTheDefaults() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> response = client.get("/api/me/preferences");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).isEqualTo(DEFAULTS);
		assertThat(client.get("/api/auth/me").body()).contains("\"preferences\":" + DEFAULTS);
		assertThat(client.get("/api/me").body()).contains("\"preferences\":" + DEFAULTS);
	}

	@Test
	void validSaveIsKeptAndFollowsTheUserToOtherDevices() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client laptop = loggedIn("owner@example.com");

		HttpResponse<String> saved = laptop.put("/api/me/preferences", CUSTOM);

		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).isEqualTo(CUSTOM);
		assertThat(laptop.get("/api/me/preferences").body()).isEqualTo(CUSTOM);
		Client phone = client();
		HttpResponse<String> login = phone.login("owner@example.com", PASSWORD);
		assertThat(login.body()).contains("\"preferences\":" + CUSTOM);
		assertThat(phone.get("/api/auth/me").body()).contains("\"preferences\":" + CUSTOM);
		// Cosmetic: not in the action log.
		assertThat(events(owner)).containsOnly("LOGIN_SUCCESS");
	}

	@Test
	void fleetUsersCanSaveTheirOwnToo() throws Exception {
		user("driver@example.com", Role.FLEET);
		Client client = loggedIn("driver@example.com");

		assertThat(client.put("/api/me/preferences", CUSTOM).statusCode()).isEqualTo(200);
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(CUSTOM);
	}

	@Test
	void badValueIsRefusedAndNothingIsSaved() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> response = client.put("/api/me/preferences", CUSTOM.replace("\"emerald\"", "\"purple\""));

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.body()).contains("\"error\":\"invalid_preferences\"")
			.contains("accent: must be one of auto, graphite, blue, teal, green, saffron, terracotta, rose, violet, sky, indigo, cyan, emerald, lime, sand, pink, slate, amber, coral, mint, plum, olive\"");
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(DEFAULTS);
	}

	@Test
	void unknownKeysMissingFieldsWrongTypesAndWrongVersionAreRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		assertBadRequest(client, CUSTOM.replace("\"reduceMotion\":true", "\"reduceMotion\":true,\"color\":\"red\""),
				"color: unknown setting");
		assertBadRequest(client, CUSTOM.replace("\"theme\":\"dark\",", ""), "theme: must be one of");
		assertBadRequest(client, CUSTOM.replace("\"reduceMotion\":true", "\"reduceMotion\":\"yes\""),
				"reduceMotion: must be true or false");
		assertBadRequest(client, CUSTOM.replace("\"textSize\":\"lg\"", "\"textSize\":2"), "textSize: must be one of");
		assertBadRequest(client, CUSTOM.replace("\"version\":4", "\"version\":2"), "version: must be 4");
		assertBadRequest(client, CUSTOM.replace("\"version\":4", "\"version\":5"), "version: must be 4");
		assertBadRequest(client, CUSTOM.replace("\"version\":4,", ""), "version: must be 4");
		assertBadRequest(client, CUSTOM.replace("\"stickyHeaders\":false", "\"stickyHeaders\":null"),
				"stickyHeaders: must be true or false");
		assertBadRequest(client, CUSTOM.replace(",\"activeMarker\":true", ""), "activeMarker: must be true or false");
		assertBadRequest(client, "[]", "body: must be a JSON object");
		assertThat(client.put("/api/me/preferences", "{not json").statusCode()).isEqualTo(400);
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(DEFAULTS);
	}

	@Test
	void anotherUserCannotChangeThem() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		user("manager@example.com", Role.MANAGER);
		Client ownerClient = loggedIn("owner@example.com");
		Client manager = loggedIn("manager@example.com");

		assertThat(manager.put("/api/me/preferences", CUSTOM).statusCode()).isEqualTo(200);
		assertThat(manager.put("/api/users/" + owner.getId() + "/preferences", CUSTOM).statusCode())
			.isGreaterThanOrEqualTo(400);

		assertThat(ownerClient.get("/api/me/preferences").body()).isEqualTo(DEFAULTS);
		assertThat(manager.get("/api/me/preferences").body()).isEqualTo(CUSTOM);
	}

	@Test
	void notLoggedInGets401() throws Exception {
		Client client = client();

		HttpResponse<String> get = client.get("/api/me/preferences");
		assertThat(get.statusCode()).isEqualTo(401);
		assertThat(get.body()).contains("\"error\":\"unauthorized\"");
		assertThat(client.put("/api/me/preferences", CUSTOM).statusCode()).isEqualTo(401);
	}

	@Test
	void saveWithoutCsrfTokenIsRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> response = client.putWithoutCsrf("/api/me/preferences", CUSTOM);

		assertThat(response.statusCode()).isEqualTo(403);
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(DEFAULTS);
	}

	@Test
	void oldOrPartialSavedValuesAreMergedOverTheDefaults() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				"{\"theme\":\"dark\",\"accent\":\"no-longer-allowed\",\"oldKey\":1}", owner.getId());
		Client client = loggedIn("owner@example.com");

		assertThat(client.get("/api/me/preferences").body())
			.isEqualTo(DEFAULTS.replace("\"theme\":\"system\"", "\"theme\":\"dark\""));
	}

	@Test
	void version1SettingsMigrateOnRead() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?", """
				{"version":1,"theme":"dark","accent":"teal","shape":"sharp","sidebar":"floating","font":"ibm-plex",\
				"textSize":"lg","iconSet":"phosphor","iconStyle":"linear","density":"compact","reduceMotion":true}""",
				owner.getId());
		Client client = loggedIn("owner@example.com");

		assertThat(client.get("/api/me/preferences").body()).isEqualTo("""
				{"version":4,"theme":"dark","template":"atlas","accent":"teal","shape":"soft","sidebar":"floating",\
				"font":"geist","textSize":"lg","iconSet":"iconsax","iconStyle":"bulk","density":"compact",\
				"reduceMotion":true,"activeMarker":false,"menuOpenOnHover":false,"stickyHeaders":true,\
				"showTooltips":true,"showNavCounts":true}""");
	}

	@Test
	void version3SettingsGetTheComfortDefaults() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		String version3 = CUSTOM.replace("\"version\":4", "\"version\":3")
			.replace(",\"menuOpenOnHover\":true,\"stickyHeaders\":false,\"showTooltips\":false", "");
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?", version3, owner.getId());
		Client client = loggedIn("owner@example.com");

		assertThat(client.get("/api/me/preferences").body()).isEqualTo(CUSTOM
			.replace("\"menuOpenOnHover\":true,\"stickyHeaders\":false,\"showTooltips\":false",
					"\"menuOpenOnHover\":false,\"stickyHeaders\":true,\"showTooltips\":true"));
	}

	@Test
	void oldClientsCanStillSaveAndKeepTheComfortSwitches() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		assertThat(client.put("/api/me/preferences", CUSTOM).statusCode()).isEqualTo(200);

		// A client made before version 4: version 3, no Comfort switches.
		String oldClient = CUSTOM.replace("\"version\":4", "\"version\":3")
			.replace("\"theme\":\"dark\"", "\"theme\":\"light\"")
			.replace(",\"menuOpenOnHover\":true,\"stickyHeaders\":false,\"showTooltips\":false", "");
		HttpResponse<String> saved = client.put("/api/me/preferences", oldClient);

		String expected = CUSTOM.replace("\"theme\":\"dark\"", "\"theme\":\"light\"");
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).isEqualTo(expected);
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(expected);
	}

	@Test
	void missingComfortSwitchesGetTheDefaultsForANewUser() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		HttpResponse<String> saved = client.put("/api/me/preferences",
				CUSTOM.replace(",\"menuOpenOnHover\":true,\"stickyHeaders\":false,\"showTooltips\":false", ""));

		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).endsWith("\"menuOpenOnHover\":false,\"stickyHeaders\":true,\"showTooltips\":true,"
				+ "\"showNavCounts\":false}");
	}

	@Test
	void version2SettingsKeepTheirSavedActiveMarker() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				"{\"version\":2,\"accent\":\"graphite\",\"activeMarker\":true}", owner.getId());
		Client client = loggedIn("owner@example.com");

		assertThat(client.get("/api/me/preferences").body()).isEqualTo(DEFAULTS
			.replace("\"accent\":\"auto\"", "\"accent\":\"graphite\"")
			.replace("\"activeMarker\":false", "\"activeMarker\":true"));
	}

	@Test
	void iconChoiceIsFixed() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		String withoutIcons = CUSTOM.replace("\"iconSet\":\"iconsax\",\"iconStyle\":\"bulk\",", "");
		assertThat(client.put("/api/me/preferences", withoutIcons).statusCode()).isEqualTo(200);
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(CUSTOM);
		assertBadRequest(client, CUSTOM.replace("\"iconsax\"", "\"lucide\""), "iconSet: must be one of iconsax");
		assertBadRequest(client, CUSTOM.replace("\"bulk\"", "\"linear\""), "iconStyle: must be one of bulk");
		assertBadRequest(client, CUSTOM.replace("\"pill\"", "\"sharp\""), "shape: must be one of");
	}

	@Test
	void removedValuesAreRefused() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		for (String font : new String[] { "roboto", "ibm-plex", "inter", "plus-jakarta" }) {
			assertBadRequest(client, CUSTOM.replace("\"dm-sans\"", "\"" + font + "\""), "font: must be one of geist, "
					+ "dm-sans, manrope, poppins, montserrat, outfit, figtree, space-grotesk\"");
		}
		for (String template : new String[] { "vercel", "elegant-luxury" }) {
			assertBadRequest(client, CUSTOM.replace("\"ocean-breeze\"", "\"" + template + "\""),
					"template: must be one of");
		}
		for (String sidebar : new String[] { "glass", "dual" }) {
			assertBadRequest(client, CUSTOM.replace("\"sidebar\":\"lined\"", "\"sidebar\":\"" + sidebar + "\""),
					"sidebar: must be one of inset, flush, floating, lined\"");
		}
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(DEFAULTS);
	}

	@Test
	void everyAllowedValueCanBeSaved() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		AppearancePreferences.CHOICES.forEach((field, allowed) -> allowed.forEach((value) -> {
			String body = CUSTOM.replaceFirst("\"" + field + "\":\"[^\"]*\"", "\"" + field + "\":\"" + value + "\"");
			try {
				assertThat(client.put("/api/me/preferences", body).statusCode()).as(field + "=" + value).isEqualTo(200);
				assertThat(client.get("/api/me/preferences").body()).as(field + "=" + value).isEqualTo(body);
			}
			catch (Exception ex) {
				throw new AssertionError(ex);
			}
		}));
		assertThat(AppearancePreferences.CHOICES.get("font")).hasSize(8);
		assertThat(AppearancePreferences.CHOICES.get("sidebar")).hasSize(4);
		assertThat(AppearancePreferences.CHOICES.get("template")).hasSize(11);
		assertThat(AppearancePreferences.CHOICES.get("accent")).hasSize(22);
	}

	@Test
	void savedRemovedValuesLoadAsTheDefaults() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		for (String[] saved : new String[][] { { "vercel", "roboto", "glass" },
				{ "elegant-luxury", "ibm-plex", "dual" }, { "vercel", "inter", "glass" }, { "vercel", "plus-jakarta", "dual" } }) {
			this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
					CUSTOM.replace("\"ocean-breeze\"", "\"" + saved[0] + "\"")
						.replace("\"dm-sans\"", "\"" + saved[1] + "\"")
						.replace("\"sidebar\":\"lined\"", "\"sidebar\":\"" + saved[2] + "\""),
					owner.getId());

			assertThat(client.get("/api/me/preferences").body()).as(String.join("/", saved))
				.isEqualTo(CUSTOM.replace("\"ocean-breeze\"", "\"atlas\"")
					.replace("\"dm-sans\"", "\"geist\"")
					.replace("\"sidebar\":\"lined\"", "\"sidebar\":\"inset\""));
		}
	}

	@Test
	void showNavCountsIsOnByDefaultAndOptionalOnSave() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		// Saved before the switch existed: it reads as on.
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				CUSTOM.replace(",\"showNavCounts\":false", ""), owner.getId());
		Client client = loggedIn("owner@example.com");
		assertThat(client.get("/api/me/preferences").body()).contains("\"showNavCounts\":true");

		// Turned off, then a save that leaves it out keeps it off.
		assertThat(client.put("/api/me/preferences", CUSTOM).body()).contains("\"showNavCounts\":false");
		HttpResponse<String> saved = client.put("/api/me/preferences",
				CUSTOM.replace("\"theme\":\"dark\"", "\"theme\":\"light\"").replace(",\"showNavCounts\":false", ""));
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).contains("\"theme\":\"light\"").contains("\"showNavCounts\":false");
		assertThat(client.get("/api/auth/me").body()).contains("\"showNavCounts\":false");

		assertBadRequest(client, CUSTOM.replace("\"showNavCounts\":false", "\"showNavCounts\":\"no\""),
				"showNavCounts: must be true or false");
	}

	private void assertBadRequest(Client client, String body, String reason) throws Exception {
		HttpResponse<String> response = client.put("/api/me/preferences", body);
		assertThat(response.statusCode()).as(body).isEqualTo(400);
		assertThat(response.body()).as(body).contains("\"error\":\"invalid_preferences\"").contains(reason);
	}

}
