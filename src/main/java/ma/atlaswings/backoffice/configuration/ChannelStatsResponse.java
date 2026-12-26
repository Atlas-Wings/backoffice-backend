package ma.atlaswings.backoffice.configuration;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Channel stats for a date range.
 * @param bucket "day" (90 days or less) or "week" (Monday to Sunday; the first week starts
 * at from)
 * @param brandId the brand filter, or null for all brands
 * @param channels every channel (same order as the channel list), with totals and a
 * zero-filled series
 */
public record ChannelStatsResponse(LocalDate from, LocalDate to, String bucket, UUID brandId,
		List<ChannelLine> channels) {

	/**
	 * @param visits the brand websites' visits (POST /api/public/visits)
	 * @param requests the requests sent on both forms (a transfer round trip once), from the bookings
	 * @param bookings of those requests, the ones that became a booking (CONFIRMED, ASSIGNED, DONE)
	 */
	public record ChannelLine(UUID channelId, String name, String code, boolean builtIn, boolean active, long visits,
			long requests, long bookings, List<Point> series) {
	}

	/** @param start the bucket's first day */
	public record Point(LocalDate start, long visits, long requests, long bookings) {
	}

}
