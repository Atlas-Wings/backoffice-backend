package ma.atlaswings.backoffice.configuration.logo;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * Logos fetched for a preview, kept in memory for {@link #TTL} so the brand can be saved
 * with them (by token). One instance of the app is enough for this; at most
 * {@link #MAX_ENTRIES} are kept. A token works for the user who made it only.
 */
@Component
public class LogoPreviews {

	static final Duration TTL = Duration.ofMinutes(15);

	static final int MAX_ENTRIES = 100;

	private final SecureRandom random = new SecureRandom();

	private final Map<String, Entry> entries = new ConcurrentHashMap<>();

	private final Clock clock;

	public LogoPreviews(Clock clock) {
		this.clock = clock;
	}

	/** @return the token */
	public String put(UUID userId, LogoFinder.FoundLogo logo) {
		removeOld();
		byte[] raw = new byte[24];
		this.random.nextBytes(raw);
		String token = "logo_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
		this.entries.put(token, new Entry(userId, logo, this.clock.instant().plus(TTL)));
		return token;
	}

	/** Takes the logo (a token works once). Empty when unknown, expired or someone else's. */
	public Optional<LogoFinder.FoundLogo> take(UUID userId, String token) {
		if (token == null) {
			return Optional.empty();
		}
		Entry entry = this.entries.remove(token);
		if (entry == null || !entry.userId().equals(userId) || !this.clock.instant().isBefore(entry.expiresAt())) {
			return Optional.empty();
		}
		return Optional.of(entry.logo());
	}

	private void removeOld() {
		Instant now = this.clock.instant();
		this.entries.values().removeIf((entry) -> !now.isBefore(entry.expiresAt()));
		Iterator<String> keys = this.entries.keySet().iterator();
		while (this.entries.size() >= MAX_ENTRIES && keys.hasNext()) {
			keys.next();
			keys.remove();
		}
	}

	private record Entry(UUID userId, LogoFinder.FoundLogo logo, Instant expiresAt) {
	}

}
