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
import ma.atlaswings.backoffice.configuration.logo.LogoPreviews;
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

	private final SecureRandom random = new SecureRandom();

	private final BrandRepository brands;

	private final BrandLogos logos;

	private final UserRepository users;

	private final ConfigUsage usage;

	private final AuditLog auditLog;

	private final LogoPreviews previews;

	private final Clock clock;

	public BrandService(BrandRepository brands, BrandLogos logos, UserRepository users, ConfigUsage usage,
			AuditLog auditLog, LogoPreviews previews, Clock clock) {
		this.previews = previews;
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
		String name = name(body);
		String website = Websites.normalize(body.websiteUrl());
		if (this.brands.existsByNameIgnoreCase(name)) {
			throw nameTaken();
		}
		if (this.brands.existsByWebsiteUrl(website)) {
			throw websiteTaken();
		}
		LogoFinder.FoundLogo fetched = fetchedLogo(actorId, body.logoPreviewToken());
		Brand brand = new Brand(newPublicId(), name, website, (body.active() == null) || body.active(), actor(actorId),
				now());
		this.brands.saveAndFlush(brand);
		this.auditLog.record(AuditAction.BRAND_CREATED, actorId, TARGET, brand.getId(), null, brand.values());
		if (fetched != null) {
			return response(brand, saveFetchedLogo(actorId, brand, fetched));
		}
		return response(brand, null);
	}

	/** The publicId never changes (CFG-09). active left out: unchanged. */
	@Transactional
	public BrandResponse update(UUID actorId, UUID id, BrandRequest body) {
		Brand brand = find(id);
		String name = name(body);
		String website = Websites.normalize(body.websiteUrl());
		if (this.brands.existsByNameIgnoreCaseAndIdNot(name, id)) {
			throw nameTaken();
		}
		if (this.brands.existsByWebsiteUrlAndIdNot(website, id)) {
			throw websiteTaken();
		}
		LogoFinder.FoundLogo fetched = fetchedLogo(actorId, body.logoPreviewToken());
		Map<String, Object> before = brand.values();
		brand.update(name, website, (body.active() != null) ? body.active() : brand.isActive(), actor(actorId), now());
		this.brands.flush();
		if (!before.equals(brand.values())) {
			this.auditLog.record(AuditAction.BRAND_UPDATED, actorId, TARGET, id, before, brand.values());
		}
		if (fetched != null) {
			return response(brand, saveFetchedLogo(actorId, brand, fetched));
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
	 * Fetches the best logo from a website, for a preview. The answer has a token: send it as
	 * logoPreviewToken when saving the brand.
	 * @throws ApiException 400 invalid_website / website_not_allowed, 404 logo_not_found
	 */
	public LogoPreview preview(UUID actorId, String websiteUrl, LogoFinder finder) {
		String website = Websites.normalize(websiteUrl);
		LogoFinder.FoundLogo logo = finder.find(website);
		String token = this.previews.put(actorId, logo);
		return new LogoPreview(token, logo.contentType(), logo.bytes().length,
				"data:" + logo.contentType() + ";base64," + Base64.getEncoder().encodeToString(logo.bytes()),
				logo.sourceUrl());
	}

	/** @throws ApiException 400 logo_token_invalid (unknown, used, expired or someone else's) */
	private LogoFinder.FoundLogo fetchedLogo(UUID actorId, String token) {
		if (token == null || token.isBlank()) {
			return null;
		}
		return this.previews.take(actorId, token.trim())
			.orElseThrow(() -> ApiException.badRequest("logo_token_invalid", "The logo preview has expired",
					List.of("logoPreviewToken: fetch the logo again")));
	}

	private Instant saveFetchedLogo(UUID actorId, Brand brand, LogoFinder.FoundLogo logo) {
		Instant now = now();
		this.logos.put(brand.getId(), logo.contentType(), logo.bytes(), now);
		brand.changed(actor(actorId), now);
		Map<String, Object> details = new java.util.LinkedHashMap<>();
		details.put("source", "website");
		details.put("url", logo.sourceUrl());
		details.put("contentType", logo.contentType());
		details.put("bytes", logo.bytes().length);
		this.auditLog.record(AuditAction.BRAND_LOGO_CHANGED, actorId, TARGET, brand.getId(), null, details);
		return now;
	}

	/**
	 * @param token send it as logoPreviewToken when saving the brand (works once, 15 minutes)
	 * @param dataUrl the image, to show the preview
	 * @param sourceUrl where it was found
	 */
	public record LogoPreview(String token, String contentType, int bytes, String dataUrl, String sourceUrl) {
	}

	/** @throws ApiException 404 logo_not_found */
	@Transactional(readOnly = true)
	public BrandLogos.Logo logo(UUID id) {
		find(id);
		return this.logos.find(id).orElseThrow(() -> ConfigRules.notFound("logo_not_found", "This brand has no logo"));
	}

	@Transactional(readOnly = true)
	public Brand find(UUID id) {
		return this.brands.findById(id).orElseThrow(() -> ConfigRules.notFound("brand_not_found", "Brand not found"));
	}

	private BrandResponse response(Brand brand) {
		return response(brand, this.logos.find(brand.getId()).map(BrandLogos.Logo::updatedAt).orElse(null));
	}

	private BrandResponse response(Brand brand, Instant logoVersion) {
		String logoUrl = (logoVersion != null)
				? "/api/config/brands/" + brand.getId() + "/logo?v=" + logoVersion.toEpochMilli() : null;
		return new BrandResponse(brand.getId(), brand.getPublicId(), brand.getName(), brand.getWebsiteUrl(), logoUrl,
				brand.isActive(), this.usage.requestCount(brand.getId()), brand.getCreatedAt(), brand.getUpdatedAt(),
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

	private static String name(BrandRequest body) {
		return ConfigRules.required(body.name(), "name", ConfigRules.NAME_MIN, ConfigRules.NAME_MAX);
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
