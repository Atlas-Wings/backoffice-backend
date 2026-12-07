package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface BrandRepository extends JpaRepository<Brand, UUID> {

	@Query("select b from Brand b left join fetch b.updatedBy order by lower(b.name)")
	List<Brand> findAllOrdered();

	boolean existsByNameIgnoreCase(String name);

	boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);

	boolean existsByWebsiteUrl(String websiteUrl);

	boolean existsByWebsiteUrlAndIdNot(String websiteUrl, UUID id);

	boolean existsByPublicId(String publicId);

	java.util.Optional<Brand> findByPublicId(String publicId);

}
