package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CategoryRepository extends JpaRepository<Category, UUID> {

	/** Display order, then name. */
	@Query("select c from Category c left join fetch c.updatedBy order by c.displayOrder, lower(c.name)")
	List<Category> findAllOrdered();

	boolean existsByNameIgnoreCase(String name);

	boolean existsByNameIgnoreCaseAndIdNot(String name, UUID id);

	@Query("select coalesce(max(c.displayOrder), 0) from Category c")
	int maxDisplayOrder();

}
