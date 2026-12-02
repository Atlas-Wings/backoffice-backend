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

/** A product category (CFG-03..07). Inactive: hidden from the forms, no new products. */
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

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "updated_by")
	private User updatedBy;

	protected Category() {
	}

	public Category(String name, String description, int displayOrder, String bookingFormKey, boolean active,
			User by, Instant now) {
		this.id = UUID.randomUUID();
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
