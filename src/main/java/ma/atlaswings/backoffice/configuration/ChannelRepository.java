package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ChannelRepository extends JpaRepository<Channel, UUID> {

	/** Built-in first (Direct, SEO), then by name. */
	@Query("select c from Channel c left join fetch c.updatedBy order by c.builtIn desc, lower(c.name)")
	List<Channel> findAllOrdered();

	boolean existsByNameIgnoreCase(String name);

	boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);

	boolean existsByCode(String code);

	boolean existsByCodeAndIdNot(String code, UUID id);

}
