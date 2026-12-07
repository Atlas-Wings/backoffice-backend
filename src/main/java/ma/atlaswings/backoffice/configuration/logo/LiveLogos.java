package ma.atlaswings.backoffice.configuration.logo;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import ma.atlaswings.backoffice.common.ApiException;

import org.springframework.stereotype.Component;

/**
 * Logos fetched live from the brands' websites (owner decision: fetched logos are NOT stored
 * in the database). A short in-memory cache keeps it fast and polite to the websites: a found
 * logo is kept {@link #TTL}, a failed fetch {@link #FAIL_TTL} (so a broken site answers 404
 * at once). The cache is bounded ({@link #MAX_TOTAL_BYTES}, least recently used first out)
 * and is lost on restart. One fetch at a time per brand.
 */
@Component
public class LiveLogos {

	public static final Duration TTL = Duration.ofHours(12);

	public static final Duration FAIL_TTL = Duration.ofMinutes(5);

	static final long MAX_TOTAL_BYTES = 32L * 1024 * 1024;

	private final LogoFinder finder;

	private final Clock clock;

	/** Access order: the first entry is the least recently used. */
	private final LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);

	private final Map<UUID, Object> locks = new ConcurrentHashMap<>();

	/** Changes when a brand's logo may have changed ("Fetch again", a new website): the URL's ?v=. */
	private final Map<UUID, Long> versions = new ConcurrentHashMap<>();

	private final long startVersion;

	private long totalBytes;

	public LiveLogos(LogoFinder finder, Clock clock) {
		this.finder = finder;
		this.clock = clock;
		this.startVersion = clock.millis();
	}

	/** The brand's logo: from the cache, else fetched now. Empty when the site has none (or failed). */
	public Optional<LogoFinder.FoundLogo> get(UUID brandId, String websiteUrl) {
		Entry cached = cached(brandId, websiteUrl);
		if (cached != null) {
			return Optional.ofNullable(cached.logo());
		}
		synchronized (lock(brandId)) {
			cached = cached(brandId, websiteUrl);
			if (cached != null) {
				return Optional.ofNullable(cached.logo());
			}
			try {
				return Optional.of(load(brandId, websiteUrl));
			}
			catch (ApiException | HostGuard.BlockedException ex) {
				return Optional.empty();
			}
		}
	}

	/**
	 * "Fetch again": forgets the cached logo and fetches it now.
	 * @return the previous cached logo (null when there was none) and the new one
	 * @throws ApiException the fetch error (it is cached as a failure too)
	 */
	public Refreshed refresh(UUID brandId, String websiteUrl) {
		synchronized (lock(brandId)) {
			Entry previous;
			synchronized (this.entries) {
				previous = this.entries.get(brandId);
			}
			LogoFinder.FoundLogo before = (previous != null && previous.websiteUrl().equals(websiteUrl))
					? previous.logo() : null;
			this.versions.put(brandId, this.clock.millis());
			return new Refreshed(before, load(brandId, websiteUrl));
		}
	}

	/** The website changed: the next request fetches the new one. */
	public void forget(UUID brandId) {
		synchronized (this.entries) {
			remove(brandId);
		}
		this.versions.put(brandId, this.clock.millis());
	}

	/** For the logo URL (?v=): changes when the logo may have changed. */
	public long version(UUID brandId) {
		return this.versions.getOrDefault(brandId, this.startVersion);
	}

	private LogoFinder.FoundLogo load(UUID brandId, String websiteUrl) {
		Instant now = this.clock.instant();
		try {
			LogoFinder.FoundLogo logo = this.finder.find(websiteUrl);
			put(brandId, new Entry(websiteUrl, logo, now.plus(TTL)));
			return logo;
		}
		catch (ApiException | HostGuard.BlockedException ex) {
			put(brandId, new Entry(websiteUrl, null, now.plus(FAIL_TTL)));
			throw ex;
		}
	}

	private Entry cached(UUID brandId, String websiteUrl) {
		synchronized (this.entries) {
			Entry entry = this.entries.get(brandId);
			if (entry == null) {
				return null;
			}
			if (!entry.websiteUrl().equals(websiteUrl) || !this.clock.instant().isBefore(entry.expiresAt())) {
				remove(brandId);
				return null;
			}
			return entry;
		}
	}

	private void put(UUID brandId, Entry entry) {
		synchronized (this.entries) {
			remove(brandId);
			this.entries.put(brandId, entry);
			this.totalBytes += entry.size();
			Iterator<Map.Entry<UUID, Entry>> oldest = this.entries.entrySet().iterator();
			while (this.totalBytes > MAX_TOTAL_BYTES && oldest.hasNext()) {
				Map.Entry<UUID, Entry> first = oldest.next();
				if (first.getKey().equals(brandId)) {
					continue;
				}
				this.totalBytes -= first.getValue().size();
				oldest.remove();
			}
		}
	}

	/** Call with {@code entries} locked. */
	private void remove(UUID brandId) {
		Entry old = this.entries.remove(brandId);
		if (old != null) {
			this.totalBytes -= old.size();
		}
	}

	private Object lock(UUID brandId) {
		return this.locks.computeIfAbsent(brandId, (id) -> new Object());
	}

	/** @param logo null: the fetch failed (kept a few minutes) */
	private record Entry(String websiteUrl, LogoFinder.FoundLogo logo, Instant expiresAt) {

		long size() {
			return (this.logo != null) ? this.logo.bytes().length : 0;
		}

	}

	/** @param before the cached logo before "Fetch again" (null when there was none) */
	public record Refreshed(LogoFinder.FoundLogo before, LogoFinder.FoundLogo after) {
	}

}
