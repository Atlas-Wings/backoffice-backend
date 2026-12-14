package ma.atlaswings.backoffice.configuration;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import ma.atlaswings.backoffice.user.User;

/**
 * A product category (CFG-03..07). Categories form a tree with unlimited levels (parentId).
 * Inactive: hidden from the forms, no new products; an inactive category hides everything below
 * it too.
 */
@Entity
@Table(name = "categories")
public class Category {

	@Id
	private UUID id;

	@Column(nullable = false, length = 60)
	private String name;

	@Column(length = 200)
	private String description;

	@Column(name = "display_order", nullable = false)
	private int displayOrder;

	@Column(nullable = false)
	private boolean active;

	@Column(name = "booking_form_key", length = 60)
	private String bookingFormKey;

	/** The parent category, or null for a top-level one. */
	@Column(name = "parent_id")
	private UUID parentId;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "updated_by")
	private User updatedBy;

	protected Category() {
	}

	public Category(UUID parentId, String name, String description, int displayOrder, String bookingFormKey,
			boolean active, User by, Instant now) {
		this.id = UUID.randomUUID();
		this.parentId = parentId;
		this.createdAt = now;
		update(name, description, displayOrder, bookingFormKey, active, by, now);
	}

	public void update(String name, String description, int displayOrder, String bookingFormKey, boolean active,
			User by, Instant now) {
		this.name = name;
		this.description = description;
		this.displayOrder = displayOrder;
		this.bookingFormKey = bookingFormKey;
		this.active = active;
		changed(by, now);
	}

	public void setActive(boolean active, User by, Instant now) {
		this.active = active;
		changed(by, now);
	}

	/** Moves the category to another parent (or to the top level), at this place. */
	/** Batch 9: a sub-category moved to the top gets a form (main categories must have one). */
	public void useForm(String bookingFormKey, User by, Instant now) {
		this.bookingFormKey = bookingFormKey;
		changed(by, now);
	}

	public void moveTo(UUID parentId, int displayOrder, User by, Instant now) {
		this.parentId = parentId;
		this.displayOrder = displayOrder;
		changed(by, now);
	}

	public void setDisplayOrder(int displayOrder, User by, Instant now) {
		this.displayOrder = displayOrder;
		changed(by, now);
	}

	private void changed(User by, Instant now) {
		this.updatedBy = by;
		this.updatedAt = now;
	}

	/** The values shown in the action log. */
	public Map<String, Object> values() {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("parentId", this.parentId);
		values.put("name", this.name);
		values.put("description", this.description);
		values.put("displayOrder", this.displayOrder);
		values.put("bookingFormKey", this.bookingFormKey);
		values.put("active", this.active);
		return values;
	}

	public UUID getId() {
		return this.id;
	}

	public UUID getParentId() {
		return this.parentId;
	}

	public boolean isTopLevel() {
		return this.parentId == null;
	}

	public String getName() {
		return this.name;
	}

	public String getDescription() {
		return this.description;
	}

	public int getDisplayOrder() {
		return this.displayOrder;
	}

	public boolean isActive() {
		return this.active;
	}

	public String getBookingFormKey() {
		return this.bookingFormKey;
	}

	public Instant getCreatedAt() {
		return this.createdAt;
	}

	public Instant getUpdatedAt() {
		return this.updatedAt;
	}

	public User getUpdatedBy() {
		return this.updatedBy;
	}

}
