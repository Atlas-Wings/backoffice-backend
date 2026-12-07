package ma.atlaswings.backoffice.configuration;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CategoryRepository extends JpaRepository<Category, UUID> {

	/** Every category and sub-category, by display order, then name. */
	@Query("select c from Category c left join fetch c.updatedBy order by c.displayOrder, lower(c.name)")
	List<Category> findAllOrdered();

	/** The top-level categories, or the sub-categories of one parent, in order. */
	@Query("select c from Category c where c.parentId is null order by c.displayOrder, lower(c.name)")
	List<Category> findTopLevel();

	@Query("select c from Category c where c.parentId = :parentId order by c.displayOrder, lower(c.name)")
	List<Category> findChildren(UUID parentId);

}
