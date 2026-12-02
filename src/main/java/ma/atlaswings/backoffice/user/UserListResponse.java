package ma.atlaswings.backoffice.user;

import java.util.List;
import java.util.Map;

/**
 * One page of the Users table (same fields as the other paged lists) plus the counts per
 * status for the Status filter.
 * @param page 0-based page number
 * @param counts per status, for the same search and role filter (not the status filter)
 */
public record UserListResponse(List<UserResponse> items, int page, int size, long totalItems, int totalPages,
		Map<UserStatus, Long> counts) {
}
