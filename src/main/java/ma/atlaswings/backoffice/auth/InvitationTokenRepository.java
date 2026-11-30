package ma.atlaswings.backoffice.auth;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InvitationTokenRepository extends JpaRepository<InvitationToken, UUID> {

	Optional<InvitationToken> findByTokenHash(String tokenHash);

	@Modifying(flushAutomatically = true)
	@Query("delete from InvitationToken t where t.user.id = :userId")
	int deleteAllByUserId(@Param("userId") UUID userId);

}
