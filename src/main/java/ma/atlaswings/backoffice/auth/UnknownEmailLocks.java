package ma.atlaswings.backoffice.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import ma.atlaswings.backoffice.config.AppProperties;

import org.springframework.stereotype.Component;

/**
 * The same lock as a real account (5 wrong passwords in a row = 15 minutes), but for
 * emails that have no account. So a 423 does not tell an attacker that the email
 * exists. In memory only: lost on restart, which is fine for one instance.
 */
@Component
public class UnknownEmailLocks {

	/** Remove old entries when the map gets this big, so it cannot grow forever. */
	private static final int CLEANUP_SIZE = 10_000;

	private final Map<String, State> states = new ConcurrentHashMap<>();

	private final int maxFailedAttempts;

	private final Duration lockTime;

	private final Clock clock;

	public UnknownEmailLocks(AppProperties properties, Clock clock) {
		this.maxFailedAttempts = properties.auth().maxFailedAttempts();
		this.lockTime = properties.auth().lockTime();
		this.clock = clock;
	}

	/** Seconds until the lock ends, 0 if not locked. */
	public long lockSecondsLeft(String email) {
		State state = this.states.get(email);
		Instant now = this.clock.instant();
		if (state == null || state.lockedUntil() == null || !now.isBefore(state.lockedUntil())) {
			return 0;
		}
		return Math.max(1, Duration.between(now, state.lockedUntil()).toSeconds());
	}

	public void recordFailure(String email) {
		Instant now = this.clock.instant();
		if (this.states.size() >= CLEANUP_SIZE) {
			this.states.values().removeIf((state) -> state.isStale(now, this.lockTime));
		}
		this.states.compute(email, (key, state) -> {
			int failures = ((state == null) ? 0 : state.failures()) + 1;
			return (failures >= this.maxFailedAttempts) ? new State(0, now.plus(this.lockTime), now)
					: new State(failures, null, now);
		});
	}

	/** Forgets all emails (used by tests). */
	public void clear() {
		this.states.clear();
	}

	private record State(int failures, Instant lockedUntil, Instant lastFailure) {

		boolean isStale(Instant now, Duration lockTime) {
			Instant end = (this.lockedUntil != null) ? this.lockedUntil : this.lastFailure.plus(lockTime);
			return !now.isBefore(end);
		}

	}

}
