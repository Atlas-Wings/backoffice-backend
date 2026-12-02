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
 * Where a request came from (CFG-13..18). Direct and SEO are built in: made by the
 * migration, they can't be edited, deactivated or deleted.
 */
@Entity
@Table(name = "channels")
public class Channel {

	@Id
	private UUID id;

	@Column(nullable = false, length = 60)
	private String name;

	@Column(nullable = false, length = 24)
	private String code;

	@Column(nullable = false)
	private boolean active;

	@Column(name = "built_in", nullable = false, updatable = false)
	private boolean builtIn;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "updated_by")
	private User updatedBy;

	protected Channel() {
	}

	public Channel(String name, String code, boolean active, User by, Instant now) {
		this.id = UUID.randomUUID();
		this.builtIn = false;
		this.createdAt = now;
		update(name, code, active, by, now);
	}

	public void update(String name, String code, boolean active, User by, Instant now) {
		this.name = name;
		this.code = code;
		this.active = active;
		this.updatedBy = by;
		this.updatedAt = now;
	}

	public void setActive(boolean active, User by, Instant now) {
		this.active = active;
		this.updatedBy = by;
		this.updatedAt = now;
	}

	public Map<String, Object> values() {
		Map<String, Object> values = new LinkedHashMap<>();
		values.put("name", this.name);
		values.put("code", this.code);
		values.put("active", this.active);
		return values;
	}

	public UUID getId() {
		return this.id;
	}

	public String getName() {
		return this.name;
	}

	public String getCode() {
		return this.code;
	}

	public boolean isActive() {
		return this.active;
	}

	public boolean isBuiltIn() {
		return this.builtIn;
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
