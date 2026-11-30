package ma.atlaswings.backoffice.twofactor;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BackupCodeRepository extends JpaRepository<BackupCode, UUID> {

	List<BackupCode> findByUserIdAndUsedAtIsNull(UUID userId);

	long countByUserIdAndUsedAtIsNull(UUID userId);

	@Modifying(flushAutomatically = true)
	@Query("delete from BackupCode c where c.userId = :userId")
	int deleteAllByUserId(@Param("userId") UUID userId);

}
