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
			"showNavCounts":true,"subMenuOpenOnHover":false,"productTabs":false,"optionsAccordion":true,\
			"navCountModules":{"bookings":true,"action-log":true},"customAccents":[]}""";

	private static final String CUSTOM = """
			{"version":4,"theme":"dark","template":"ocean-breeze","accent":"#b4461f","shape":"pill","sidebar":"lined",\
			"font":"dm-sans","textSize":"lg","iconSet":"iconsax","iconStyle":"bulk","density":"compact",\
			"reduceMotion":true,"activeMarker":true,"menuOpenOnHover":true,"stickyHeaders":false,"showTooltips":false,\
			"showNavCounts":false,"subMenuOpenOnHover":true,"productTabs":true,"optionsAccordion":false,\
			"navCountModules":{"bookings":false,"action-log":true},"customAccents":["#b4461f"]}""";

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

		HttpResponse<String> response = client.put("/api/me/preferences", CUSTOM.replace("\"accent\":\"#b4461f\"", "\"accent\":" + "\"purple\""));

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.body()).contains("\"error\":\"invalid_preferences\"")
			.contains("accent: must be \\\"auto\\\" or a hex colour like #b4461f");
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
				{"version":4,"theme":"dark","template":"atlas","accent":"auto","shape":"soft","sidebar":"floating",\
				"font":"geist","textSize":"lg","iconSet":"iconsax","iconStyle":"bulk","density":"compact",\
				"reduceMotion":true,"activeMarker":false,"menuOpenOnHover":false,"stickyHeaders":true,\
				"showTooltips":true,"showNavCounts":true,"subMenuOpenOnHover":false,"productTabs":false,\
				"optionsAccordion":true,"navCountModules":{"bookings":true,"action-log":true},"customAccents":[]}""");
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
				+ "\"showNavCounts\":false,\"subMenuOpenOnHover\":true,\"productTabs\":true,\"optionsAccordion\":false,"
				+ "\"navCountModules\":{\"bookings\":false,\"action-log\":true},"
				+ "\"customAccents\":[\"#b4461f\"]}");
	}

	@Test
	void version2SettingsKeepTheirSavedActiveMarker() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				"{\"version\":2,\"accent\":\"graphite\",\"activeMarker\":true}", owner.getId());
		Client client = loggedIn("owner@example.com");

		// Accent presets are gone (v4): a saved preset loads as auto.
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(DEFAULTS
			.replace("\"activeMarker\":false", "\"activeMarker\":true"));
	}

	@Test
	void accentIsAutoOrAHexColourSavedLowerCase() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		for (String[] sent : new String[][] { { "#B4461F", "#b4461f" }, { "b4461f", "#b4461f" }, { "#b44", "#bb4444" },
				{ "auto", "auto" } }) {
			String body = CUSTOM.replace("\"accent\":\"#b4461f\"", "\"accent\":" + "\"" + sent[0] + "\"");
			HttpResponse<String> saved = client.put("/api/me/preferences", body);
			assertThat(saved.statusCode()).as(sent[0]).isEqualTo(200);
			assertThat(saved.body()).as(sent[0]).contains("\"accent\":\"" + sent[1] + "\"");
			assertThat(client.get("/api/me/preferences").body()).contains("\"accent\":\"" + sent[1] + "\"");
		}
		for (String bad : new String[] { "zz12", "#12345", "blue", "" }) {
			assertBadRequest(client, CUSTOM.replace("\"accent\":\"#b4461f\"", "\"accent\":" + "\"" + bad + "\""),
					"accent: must be \\\"auto\\\" or a hex colour like #b4461f");
		}
		assertBadRequest(client, CUSTOM.replace("\"accent\":\"#b4461f\"", "\"accent\":" + "12"), "accent: must be");

		// A saved preset name (before v4) loads as auto.
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				CUSTOM.replace("\"accent\":\"#b4461f\"", "\"accent\":" + "\"blue\""), owner.getId());
		assertThat(client.get("/api/me/preferences").body()).isEqualTo(CUSTOM.replace("\"accent\":\"#b4461f\"", "\"accent\":" + "\"auto\""));
	}

	@Test
	void customAccentsAreSavedNormalisedAndLimited() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		String list = "\"customAccents\":[\"#b4461f\"]";

		// Normalised, repeats removed, in the order sent. The accent does not have to be in the list.
		HttpResponse<String> saved = client.put("/api/me/preferences", CUSTOM.replace(list,
				"\"customAccents\":[\"#B4461F\",\"0a7\",\"b4461f\",\"#123456\"]"));
		assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
		assertThat(saved.body()).contains("\"customAccents\":[\"#b4461f\",\"#00aa77\",\"#123456\"]");
		assertThat(client.get("/api/me/preferences").body())
			.contains("\"customAccents\":[\"#b4461f\",\"#00aa77\",\"#123456\"]");
		assertThat(client.put("/api/me/preferences", CUSTOM.replace(list, "\"customAccents\":[\"#123456\"]"))
			.statusCode()).isEqualTo(200);

		// Left out (an older client): the saved list stays.
		String without = CUSTOM.replace("," + list, "");
		assertThat(client.put("/api/me/preferences", without).body()).contains("\"customAccents\":[\"#123456\"]");

		// 8 is fine (repeats don't count), 9 is refused; bad items are refused with their place.
		String eight = "\"customAccents\":[\"#000001\",\"#000002\",\"#000003\",\"#000004\",\"#000005\",\"#000006\","
				+ "\"#000007\",\"#000008\",\"#000008\"]";
		assertThat(client.put("/api/me/preferences", CUSTOM.replace(list, eight)).statusCode()).isEqualTo(200);
		assertBadRequest(client, CUSTOM.replace(list, eight.replace("]", ",\"#000009\"]")),
				"customAccents: at most 8 colours");
		assertBadRequest(client, CUSTOM.replace(list, "\"customAccents\":[\"#b4461f\",\"zz12\"]"),
				"customAccents[1]: must be a hex colour like #b4461f");
		assertBadRequest(client, CUSTOM.replace(list, "\"customAccents\":[\"auto\"]"), "customAccents[0]");
		assertBadRequest(client, CUSTOM.replace(list, "\"customAccents\":\"#b4461f\""), "customAccents: must be a list");
		assertThat(client.get("/api/me/preferences").body()).contains("\"#000008\"]");
		assertThat(AppearancePreferences.MAX_CUSTOM_ACCENTS).isEqualTo(8);

		// Old rows have none: []. Bad saved items are skipped.
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?", "{\"version\":4,\"theme\":\"dark\"}",
				owner.getId());
		assertThat(client.get("/api/me/preferences").body()).endsWith("\"customAccents\":[]}");
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				"{\"customAccents\":[\"#ABC\",\"nope\",7,\"#aabbcc\"]}", owner.getId());
		assertThat(client.get("/api/me/preferences").body()).endsWith("\"customAccents\":[\"#aabbcc\"]}");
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
		for (String template : new String[] { "vercel", "elegant-luxury", "violet-bloom", "sunset-horizon", "nature",
				"mocha-mousse", "solar-dusk" }) {
			assertBadRequest(client, CUSTOM.replace("\"ocean-breeze\"", "\"" + template + "\""),
					"template: must be one of atlas, claude, supabase, modern-minimal, ocean-breeze, sage-garden\"");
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
		assertThat(AppearancePreferences.CHOICES.get("template")).containsExactly("atlas", "claude", "supabase",
				"modern-minimal", "ocean-breeze", "sage-garden");
		assertThat(AppearancePreferences.CHOICES.get("accent")).containsExactly("auto");
	}

	@Test
	void savedRemovedValuesLoadAsTheDefaults() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");

		for (String[] saved : new String[][] { { "vercel", "roboto", "glass" },
				{ "elegant-luxury", "ibm-plex", "dual" }, { "vercel", "inter", "glass" }, { "vercel", "plus-jakarta", "dual" },
				{ "violet-bloom", "roboto", "glass" }, { "sunset-horizon", "inter", "dual" },
				{ "nature", "ibm-plex", "glass" }, { "mocha-mousse", "plus-jakarta", "dual" },
				{ "solar-dusk", "roboto", "glass" } }) {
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

	@Test
	void optionsAccordionIsOnByDefaultAndOptionalOnSave() throws Exception {
		user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		assertThat(client.get("/api/me/preferences").body()).contains("\"optionsAccordion\":true");
		// Saved off, then a save without it keeps it off.
		assertThat(client.put("/api/me/preferences", CUSTOM).body()).contains("\"optionsAccordion\":false");
		HttpResponse<String> saved = client.put("/api/me/preferences",
				CUSTOM.replace("\"theme\":\"dark\"", "\"theme\":\"light\"").replace(",\"optionsAccordion\":false", ""));
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).contains("\"theme\":\"light\"").contains("\"optionsAccordion\":false");
		assertThat(client.get("/api/auth/me").body()).contains("\"optionsAccordion\":false");
		// Saved on again; a wrong value is refused.
		assertThat(client.put("/api/me/preferences",
				CUSTOM.replace("\"optionsAccordion\":false", "\"optionsAccordion\":true")).body())
			.contains("\"optionsAccordion\":true");
		assertBadRequest(client, CUSTOM.replace("\"optionsAccordion\":false", "\"optionsAccordion\":1"),
				"optionsAccordion: must be true or false");
	}

	@Test
	void productTabsIsOffByDefaultAndOptionalOnSave() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		Client client = loggedIn("owner@example.com");
		assertThat(client.get("/api/me/preferences").body()).contains("\"productTabs\":false");
		// Saved on, then a save without it keeps it on.
		assertThat(client.put("/api/me/preferences", CUSTOM).body()).contains("\"productTabs\":true");
		HttpResponse<String> saved = client.put("/api/me/preferences",
				CUSTOM.replace("\"theme\":\"dark\"", "\"theme\":\"light\"").replace(",\"productTabs\":true", ""));
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).contains("\"theme\":\"light\"").contains("\"productTabs\":true");
		assertThat(client.get("/api/auth/me").body()).contains("\"productTabs\":true");
		// Saved off.
		assertThat(client.put("/api/me/preferences", CUSTOM.replace("\"productTabs\":true", "\"productTabs\":false"))
			.body()).contains("\"productTabs\":false");
		assertBadRequest(client, CUSTOM.replace("\"productTabs\":true", "\"productTabs\":\"yes\""),
				"productTabs: must be true or false");
		assertThat(owner.getId()).isNotNull();
	}

	@Test
	void subMenuOpenOnHoverIsOffByDefaultAndOptionalOnSave() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		// Saved before the switch existed: it reads as off.
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				CUSTOM.replace(",\"subMenuOpenOnHover\":true", ""), owner.getId());
		Client client = loggedIn("owner@example.com");
		assertThat(client.get("/api/me/preferences").body()).contains("\"subMenuOpenOnHover\":false");

		// Turned on, then a save that leaves it out keeps it on.
		assertThat(client.put("/api/me/preferences", CUSTOM).body()).contains("\"subMenuOpenOnHover\":true");
		HttpResponse<String> saved = client.put("/api/me/preferences",
				CUSTOM.replace("\"theme\":\"dark\"", "\"theme\":\"light\"").replace(",\"subMenuOpenOnHover\":true", ""));
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).contains("\"theme\":\"light\"").contains("\"subMenuOpenOnHover\":true");
		assertThat(client.get("/api/auth/me").body()).contains("\"subMenuOpenOnHover\":true");

		assertBadRequest(client, CUSTOM.replace("\"subMenuOpenOnHover\":true", "\"subMenuOpenOnHover\":1"),
				"subMenuOpenOnHover: must be true or false");
	}

	@Test
	void navCountModulesAreOnByDefaultAndOptionalOnSave() throws Exception {
		User owner = user("owner@example.com", Role.OWNER);
		// Saved before the map existed: every module on.
		this.jdbc.update("UPDATE users SET preferences = ?::jsonb WHERE id = ?",
				CUSTOM.replace(NAV_OFF, ""), owner.getId());
		Client client = loggedIn("owner@example.com");
		assertThat(client.get("/api/me/preferences").body()).contains(NAV_ALL);

		// Saved, then a save that leaves it out keeps it.
		assertThat(client.put("/api/me/preferences", CUSTOM).body()).contains(NAV_OFF);
		HttpResponse<String> saved = client.put("/api/me/preferences",
				CUSTOM.replace("\"theme\":\"dark\"", "\"theme\":\"light\"").replace(NAV_OFF, ""));
		assertThat(saved.statusCode()).isEqualTo(200);
		assertThat(saved.body()).contains("\"theme\":\"light\"").contains(NAV_OFF);
		assertThat(client.get("/api/auth/me").body()).contains(NAV_OFF);

		// A module left out of the map = on.
		assertThat(client.put("/api/me/preferences",
				CUSTOM.replace(NAV_OFF, "\"navCountModules\":{\"action-log\":false},")).body())
			.contains("\"navCountModules\":{\"bookings\":true,\"action-log\":false}");

		assertBadRequest(client, CUSTOM.replace(NAV_OFF, "\"navCountModules\":{\"fleet\":true},"),
				"navCountModules.fleet: unknown module (one of bookings, action-log)");
		assertBadRequest(client, CUSTOM.replace(NAV_OFF, "\"navCountModules\":{\"bookings\":\"no\"},"),
				"navCountModules.bookings: must be true or false");
		assertBadRequest(client, CUSTOM.replace(NAV_OFF, "\"navCountModules\":true,"),
				"navCountModules: must be an object");
	}

	private static final String NAV_ALL = "\"navCountModules\":{\"bookings\":true,\"action-log\":true},";

	private static final String NAV_OFF = "\"navCountModules\":{\"bookings\":false,\"action-log\":true},";

	private void assertBadRequest(Client client, String body, String reason) throws Exception {
		HttpResponse<String> response = client.put("/api/me/preferences", body);
		assertThat(response.statusCode()).as(body).isEqualTo(400);
		assertThat(response.body()).as(body).contains("\"error\":\"invalid_preferences\"").contains(reason);
	}

}
