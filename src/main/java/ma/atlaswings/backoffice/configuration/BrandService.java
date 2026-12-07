package ma.atlaswings.backoffice.configuration;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.configuration.logo.LogoFinder;
import ma.atlaswings.backoffice.configuration.logo.LiveLogos;
import ma.atlaswings.backoffice.user.User;
import ma.atlaswings.backoffice.user.UserRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Brands (CFG-08..12). Every change goes to the action log (CFG-02). */
@Service
public class BrandService {

	static final String TARGET = "BRAND";

	static final String PUBLIC_ID_PREFIX = "brand_";

	private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";

	private static final int PUBLIC_ID_LENGTH = 8;

	static final String LOGO_UPLOAD = "upload";

	static final String LOGO_WEBSITE = "website";

	private final SecureRandom random = new SecureRandom();

	private final BrandRepository brands;

	private final BrandLogos logos;

	private final UserRepository users;

	private final ConfigUsage usage;

	private final AuditLog auditLog;

	private final LiveLogos live;

	private final LogoFinder finder;

	private final Clock clock;

	public BrandService(BrandRepository brands, BrandLogos logos, UserRepository users, ConfigUsage usage,
			AuditLog auditLog, LiveLogos live, LogoFinder finder, Clock clock) {
		this.finder = finder;
		this.live = live;
		this.brands = brands;
		this.logos = logos;
		this.users = users;
		this.usage = usage;
		this.auditLog = auditLog;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public List<BrandResponse> list() {
		Map<UUID, Instant> logoVersions = this.logos.versions();
		return this.brands.findAllOrdered()
			.stream()
			.map((brand) -> response(brand, logoVersions.get(brand.getId())))
			.toList();
	}

	@Transactional(readOnly = true)
	public BrandResponse get(UUID id) {
		return response(find(id));
	}

	/** @throws ApiException 400 validation_error / invalid_website, 409 brand_name_taken / website_taken */
	@Transactional
	public BrandResponse create(UUID actorId, BrandRequest body) {
		String website = Websites.normalize(body.websiteUrl());
		if (this.brands.existsByWebsiteUrl(website)) {
			throw websiteTaken();
		}
		String name = optionalName(body);
		if (name == null) {
			name = detectedName(website);
		}
		if (this.brands.existsByNameIgnoreCase(name)) {
			throw nameTaken();
		}
		Brand brand = new Brand(newPublicId(), name, website, (body.active() == null) || body.active(), actor(actorId),
				now());
		this.brands.saveAndFlush(brand);
		this.auditLog.record(AuditAction.BRAND_CREATED, actorId, TARGET, brand.getId(), null, brand.values());
		return response(brand, null);
	}

	/** The publicId never changes (CFG-09). active left out: unchanged. */
	@Transactional
	public BrandResponse update(UUID actorId, UUID id, BrandRequest body) {
		Brand brand = find(id);
		String given = optionalName(body);
		String name = (given != null) ? given : brand.getName();
		String website = Websites.normalize(body.websiteUrl());
		if (this.brands.existsByNameIgnoreCaseAndIdNot(name, id)) {
			throw nameTaken();
		}
		if (this.brands.existsByWebsiteUrlAndIdNot(website, id)) {
			throw websiteTaken();
		}
		boolean newWebsite = !website.equals(brand.getWebsiteUrl());
		Map<String, Object> before = brand.values();
		brand.update(name, website, (body.active() != null) ? body.active() : brand.isActive(), actor(actorId), now());
		this.brands.flush();
		if (!before.equals(brand.values())) {
			this.auditLog.record(AuditAction.BRAND_UPDATED, actorId, TARGET, id, before, brand.values());
		}
		if (newWebsite) {
			this.live.forget(id);
		}
		return response(brand);
	}

	@Transactional
	public BrandResponse setActive(UUID actorId, UUID id, boolean active) {
		Brand brand = find(id);
		if (brand.isActive() != active) {
			brand.setActive(active, actor(actorId), now());
			this.auditLog.record(active ? AuditAction.BRAND_ACTIVATED : AuditAction.BRAND_DEACTIVATED, actorId, TARGET,
					id, Map.of("active", !active), Map.of("active", active));
		}
		return response(brand);
	}

	/** @throws ApiException 413 file_too_large, 400 invalid_logo */
	@Transactional
	public BrandResponse setLogo(UUID actorId, UUID id, byte[] bytes) {
		Brand brand = find(id);
		String contentType = LogoFiles.check(bytes);
		Instant now = now();
		this.logos.put(id, contentType, bytes, now);
		brand.changed(actor(actorId), now);
		this.auditLog.record(AuditAction.BRAND_LOGO_CHANGED, actorId, TARGET, id, null,
				Map.of("contentType", contentType, "bytes", bytes.length));
		return response(brand, now);
	}

	@Transactional
	public BrandResponse removeLogo(UUID actorId, UUID id) {
		Brand brand = find(id);
		if (this.logos.delete(id)) {
			brand.changed(actor(actorId), now());
			this.auditLog.record(AuditAction.BRAND_LOGO_REMOVED, actorId, TARGET, id, null, null);
		}
		return response(brand, null);
	}

	/**
	 * Booking requests per brand and quarter for one year (zeros until Module 4: see
	 * {@link ConfigUsage#requestsPerQuarter}).
	 * @param year left out: this year (Africa/Casablanca)
	 * @throws ApiException 400 invalid_range (year not between 2000 and 2100)
	 */
	@Transactional(readOnly = true)
	public BrandStatsResponse quarters(Integer year) {
		int chosen = (year != null) ? year
				: java.time.LocalDate.ofInstant(now(), ma.atlaswings.backoffice.audit.SignInActivity.ZONE).getYear();
		if (chosen < 2000 || chosen > 2100) {
			throw ApiException.badRequest("invalid_range", "The year is not valid", List.of("year: 2000 to 2100"));
		}
		List<BrandStatsResponse.BrandLine> lines = new java.util.ArrayList<>();
		for (Brand brand : this.brands.findAllOrdered()) {
			long[] counts = this.usage.requestsPerQuarter(brand.getId(), chosen);
			List<BrandStatsResponse.Point> series = new java.util.ArrayList<>();
			long total = 0;
			for (int quarter = 1; quarter <= 4; quarter++) {
				long value = (counts != null && counts.length >= quarter) ? counts[quarter - 1] : 0;
				series.add(new BrandStatsResponse.Point(java.time.LocalDate.of(chosen, (quarter - 1) * 3 + 1, 1),
						quarter, value));
				total += value;
			}
			lines.add(new BrandStatsResponse.BrandLine(brand.getId(), brand.getPublicId(), brand.getName(),
					brand.isActive(), total, series));
		}
		return new BrandStatsResponse(chosen, java.time.LocalDate.of(chosen, 1, 1),
				java.time.LocalDate.of(chosen, 12, 31), "quarter", lines);
	}

	/**
	 * Fetches the best logo from a website, to show it in the brand sheet. Nothing is kept: the
	 * saved brand fetches its logo live.
	 * @throws ApiException 400 invalid_website / website_not_allowed, 404 logo_not_found, 502
	 * website_unreachable
	 */
	public LogoPreview preview(String websiteUrl) {
		LogoFinder.FoundLogo logo = this.finder.find(Websites.normalize(websiteUrl));
		return new LogoPreview(logo.contentType(), logo.bytes().length,
				"data:" + logo.contentType() + ";base64," + Base64.getEncoder().encodeToString(logo.bytes()),
				logo.sourceUrl(), logo.siteName());
	}

	/**
	 * "Fetch again" (owner decision: a simple action). Forgets the cached live logo and reads the
	 * brand's website again now (the logo is not stored; see {@link LiveLogos}). The name is
	 * filled only when it is empty (or still the bare domain, which is what an empty name
	 * became). Logged as BRAND_REFETCHED.
	 * @throws ApiException 404 brand_not_found / logo_not_found, 502 website_unreachable, 400
	 * website_not_allowed
	 */
	@Transactional
	public RefetchResult refetch(UUID actorId, UUID id) {
		Brand brand = find(id);
		LiveLogos.Refreshed refreshed = this.live.refresh(id, brand.getWebsiteUrl());
		LogoFinder.FoundLogo logo = refreshed.after();
		boolean logoUpdated = refreshed.before() == null
				|| !java.util.Arrays.equals(refreshed.before().bytes(), logo.bytes());
		boolean nameUpdated = false;
		String domain = brand.getWebsiteUrl().substring("https://".length()).replaceFirst("^www\\.", "");
		String detected = logo.siteName();
		if ((brand.getName().isBlank() || brand.getName().equalsIgnoreCase(domain)) && detected != null
				&& !detected.equalsIgnoreCase(brand.getName())
				&& !this.brands.existsByNameIgnoreCaseAndIdNot(detected, id)) {
			Map<String, Object> before = brand.values();
			brand.update(detected, brand.getWebsiteUrl(), brand.isActive(), actor(actorId), now());
			this.brands.flush();
			this.auditLog.record(AuditAction.BRAND_UPDATED, actorId, TARGET, id, before, brand.values());
			nameUpdated = true;
		}
		Map<String, Object> details = new java.util.LinkedHashMap<>();
		details.put("url", logo.sourceUrl());
		details.put("logoUpdated", logoUpdated);
		details.put("nameUpdated", nameUpdated);
		this.auditLog.record(AuditAction.BRAND_REFETCHED, actorId, TARGET, id, null, details);
		return new RefetchResult(response(brand), logoUpdated, nameUpdated, logo.sourceUrl());
	}

	/**
	 * @param brand the brand after the fetch
	 * @param logoUpdated true when the logo is new or different from the one shown before
	 * @param nameUpdated true when the empty (or bare-domain) name was filled
	 * @param sourceUrl where the logo was found
	 */
	public record RefetchResult(BrandResponse brand, boolean logoUpdated, boolean nameUpdated, String sourceUrl) {
	}

	/**
	 * @param dataUrl the image, to show the preview
	 * @param sourceUrl where it was found
	 * @param detectedName the site's name (og:site_name, the cleaned title, or the domain), to
	 * pre-fill the name
	 */
	public record LogoPreview(String contentType, int bytes, String dataUrl, String sourceUrl,
			String detectedName) {
	}

	/**
	 * The logo to show: the uploaded one when there is one, else the one fetched live from the
	 * website (in-memory cache; nothing stored). Not in a transaction: the fetch can take seconds.
	 * @throws ApiException 404 brand_not_found / logo_not_found
	 */
	public ShownLogo logo(UUID id) {
		return logo(find(id));
	}

	/**
	 * The public logo for the booking form: active brands only. An unknown or inactive brand is
	 * 404 logo_not_found too (the form shows initials).
	 */
	public ShownLogo publicLogo(String publicId) {
		Brand brand = this.brands.findByPublicId((publicId != null) ? publicId : "")
			.filter(Brand::isActive)
			.orElseThrow(BrandService::noLogo);
		return logo(brand);
	}

	private ShownLogo logo(Brand brand) {
		java.util.Optional<BrandLogos.Logo> uploaded = this.logos.find(brand.getId());
		if (uploaded.isPresent()) {
			return new ShownLogo(uploaded.get().contentType(), uploaded.get().bytes(), LOGO_UPLOAD);
		}
		return this.live.get(brand.getId(), brand.getWebsiteUrl())
			.map((logo) -> new ShownLogo(logo.contentType(), logo.bytes(), LOGO_WEBSITE))
			.orElseThrow(BrandService::noLogo);
	}

	private static ApiException noLogo() {
		return ConfigRules.notFound("logo_not_found", "This brand has no logo");
	}

	/** @param source "upload" or "website" */
	public record ShownLogo(String contentType, byte[] bytes, String source) {
	}

	@Transactional(readOnly = true)
	public Brand find(UUID id) {
		return this.brands.findById(id).orElseThrow(() -> ConfigRules.notFound("brand_not_found", "Brand not found"));
	}

	private BrandResponse response(Brand brand) {
		return response(brand, this.logos.find(brand.getId()).map(BrandLogos.Logo::updatedAt).orElse(null));
	}

	/** @param uploadVersion when the uploaded logo changed, or null when there is none */
	private BrandResponse response(Brand brand, Instant uploadVersion) {
		String logoUrl = "/api/config/brands/" + brand.getId() + "/logo?v="
				+ ((uploadVersion != null) ? "u" + uploadVersion.toEpochMilli() : "w" + this.live.version(brand.getId()));
		return new BrandResponse(brand.getId(), brand.getPublicId(), brand.getName(), brand.getWebsiteUrl(), logoUrl,
				(uploadVersion != null) ? LOGO_UPLOAD : LOGO_WEBSITE, brand.isActive(), this.usage.requestCount(brand.getId()), brand.getCreatedAt(), brand.getUpdatedAt(),
				ConfigRules.person(brand.getUpdatedBy()));
	}

	/** "brand_" + 8 random letters/digits, unique. */
	private String newPublicId() {
		while (true) {
			StringBuilder id = new StringBuilder(PUBLIC_ID_PREFIX);
			for (int i = 0; i < PUBLIC_ID_LENGTH; i++) {
				id.append(ALPHABET.charAt(this.random.nextInt(ALPHABET.length())));
			}
			if (!this.brands.existsByPublicId(id.toString())) {
				return id.toString();
			}
		}
	}

	private User actor(UUID actorId) {
		return this.users.findById(actorId).orElseThrow(ApiException::unauthorized);
	}

	/** The name typed in, or null when it was left empty. */
	private static String optionalName(BrandRequest body) {
		if (body.name() == null || body.name().isBlank()) {
			return null;
		}
		return ConfigRules.required(body.name(), "name", ConfigRules.NAME_MIN, ConfigRules.NAME_MAX);
	}

	/**
	 * No name typed: read from the website now (og:site_name, the title, else the domain). A
	 * detected name already used by another brand falls back to the domain.
	 */
	private String detectedName(String website) {
		String name = this.finder.detectName(website);
		if (name == null || name.isBlank() || this.brands.existsByNameIgnoreCase(name)) {
			name = website.substring("https://".length()).replaceFirst("^www\\.", "");
		}
		return (name.length() > ConfigRules.NAME_MAX) ? name.substring(0, ConfigRules.NAME_MAX) : name;
	}

	private static ApiException nameTaken() {
		return ConfigRules.conflict("brand_name_taken", "A brand with this name already exists");
	}

	private static ApiException websiteTaken() {
		return ConfigRules.conflict("website_taken", "Another brand already has this website");
	}

	private Instant now() {
		return this.clock.instant();
	}

}
