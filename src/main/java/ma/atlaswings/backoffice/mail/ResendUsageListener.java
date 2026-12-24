package ma.atlaswings.backoffice.mail;

/**
 * Told what Resend said about the sending quota (batch 24). Resend gives USED counts in its send response headers
 * (x-resend-monthly-quota; x-resend-daily-quota on the free plan only) and 429 daily_quota_exceeded /
 * monthly_quota_exceeded when a quota is full. Must never throw: the email matters more than the count.
 */
public interface ResendUsageListener {

	/** @param daily used today (UTC), or null (no header: paid plans) @param monthly used this month, or null */
	void used(Integer daily, Integer monthly);

	/** @param which "daily" or "monthly" */
	void quotaReached(String which);

}
