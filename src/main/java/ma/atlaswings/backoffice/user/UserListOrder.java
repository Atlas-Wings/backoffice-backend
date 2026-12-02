package ma.atlaswings.backoffice.user;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Root;

import org.springframework.data.jpa.domain.Specification;

/**
 * The ORDER BY of the Users table (filters nothing). Ties are broken by name, email and
 * id, so paging is stable. Not applied to count queries.
 */
final class UserListOrder {

	private UserListOrder() {
	}

	static Specification<User> of(UserSort sort, boolean descending, Instant now) {
		return (root, cq, cb) -> {
			if (cq == null || cq.getResultType() == Long.class || cq.getResultType() == long.class) {
				return null;
			}
			List<Order> orders = new ArrayList<>();
			switch (sort) {
				case NAME -> {
				}
				case ROLE -> {
					orders.add(order(cb, roleRank(root, cb), descending));
					orders.add(order(cb, root.get("fleetType"), descending));
				}
				case STATUS -> orders.add(order(cb, statusRank(root, cb, now), descending));
				case LAST_LOGIN -> {
					// Never logged in: always at the end.
					orders.add(cb.asc(cb.selectCase().when(cb.isNull(root.get("lastLoginAt")), 1).otherwise(0)));
					orders.add(order(cb, root.get("lastLoginAt"), descending));
				}
				case JOINED -> orders.add(order(cb, root.get("createdAt"), descending));
			}
			boolean byName = sort == UserSort.NAME && descending;
			orders.add(order(cb, cb.lower(root.get("displayName")), byName));
			orders.add(order(cb, root.get("email"), byName));
			orders.add(cb.asc(root.get("id")));
			cq.orderBy(orders);
			return null;
		};
	}

	private static Order order(CriteriaBuilder cb, Expression<?> expression, boolean descending) {
		return descending ? cb.desc(expression) : cb.asc(expression);
	}

	private static Expression<Integer> roleRank(Root<User> root, CriteriaBuilder cb) {
		return cb.<Integer>selectCase()
			.when(cb.equal(root.get("role"), Role.OWNER), 0)
			.when(cb.equal(root.get("role"), Role.MANAGER), 1)
			.otherwise(2);
	}

	/** Active 0, Invited 1, Invite expired 2, Disabled 3 (same rules as User.status). */
	private static Expression<Integer> statusRank(Root<User> root, CriteriaBuilder cb, Instant now) {
		return cb.<Integer>selectCase()
			.when(cb.isFalse(root.get("enabled")), 3)
			.when(cb.isNotNull(root.get("activatedAt")), 0)
			.when(cb.lessThanOrEqualTo(root.get("inviteExpiresAt"), now), 2)
			.otherwise(1);
	}

}
