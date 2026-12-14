package ma.atlaswings.backoffice.permission;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The fixed list of permission keys (owner, 2026-12-10): one key per page action, grouped like
 * the sidebar. A key is {@code page.action}; every page has a {@code page.view} key, and any
 * other key of a page implies its view key. Never rename or remove a key (they are stored); add
 * new ones when a page gets a new action.
 */
public final class PermissionCatalog {

	public static final List<Group> GROUPS = List.of(
			new Group("Overview", List.of(page("dashboard", "Dashboard"))),
			new Group("Workspace",
					List.of(page("calendar", "Calendar", action("stop", "Stop reservations"),
							action("price", "Change prices"), action("rules.remove", "Remove rules")),
							page("bookings", "Bookings", action("create", "Create"), action("edit", "Edit"),
									action("cancel", "Cancel"), action("assign", "Assign driver"),
									action("export", "Export")))),
			new Group("Products",
					List.of(page("products", "Products", action("create", "Create"), action("edit", "Edit"),
							action("toggle", "Turn on/off"), action("delete", "Delete")),
							page("categories", "Categories", action("create", "Create"), action("edit", "Edit"),
									action("delete", "Turn on/off")),
							page("vehicle-classes", "Vehicle classes", action("create", "Create"),
									action("edit", "Edit"), action("delete", "Delete")),
							page("labels", "Labels", action("create", "Create"), action("edit", "Edit"),
									action("delete", "Delete")),
							page("destinations", "Destinations", action("create", "Create"),
									action("edit", "Edit"), action("delete", "Delete")))),
			new Group("Management",
					List.of(page("users", "Users", action("invite", "Invite"), action("edit", "Edit"),
							action("toggle", "Disable/Enable")), page("action-log", "Action log"))),
			new Group("Configuration",
					List.of(page("brands", "Brands", action("create", "Create"), action("edit", "Edit"),
							action("disable", "Disable")),
							page("channels", "Channels", action("create", "Create"), action("edit", "Edit"),
									action("delete", "Turn on/off")),
							page("form-settings", "Form settings", action("edit", "Edit")),
							page("legal", "Legal pages", action("create", "Create"), action("edit", "Edit"),
									action("delete", "Delete")))));

	/** Every key, in catalogue order. */
	public static final List<String> KEYS = GROUPS.stream()
		.flatMap((group) -> group.pages().stream())
		.flatMap((page) -> page.actions().stream())
		.map(Action::key)
		.toList();

	/**
	 * What managers could do before this module (day one) and the default for a new manager:
	 * Dashboard, Calendar, Bookings and Products, every action.
	 */
	public static final List<String> MANAGER_DEFAULTS = KEYS.stream()
		.filter((key) -> List.of("dashboard", "calendar", "bookings", "products").contains(pageOf(key)))
		.toList();

	private PermissionCatalog() {
	}

	public static boolean isKey(String key) {
		return KEYS.contains(key);
	}

	/** The page part of a key: "bookings" for "bookings.cancel", "calendar" for "calendar.rules.remove". */
	public static String pageOf(String key) {
		return key.substring(0, key.indexOf('.'));
	}

	public static String viewOf(String key) {
		return pageOf(key) + ".view";
	}

	public static Optional<Page> page(String id) {
		return GROUPS.stream().flatMap((g) -> g.pages().stream()).filter((p) -> p.id().equals(id)).findFirst();
	}

	/**
	 * The keys with every implied view key added, in catalogue order, repeats removed.
	 * Unknown keys must be checked before.
	 */
	public static List<String> withViews(Collection<String> keys) {
		Set<String> all = new LinkedHashSet<>(keys);
		for (String key : keys) {
			all.add(viewOf(key));
		}
		List<String> ordered = new ArrayList<>();
		for (String key : KEYS) {
			if (all.contains(key)) {
				ordered.add(key);
			}
		}
		return ordered;
	}

	private static Page page(String id, String label, Action... actions) {
		List<Action> all = new ArrayList<>();
		all.add(new Action(id + ".view", "View"));
		for (Action action : actions) {
			all.add(new Action(id + "." + action.key(), action.label()));
		}
		return new Page(id, label, List.copyOf(all));
	}

	private static Action action(String key, String label) {
		return new Action(key, label);
	}

	public record Group(String label, List<Page> pages) {
	}

	/** @param actions View first */
	public record Page(String id, String label, List<Action> actions) {
	}

	public record Action(String key, String label) {
	}

}
