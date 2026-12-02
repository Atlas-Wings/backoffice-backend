package ma.atlaswings.backoffice.audit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Sign-in activity for a date range (days in Africa/Casablanca time).
 * @param days only days with something, oldest first
 * @param totals for the whole range
 * @param last the latest sign-in ever (not only in the range), or null if none
 * @param joinedAt when the account was activated (or created, for an invite)
 */
public record SignInActivityResponse(LocalDate from, LocalDate to, List<Day> days, Totals totals, Last last,
		Instant joinedAt) {

	/**
	 * @param ok sign-ins that day
	 * @param failed failed tries that day (wrong password or code, locked, tried while locked)
	 */
	public record Day(LocalDate date, long ok, long failed) {
	}

	public record Totals(long daysWithSignIn, long signIns, long failed) {
	}

	/**
	 * @param device short name like "Edge on Windows" (null if unknown)
	 * @param userAgent the raw User-Agent
	 * @param ip client IP (same rule as the action log)
	 */
	public record Last(Instant at, String device, String userAgent, String ip) {
	}

}
