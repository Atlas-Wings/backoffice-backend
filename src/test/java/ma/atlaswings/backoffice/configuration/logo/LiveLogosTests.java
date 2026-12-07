package ma.atlaswings.backoffice.configuration.logo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import ma.atlaswings.backoffice.common.ApiException;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpStatus;

/** The in-memory cache of live logos: how long, how big, and "Fetch again". */
class LiveLogosTests {

	private static final String SITE = "https://atlas.ma";

	private final MovingClock clock = new MovingClock(Instant.parse("2026-12-06T10:00:00Z"));

	private final LogoFinder finder = mock(LogoFinder.class);

	private final LiveLogos live = new LiveLogos(this.finder, this.clock);

	private final UUID brand = UUID.randomUUID();

	@Test
	void aFoundLogoIsKeptTwelveHours() {
		when(this.finder.find(SITE)).thenReturn(logo(1), logo(2));

		assertThat(this.live.get(this.brand, SITE)).map(LogoFinder.FoundLogo::bytes).hasValue(new byte[] { 1 });
		this.clock.move(LiveLogos.TTL.minusMinutes(1));
		assertThat(this.live.get(this.brand, SITE)).map(LogoFinder.FoundLogo::bytes).hasValue(new byte[] { 1 });
		this.clock.move(Duration.ofMinutes(2));
		assertThat(this.live.get(this.brand, SITE)).map(LogoFinder.FoundLogo::bytes).hasValue(new byte[] { 2 });
		verify(this.finder, times(2)).find(SITE);
	}

	@Test
	void aFailureIsKeptFiveMinutes() {
		when(this.finder.find(SITE)).thenThrow(new ApiException(HttpStatus.NOT_FOUND, "logo_not_found", "none"))
			.thenReturn(logo(1));

		assertThat(this.live.get(this.brand, SITE)).isEmpty();
		assertThat(this.live.get(this.brand, SITE)).isEmpty();
		this.clock.move(LiveLogos.FAIL_TTL.plusSeconds(1));
		assertThat(this.live.get(this.brand, SITE)).isPresent();
		verify(this.finder, times(2)).find(SITE);
	}

	@Test
	void aBlockedSiteIsAFailureToo() {
		when(this.finder.find(SITE)).thenThrow(new HostGuard.BlockedException("not a public address"));

		assertThat(this.live.get(this.brand, SITE)).isEmpty();
	}

	@Test
	void anotherWebsiteIsFetchedAgain() {
		when(this.finder.find(SITE)).thenReturn(logo(1));
		when(this.finder.find("https://other.ma")).thenReturn(logo(2));

		this.live.get(this.brand, SITE);
		assertThat(this.live.get(this.brand, "https://other.ma")).map(LogoFinder.FoundLogo::bytes)
			.hasValue(new byte[] { 2 });
	}

	@Test
	void refreshFetchesNowAndChangesTheVersion() {
		when(this.finder.find(SITE)).thenReturn(logo(1), logo(2));
		this.live.get(this.brand, SITE);
		long before = this.live.version(this.brand);
		this.clock.move(Duration.ofSeconds(1));

		LiveLogos.Refreshed refreshed = this.live.refresh(this.brand, SITE);

		assertThat(refreshed.before().bytes()).containsExactly(1);
		assertThat(refreshed.after().bytes()).containsExactly(2);
		assertThat(this.live.version(this.brand)).isGreaterThan(before);
		assertThat(this.live.get(this.brand, SITE)).map(LogoFinder.FoundLogo::bytes).hasValue(new byte[] { 2 });
	}

	@Test
	void aFailedRefreshSaysWhy() {
		when(this.finder.find(SITE))
			.thenThrow(new ApiException(HttpStatus.BAD_GATEWAY, "website_unreachable", "The website did not answer."));

		assertThatThrownBy(() -> this.live.refresh(this.brand, SITE)).isInstanceOfSatisfying(ApiException.class,
				(ex) -> assertThat(ex.getCode()).isEqualTo("website_unreachable"));
		assertThat(this.live.get(this.brand, SITE)).isEmpty();
	}

	@Test
	void theCacheIsBounded() {
		byte[] big = new byte[512 * 1024];
		when(this.finder.find(SITE)).thenAnswer((call) -> new LogoFinder.FoundLogo("image/png", big, SITE + "/i.png"));
		int brands = (int) (LiveLogos.MAX_TOTAL_BYTES / big.length) + 5;
		UUID first = UUID.randomUUID();
		this.live.get(first, SITE);
		for (int i = 1; i < brands; i++) {
			this.live.get(UUID.randomUUID(), SITE);
		}
		// The least recently used one was dropped, so it is fetched again.
		this.live.get(first, SITE);
		verify(this.finder, times(brands + 1)).find(SITE);
	}

	private static LogoFinder.FoundLogo logo(int marker) {
		return new LogoFinder.FoundLogo("image/png", new byte[] { (byte) marker }, SITE + "/icon.png");
	}

	private static final class MovingClock extends Clock {

		private Instant now;

		MovingClock(Instant now) {
			this.now = now;
		}

		void move(Duration duration) {
			this.now = this.now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return this.now;
		}

	}

}
