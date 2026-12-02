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

/** A brand: one website that sends requests (CFG-08..12). */
@Entity
@Table(name = "brands")
public class Brand {

	@Id
	private UUID id;

	/** "brand_" + 8 letters/digits; never changes (CFG-09). */
	@Column(name = "public_id", nullable = false, length = 20, updatable = false)
	private String publicId;

	@Column(nullable = false, length = 60)
	private String name;

	@Column(name = "website_url", nullable = false, length = 255)
	private String websiteUrl;

	@Column(nullable = false)
	private boolean active;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "updated_by")
	private User updatedBy;

	protected Brand() {
	}

	public Brand(String publicId, String name, String websiteUrl, boolean active, User by, Instant now) {
		this.id = UUID.randomUUID();
		this.publicId = publicId;
		this.createdAt = now;
		update(name, websiteUrl, active, by, now);
	}

	public void update(String name, String websiteUrl, boolean active, User by, Instant now) {
		this.name = name;
		this.websiteUrl = websiteUrl;
		this.active = active;
		changed(by, now);
	}

	public void setActive(boolean active, User by, Instant now) {
		this.active = active;
		changed(by, now);
	}

	/** A logo change also counts as a change of the brand. */
	public void changed(User by, Instant now) {
		this.updatedBy = by;
		this.updatedAt = now;
	}

	public Map<String, Object> values() {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("publicId", this.publicId);
		values.put("name", this.name);
		values.put("websiteUrl", this.websiteUrl);
		values.put("active", this.active);
		return values;
	}

	public UUID getId() {
		return this.id;
	}

	public String getPublicId() {
		return this.publicId;
	}

	public String getName() {
		return this.name;
	}

	public String getWebsiteUrl() {
		return this.websiteUrl;
	}

	public boolean isActive() {
		return this.active;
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
