package ma.atlaswings.backoffice.configuration;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Booking requests per brand for one year, by quarter: the same series shape as the channel
 * stats (a total plus one point per bucket), with 4 points (Q1 Jan-Mar ... Q4 Oct-Dec).
 * @param bucket always "quarter"
 * @param brands every brand (same order as the brand list)
 */
public record BrandStatsResponse(int year, LocalDate from, LocalDate to, String bucket, List<BrandLine> brands) {

	public record BrandLine(UUID brandId, String publicId, String name, boolean active, long requests,
			List<Point> series) {
	}

	/**
	 * @param start the quarter's first day
	 * @param quarter 1 to 4
	 */
	public record Point(LocalDate start, int quarter, long requests) {
	}

}
