package ma.atlaswings.backoffice.configuration;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Categories (CFG-03..07) as a tree with unlimited levels (owner decision): any category can
 * have sub-categories. Names are unique inside one parent; the order is per parent. An item
 * can be moved anywhere except under itself or one of its own descendants (no cycles). Never
 * deleted, only deactivated (owner decision); an inactive ancestor hides everything below it
 * ({@code visible: false}) without changing their own status. Every change goes to the action
 * log (CFG-02).
 */
@Service
public class CategoryService {

	static final String TARGET = "CATEGORY";

	static final int DESCRIPTION_MAX = 200;

	static final int BOOKING_FORM_KEY_MAX = 60;

	private final CategoryRepository categories;

	private final UserRepository users;

	private final ConfigUsage usage;

	private final AuditLog auditLog;

	private final Clock clock;

	private final BookingFormService forms;

	public CategoryService(CategoryRepository categories, UserRepository users, ConfigUsage usage, AuditLog auditLog,
			Clock clock, BookingFormService forms) {
		this.forms = forms;
		this.categories = categories;
		this.users = users;
		this.usage = usage;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	/** The whole tree: the top-level categories in order, children in order at every level. */
	@Transactional(readOnly = true)
	public List<CategoryResponse> list() {
		Tree tree = tree();
		return tree.children(null).stream().map((top) -> response(tree, top)).toList();
	}

	/** One category, with everything below it. */
	@Transactional(readOnly = true)
	public CategoryResponse get(UUID id) {
		Tree tree = tree();
		return response(tree, tree.find(id));
	}

	/** @throws ApiException 400 validation_error / invalid_parent, 409 category_name_taken */
	@Transactional
	public CategoryResponse create(UUID actorId, CategoryRequest body) {
		String name = name(body);
		Tree tree = tree();
		UUID parentId = body.parentId();
		if (parentId != null) {
			tree.requireParent(parentId, null);
		}
		List<Category> siblings = tree.children(parentId);
		requireFreeName(siblings, name, null);
		int order = (body.displayOrder() != null) ? displayOrder(body.displayOrder()) : last(siblings);
		Category category = new Category(parentId, name, description(body), order, bookingFormKey(body, null, parentId),
				(body.active() == null) || body.active(), actor(actorId), now());
		this.categories.saveAndFlush(category);
		this.auditLog.record(AuditAction.CATEGORY_CREATED, actorId, TARGET, category.getId(), null, category.values());
		return response(tree(), category);
	}

	/**
	 * The full category (its place does not change here: see {@link #move}). Left out:
	 * displayOrder and active keep their value; description and bookingFormKey become empty.
	 * @throws ApiException 404, 400, 409 category_name_taken
	 */
	@Transactional
	public CategoryResponse update(UUID actorId, UUID id, CategoryRequest body) {
		Tree tree = tree();
		Category category = tree.find(id);
		String name = name(body);
		requireFreeName(tree.children(category.getParentId()), name, id);
		Map<String, Object> before = category.values();
		int order = (body.displayOrder() != null) ? displayOrder(body.displayOrder()) : category.getDisplayOrder();
		boolean active = (body.active() != null) ? body.active() : category.isActive();
		category.update(name, description(body), order,
				bookingFormKey(body, category.getBookingFormKey(), category.getParentId()), active, actor(actorId), now());
		this.categories.flush();
		if (!before.equals(category.values())) {
			this.auditLog.record(AuditAction.CATEGORY_UPDATED, actorId, TARGET, id, before, category.values());
		}
		return response(tree, category);
	}

	/**
	 * Drag and drop: puts the category under another parent (null: the top level) at a place
	 * (0 = first; past the end = last), in one go. Both the old and the new list are numbered
	 * again 1, 2, 3...
	 * @throws ApiException 400 invalid_parent (unknown, itself, or one of its own children),
	 * 409 category_name_taken
	 */
	@Transactional
	public CategoryResponse move(UUID actorId, UUID id, UUID parentId, Integer index) {
		Tree tree = tree();
		Category category = tree.find(id);
		if (parentId != null) {
			tree.requireParent(parentId, id);
		}
		UUID oldParentId = category.getParentId();
		boolean sameParent = Objects.equals(oldParentId, parentId);
		List<Category> target = new ArrayList<>(tree.children(parentId));
		if (!sameParent) {
			requireFreeName(target, category.getName(), id);
		}
		target.removeIf((item) -> item.getId().equals(id));
		int place = (index == null) ? target.size() : Math.clamp(index, 0, target.size());
		target.add(place, category);

		Map<String, Object> before = new LinkedHashMap<>();
		before.put("parentId", oldParentId);
		before.put("displayOrder", category.getDisplayOrder());
		User actor = actor(actorId);
		Instant now = now();
		if (!sameParent) {
			category.moveTo(parentId, place + 1, actor, now);
			// A sub-category moved to the top must have a form; a sub with none follows its new main category.
			if (parentId == null && category.getBookingFormKey() == null) {
				category.useForm(defaultForm(this.forms.keys()), actor, now);
			}
			List<Category> old = new ArrayList<>(tree.children(oldParentId));
			old.removeIf((item) -> item.getId().equals(id));
			renumber(old, actor, now);
		}
		renumber(target, actor, now);
		this.categories.flush();
		Map<String, Object> after = new LinkedHashMap<>();
		after.put("parentId", parentId);
		after.put("displayOrder", category.getDisplayOrder());
		if (!before.equals(after)) {
			this.auditLog.record(AuditAction.CATEGORY_MOVED, actorId, TARGET, id, before, after);
		}
		return response(tree(), category);
	}

	/** Kept for the first UI: moves to another parent, last in its new list. */
	@Transactional
	public CategoryResponse moveToParent(UUID actorId, UUID id, UUID parentId) {
		return move(actorId, id, parentId, null);
	}

	/** On or off (the status switch). Turning a category off hides everything below it. */
	@Transactional
	public CategoryResponse setActive(UUID actorId, UUID id, boolean active) {
		Tree tree = tree();
		Category category = tree.find(id);
		if (category.isActive() != active) {
			category.setActive(active, actor(actorId), now());
			this.auditLog.record(active ? AuditAction.CATEGORY_ACTIVATED : AuditAction.CATEGORY_DEACTIVATED, actorId,
					TARGET, id, Map.of("active", !active), Map.of("active", active));
		}
		return response(tree, category);
	}

	/**
	 * New order inside one parent (parentId null: the top-level categories): every id of that
	 * list once, first = 1. @throws ApiException 400 invalid_order
	 */
	@Transactional
	public List<CategoryResponse> reorder(UUID actorId, UUID parentId, List<UUID> ids) {
		Tree tree = tree();
		if (parentId != null && !tree.contains(parentId)) {
			throw invalidOrder();
		}
		List<Category> siblings = tree.children(parentId);
		Set<UUID> known = new HashSet<>();
		siblings.forEach((category) -> known.add(category.getId()));
		if (ids == null || ids.size() != siblings.size() || !known.equals(new HashSet<>(ids))) {
			throw invalidOrder();
		}
		List<UUID> before = siblings.stream().map(Category::getId).toList();
		List<Category> ordered = new ArrayList<>();
		for (UUID id : ids) {
			ordered.add(tree.find(id));
		}
		renumber(ordered, actor(actorId), now());
		if (!before.equals(ids)) {
			Map<String, Object> old = new LinkedHashMap<>();
			old.put("parentId", parentId);
			old.put("ids", before);
			Map<String, Object> next = new LinkedHashMap<>();
			next.put("parentId", parentId);
			next.put("ids", ids);
			this.auditLog.record(AuditAction.CATEGORIES_REORDERED, actorId, TARGET, parentId, old, next);
		}
		Tree after = tree();
		return ordered.stream().map((category) -> response(after, category)).toList();
	}

	/** 1, 2, 3... in this order; only the rows whose place changes are written. */
	private static void renumber(List<Category> ordered, User actor, Instant now) {
		for (int i = 0; i < ordered.size(); i++) {
			if (ordered.get(i).getDisplayOrder() != i + 1) {
				ordered.get(i).setDisplayOrder(i + 1, actor, now);
			}
		}
	}

	private CategoryResponse response(Tree tree, Category category) {
		List<CategoryResponse> children = tree.children(category.getId())
			.stream()
			.map((child) -> response(tree, child))
			.toList();
		return new CategoryResponse(category.getId(), category.getParentId(), category.getName(),
				category.getDescription(), category.getDisplayOrder(), category.isActive(), tree.visible(category),
				category.getBookingFormKey(), tree.effectiveForm(category), this.usage.productCount(category.getId()), category.getCreatedAt(),
				category.getUpdatedAt(), ConfigRules.person(category.getUpdatedBy()), children);
	}

	/** Every category, loaded once (the table is small). */
	private Tree tree() {
		// Owner, 2026-12-30 (form-off): a form that is off no longer hides its categories.
		return new Tree(this.categories.findAllOrdered(), java.util.Set.of());
	}

	private static void requireFreeName(List<Category> siblings, String name, UUID self) {
		String lower = name.toLowerCase(Locale.ROOT);
		for (Category sibling : siblings) {
			if (!sibling.getId().equals(self) && sibling.getName().toLowerCase(Locale.ROOT).equals(lower)) {
				throw ConfigRules.conflict("category_name_taken", "This name is already used here");
			}
		}
	}

	private static int last(List<Category> siblings) {
		return siblings.stream().mapToInt(Category::getDisplayOrder).max().orElse(0) + 1;
	}

	private User actor(UUID actorId) {
		return this.users.findById(actorId).orElseThrow(ApiException::unauthorized);
	}

	private static String name(CategoryRequest body) {
		return ConfigRules.required(body.name(), "name", ConfigRules.NAME_MIN, ConfigRules.NAME_MAX);
	}

	private static String description(CategoryRequest body) {
		return ConfigRules.optional(body.description(), "description", DESCRIPTION_MAX);
	}

	/**
	 * The key of an existing booking form. A main category must have one (batch 9; left out = the default
	 * form, "booking"); a sub-category may leave it empty = same as its main category.
	 * @param current the category's key now (null for a new category)
	 * @param parentId null for a main category
	 */
	private String bookingFormKey(CategoryRequest body, String current, UUID parentId) {
		String key = ConfigRules.optional(body.bookingFormKey(), "bookingFormKey", BOOKING_FORM_KEY_MAX);
		List<String> keys = this.forms.keys();
		if (key != null && !key.equals(current) && !keys.contains(key)) {
			throw ConfigRules.invalid("bookingFormKey: one of " + String.join(", ", keys));
		}
		if (key == null && parentId == null) {
			return defaultForm(keys);
		}
		return key;
	}

	/** The form a main category gets when none is given: booking, else the first form. */
	private static String defaultForm(List<String> keys) {
		if (keys.contains("booking")) {
			return "booking";
		}
		if (keys.isEmpty()) {
			throw ConfigRules.invalid("bookingFormKey: make a booking form first");
		}
		return keys.get(0);
	}

	private static int displayOrder(int value) {
		if (value < 1) {
			throw ConfigRules.invalid("displayOrder: 1 or more");
		}
		return value;
	}

	private static ApiException invalidOrder() {
		return ApiException.badRequest("invalid_order", "The order is not valid",
				List.of("ids: every id of that list (the top level, or one parent's sub-categories), each once"));
	}

	private Instant now() {
		return this.clock.instant();
	}

	/** The categories in memory: by id, and the children of each parent in order. */
	private static final class Tree {

		private final Map<UUID, Category> byId = new HashMap<>();

		private final Map<UUID, List<Category>> children = new HashMap<>();

		private final List<Category> topLevel = new ArrayList<>();

		/** The keys of the booking forms that are off: their categories are not visible. */
		private final Set<String> offForms;

		Tree(List<Category> ordered, Set<String> offForms) {
			this.offForms = offForms;
			for (Category category : ordered) {
				this.byId.put(category.getId(), category);
				if (category.getParentId() == null) {
					this.topLevel.add(category);
				}
				else {
					this.children.computeIfAbsent(category.getParentId(), (key) -> new ArrayList<>()).add(category);
				}
			}
		}

		boolean contains(UUID id) {
			return this.byId.containsKey(id);
		}

		Category find(UUID id) {
			Category category = this.byId.get(id);
			if (category == null) {
				throw ConfigRules.notFound("category_not_found", "Category not found");
			}
			return category;
		}

		/** The children of a parent (null: the top level), in order. */
		List<Category> children(UUID parentId) {
			return (parentId == null) ? this.topLevel : this.children.getOrDefault(parentId, List.of());
		}

		/** Its own form, else the nearest category above with one (batch 9). */
		String effectiveForm(Category category) {
			Category current = category;
			Set<UUID> seen = new HashSet<>();
			while (current != null && seen.add(current.getId())) {
				if (current.getBookingFormKey() != null) {
					return current.getBookingFormKey();
				}
				current = (current.getParentId() != null) ? this.byId.get(current.getParentId()) : null;
			}
			return null;
		}

		/** Active, its booking form (if any) on, and the same for every ancestor. */
		boolean visible(Category category) {
			Category current = category;
			Set<UUID> seen = new HashSet<>();
			while (current != null && seen.add(current.getId())) {
				if (!current.isActive()
						|| (current.getBookingFormKey() != null && this.offForms.contains(current.getBookingFormKey()))) {
					return false;
				}
				current = (current.getParentId() != null) ? this.byId.get(current.getParentId()) : null;
			}
			return true;
		}

		/**
		 * The parent must exist and not be the item itself or one of its descendants (no cycles).
		 * @throws ApiException 400 invalid_parent
		 */
		void requireParent(UUID parentId, UUID self) {
			Category parent = this.byId.get(parentId);
			if (parent == null) {
				throw invalidParent("parentId: unknown category");
			}
			if (self == null) {
				return;
			}
			Category current = parent;
			Set<UUID> seen = new HashSet<>();
			while (current != null && seen.add(current.getId())) {
				if (current.getId().equals(self)) {
					throw invalidParent("parentId: an item can't go under itself or one of its own sub-categories");
				}
				current = (current.getParentId() != null) ? this.byId.get(current.getParentId()) : null;
			}
		}

		private static ApiException invalidParent(String reason) {
			return ApiException.badRequest("invalid_parent", "The parent category is not valid", List.of(reason));
		}

	}

}
