package ma.atlaswings.backoffice.twofactor;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One single-use backup code, stored hashed. */
@Entity
@Table(name = "backup_codes")
public class BackupCode {

	@Id
	private UUID id;

	@Column(name = "user_id", nullable = false)
	private UUID userId;

	@Column(name = "code_hash", nullable = false)
	private String codeHash;

	@Column(name = "used_at")
	private Instant usedAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected BackupCode() {
	}

	BackupCode(UUID userId, String codeHash, Instant now) {
		this.id = UUID.randomUUID();
		this.userId = userId;
		this.codeHash = codeHash;
		this.createdAt = now;
	}

	String getCodeHash() {
		return this.codeHash;
	}

	void markUsed(Instant now) {
		this.usedAt = now;
	}

}
