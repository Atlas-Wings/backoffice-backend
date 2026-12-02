package ma.atlaswings.backoffice.configuration;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;
import ma.atlaswings.backoffice.user.UserResponse;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Categories (CFG-03..07). Never deleted, only deactivated (owner decision). Every change
 * goes to the action log (CFG-02).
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

	public CategoryService(CategoryRepository categories, UserRepository users, ConfigUsage usage, AuditLog auditLog,
			Clock clock) {
		this.categories = categories;
		this.users = users;
		this.usage = usage;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<CategoryResponse> list() {
		return this.categories.findAllOrdered().stream().map(this::response).toList();
	}

	@Transactional(readOnly = true)
	public CategoryResponse get(UUID id) {
		return response(find(id));
	}

	/** @throws ApiException 400 validation_error, 409 category_name_taken */
	@Transactional
	public CategoryResponse create(UUID actorId, CategoryRequest body) {
		String name = name(body);
		if (this.categories.existsByNameIgnoreCase(name)) {
			throw nameTaken();
		}
		int order = (body.displayOrder() != null) ? displayOrder(body.displayOrder())
				: this.categories.maxDisplayOrder() + 1;
		Category category = new Category(name, description(body), order, bookingFormKey(body),
				(body.active() == null) || body.active(), actor(actorId), now());
		this.categories.saveAndFlush(category);
		this.auditLog.record(AuditAction.CATEGORY_CREATED, actorId, TARGET, category.getId(), null, category.values());
		return response(category);
	}

	/**
	 * The full category. Left out: displayOrder and active keep their value; description and
	 * bookingFormKey become empty. @throws ApiException 404, 400, 409 category_name_taken
	 */
	@Transactional
	public CategoryResponse update(UUID actorId, UUID id, CategoryRequest body) {
		Category category = find(id);
		String name = name(body);
		if (this.categories.existsByNameIgnoreCaseAndIdNot(name, id)) {
			throw nameTaken();
		}
		Map<String, Object> before = category.values();
		int order = (body.displayOrder() != null) ? displayOrder(body.displayOrder()) : category.getDisplayOrder();
		boolean active = (body.active() != null) ? body.active() : category.isActive();
		category.update(name, description(body), order, bookingFormKey(body), active, actor(actorId), now());
		this.categories.flush();
		if (!before.equals(category.values())) {
			this.auditLog.record(AuditAction.CATEGORY_UPDATED, actorId, TARGET, id, before, category.values());
		}
		return response(category);
	}

	@Transactional
	public CategoryResponse setActive(UUID actorId, UUID id, boolean active) {
		Category category = find(id);
		if (category.isActive() != active) {
			category.setActive(active, actor(actorId), now());
			this.auditLog.record(active ? AuditAction.CATEGORY_ACTIVATED : AuditAction.CATEGORY_DEACTIVATED, actorId,
					TARGET, id, Map.of("active", !active), Map.of("active", active));
		}
		return response(category);
	}

	/**
	 * New order: every category id once, first = 1. @throws ApiException 400 invalid_order
	 */
	@Transactional
	public List<CategoryResponse> reorder(UUID actorId, List<UUID> ids) {
		List<Category> all = this.categories.findAllOrdered();
		Set<UUID> known = new HashSet<>();
		all.forEach((category) -> known.add(category.getId()));
		if (ids == null || ids.size() != all.size() || !known.equals(new HashSet<>(ids))) {
			throw ApiException.badRequest("invalid_order", "The order is not valid",
					List.of("ids: every category id, each once"));
		}
		List<UUID> before = all.stream().map(Category::getId).toList();
		User actor = actor(actorId);
		Instant now = now();
		List<Category> ordered = new ArrayList<>();
		for (int i = 0; i < ids.size(); i++) {
			UUID id = ids.get(i);
			Category category = all.stream().filter((candidate) -> candidate.getId().equals(id)).findFirst().orElseThrow();
			if (category.getDisplayOrder() != i + 1) {
				category.setDisplayOrder(i + 1, actor, now);
			}
			ordered.add(category);
		}
		if (!before.equals(ids)) {
			this.auditLog.record(AuditAction.CATEGORIES_REORDERED, actorId, TARGET, null, Map.of("ids", before),
					Map.of("ids", ids));
		}
		return ordered.stream().map(this::response).toList();
	}

	private CategoryResponse response(Category category) {
		UserResponse.Inviter by = ConfigRules.person(category.getUpdatedBy());
		return new CategoryResponse(category.getId(), category.getName(), category.getDescription(),
				category.getDisplayOrder(), category.isActive(), category.getBookingFormKey(),
				this.usage.productCount(category.getId()), category.getCreatedAt(), category.getUpdatedAt(), by);
	}

	private Category find(UUID id) {
		return this.categories.findById(id)
			.orElseThrow(() -> ConfigRules.notFound("category_not_found", "Category not found"));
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

	private static String bookingFormKey(CategoryRequest body) {
		return ConfigRules.optional(body.bookingFormKey(), "bookingFormKey", BOOKING_FORM_KEY_MAX);
	}

	private static int displayOrder(int value) {
		if (value < 1) {
			throw ConfigRules.invalid("displayOrder: 1 or more");
		}
		return value;
	}

	private static ApiException nameTaken() {
		return ConfigRules.conflict("category_name_taken", "A category with this name already exists");
	}

	private Instant now() {
		return this.clock.instant();
	}

}
