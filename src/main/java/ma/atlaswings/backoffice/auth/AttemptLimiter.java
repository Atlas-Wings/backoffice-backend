package ma.atlaswings.backoffice.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple in-memory limiter: at most {@code maxAttempts} per key in a fixed time window
 * that starts at the first attempt. State is lost on restart, which is fine for one
 * instance.
 */
public class AttemptLimiter {

	/** Remove old windows when the map gets this big, so it cannot grow forever. */
	private static final int CLEANUP_SIZE = 10_000;

	private final int maxAttempts;

	private final Duration window;

	private final Clock clock;

	private final Map<String, Window> windows = new ConcurrentHashMap<>();

	public AttemptLimiter(int maxAttempts, Duration window, Clock clock) {
		this.maxAttempts = maxAttempts;
		this.window = window;
		this.clock = clock;
	}

	/**
	 * Counts one attempt if the key is not over the limit.
	 * @return false if the key is over the limit (nothing is counted)
	 */
	public boolean tryAcquire(String key) {
		Instant now = this.clock.instant();
		if (this.windows.size() >= CLEANUP_SIZE) {
			this.windows.values().removeIf((w) -> w.isOver(now));
		}
		Window current = this.windows.get(key);
		if (current != null && !current.isOver(now) && current.count() >= this.maxAttempts) {
			return false;
		}
		this.windows.compute(key, (k, w) -> (w == null || w.isOver(now)) ? new Window(now.plus(this.window), 1)
				: new Window(w.end(), w.count() + 1));
		return true;
	}

	/** Seconds until the key's window ends (at least 1), for Retry-After. */
	public long secondsLeft(String key) {
		Window current = this.windows.get(key);
		Instant now = this.clock.instant();
		if (current == null || current.isOver(now)) {
			return 1;
		}
		return Math.max(1, Duration.between(now, current.end()).toSeconds());
	}

	/** Forgets all keys. */
	public void clear() {
		this.windows.clear();
	}

	private record Window(Instant end, int count) {

		boolean isOver(Instant now) {
			return !now.isBefore(this.end);
		}

	}

}
