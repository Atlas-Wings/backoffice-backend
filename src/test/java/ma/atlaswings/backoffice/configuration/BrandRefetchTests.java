package ma.atlaswings.backoffice.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.configuration.logo.LiveLogos;
import ma.atlaswings.backoffice.configuration.logo.LogoFinder;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpStatus;

/**
 * Logos are fetched live (never stored); "Fetch again" refreshes the cache and says what
 * changed. The fetch itself: LogoFinderTests; the cache: LiveLogosTests.
 */
class BrandRefetchTests {

	private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

	private static final String SITE = "https://www.marrakechgo.com";

	private static final byte[] OLD = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1 };

	private static final byte[] NEW = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 2 };

	private final BrandRepository brands = mock(BrandRepository.class);

	private final BrandLogos logos = mock(BrandLogos.class);

	private final LogoFinder finder = mock(LogoFinder.class);

	private final AuditLog auditLog = mock(AuditLog.class);

	private final UUID actor = UUID.randomUUID();

	private final UserRepository users = mock(UserRepository.class);

	private BrandService service;

	@BeforeEach
	void setUp() {
		when(this.users.findById(this.actor)).thenReturn(Optional.of(mock(User.class)));
		Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
		this.service = new BrandService(this.brands, this.logos, this.users, new ConfigUsage(null) {

			@Override
			public long requestCount(java.util.UUID brandId) {
				return 0;
			}

		}, this.auditLog,
				new LiveLogos(this.finder, clock), this.finder, clock);
		when(this.logos.find(any())).thenReturn(Optional.empty());
	}

	@Test
	void theLogoIsFetchedLiveOnceAndNeverStored() {
		Brand brand = brand("Marrakech GO");
		when(this.finder.find(SITE)).thenReturn(found(OLD));

		BrandService.ShownLogo first = this.service.logo(brand.getId());
		BrandService.ShownLogo second = this.service.logo(brand.getId());

		assertThat(first.bytes()).isEqualTo(OLD);
		assertThat(first.source()).isEqualTo("website");
		assertThat(second.bytes()).isEqualTo(OLD);
		verify(this.finder, times(1)).find(SITE);
		verify(this.logos, never()).put(any(), any(), any(), any());
	}

	@Test
	void anUploadWinsOverTheWebsite() {
		Brand brand = brand("Marrakech GO");
		when(this.logos.find(brand.getId())).thenReturn(Optional.of(new BrandLogos.Logo("image/svg+xml", OLD, NOW)));

		BrandService.ShownLogo shown = this.service.logo(brand.getId());

		assertThat(shown.source()).isEqualTo("upload");
		verify(this.finder, never()).find(any());
	}

	@Test
	void noLogoIsA404AndTheFailureIsRemembered() {
		Brand brand = brand("Marrakech GO");
		when(this.finder.find(SITE))
			.thenThrow(new ApiException(HttpStatus.BAD_GATEWAY, "website_unreachable", "The website did not answer."));

		for (int i = 0; i < 3; i++) {
			assertThatThrownBy(() -> this.service.logo(brand.getId())).isInstanceOfSatisfying(ApiException.class,
					(ex) -> assertThat(ex.getCode()).isEqualTo("logo_not_found"));
		}
		verify(this.finder, times(1)).find(SITE);
	}

	@Test
	void fetchAgainFetchesNowAndFillsABareDomainName() {
		Brand brand = brand("marrakechgo.com");
		when(this.finder.find(SITE)).thenReturn(found(OLD), found(NEW));
		this.service.logo(brand.getId());
		String urlBefore = this.service.get(brand.getId()).logoUrl();

		BrandService.RefetchResult result = this.service.refetch(this.actor, brand.getId());

		assertThat(result.logoUpdated()).isTrue();
		assertThat(result.nameUpdated()).isTrue();
		assertThat(result.brand().name()).isEqualTo("Marrakech GO");
		assertThat(result.brand().logoSource()).isEqualTo("website");
		assertThat(result.sourceUrl()).isEqualTo(SITE + "/icon.png");
		assertThat(this.service.logo(brand.getId()).bytes()).isEqualTo(NEW);
		verify(this.finder, times(2)).find(SITE);
		verify(this.logos, never()).put(any(), any(), any(), any());
		verify(this.auditLog).record(eq(AuditAction.BRAND_REFETCHED), eq(this.actor), eq("BRAND"), eq(brand.getId()),
				any(), any());
		assertThat(urlBefore).startsWith("/api/config/brands/" + brand.getId() + "/logo?v=w");
	}

	@Test
	void sameLogoAndATypedNameChangeNothing() {
		Brand brand = brand("Marrakech Go Tours");
		when(this.finder.find(SITE)).thenReturn(found(OLD), found(OLD));
		this.service.logo(brand.getId());

		BrandService.RefetchResult result = this.service.refetch(this.actor, brand.getId());

		assertThat(result.logoUpdated()).isFalse();
		assertThat(result.nameUpdated()).isFalse();
		assertThat(result.brand().name()).isEqualTo("Marrakech Go Tours");
	}

	@Test
	void errorsChangeNothing() {
		Brand brand = brand("marrakechgo.com");
		when(this.finder.find(SITE))
			.thenThrow(new ApiException(HttpStatus.BAD_GATEWAY, "website_unreachable", "The website did not answer."));

		assertThatThrownBy(() -> this.service.refetch(this.actor, brand.getId())).isInstanceOfSatisfying(
				ApiException.class, (ex) -> assertThat(ex.getCode()).isEqualTo("website_unreachable"));
		verify(this.auditLog, never()).record(any(), any(), any(), any(), any(), any());
		assertThat(brand.getName()).isEqualTo("marrakechgo.com");
	}

	@Test
	void thePublicLogoIsForActiveBrandsOnly() {
		Brand brand = brand("Marrakech GO");
		when(this.brands.findByPublicId("brand_ab12cd34")).thenReturn(Optional.of(brand));
		when(this.finder.find(SITE)).thenReturn(found(OLD));
		assertThat(this.service.publicLogo("brand_ab12cd34").bytes()).isEqualTo(OLD);

		brand.setActive(false, mock(User.class), NOW);
		assertThatThrownBy(() -> this.service.publicLogo("brand_ab12cd34")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> assertThat(ex.getCode()).isEqualTo("logo_not_found"));
		assertThatThrownBy(() -> this.service.publicLogo("brand_nothere1")).isInstanceOfSatisfying(ApiException.class,
				(ex) -> assertThat(ex.getCode()).isEqualTo("logo_not_found"));
	}

	private static LogoFinder.FoundLogo found(byte[] bytes) {
		return new LogoFinder.FoundLogo("image/png", bytes, SITE + "/icon.png", "Marrakech GO");
	}

	private Brand brand(String name) {
		Brand brand = new Brand("brand_ab12cd34", name, SITE, true, null, NOW);
		when(this.brands.findById(brand.getId())).thenReturn(Optional.of(brand));
		return brand;
	}

}
