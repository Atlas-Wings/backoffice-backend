package ma.atlaswings.backoffice.auth;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {

	Optional<PasswordResetToken> findByTokenHash(String tokenHash);

	@Modifying(flushAutomatically = true)
	@Query("delete from PasswordResetToken t where t.user.id = :userId")
	int deleteAllByUserId(@Param("userId") UUID userId);

}
