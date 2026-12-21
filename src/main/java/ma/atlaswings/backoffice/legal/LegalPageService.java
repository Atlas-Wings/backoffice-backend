package ma.atlaswings.backoffice.legal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import ma.atlaswings.backoffice.product.Slugs;
import ma.atlaswings.backoffice.user.UserResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Legal pages (design/legal-pages): any number of pages, each for All brands (no brand) or one
 * brand. Save = live; a turned-off page is hidden from the websites. The body is Tiptap JSON,
 * cleaned by {@link LegalContent}; the HTML is made here.
 */
@Service
public class LegalPageService {

	static final String TARGET = "LEGAL_PAGE";

	static final int TITLE_MAX = 120;

	static final int SLUG_MAX = 80;

	private static final Pattern SLUG = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");

	private static final UUID NO_ID = new UUID(0, 0);

	/** The page types (V56), in the order the back office lists them. */
	public static final List<String> KINDS = List.of("TERMS", "PRIVACY", "CANCELLATION", "REFUND", "COOKIES",
			"LEGAL_NOTICE", "OTHER");

	private static final String SELECT = """
			SELECT l.id, l.title, l.slug, l.kind, l.brand_id, l.active, l.content, l.html, l.updated_at, l.updated_by,
			       b.public_id AS brand_public_id, b.name AS brand_name, u.display_name AS updated_by_name
			FROM legal_pages l
			LEFT JOIN brands b ON b.id = l.brand_id
			LEFT JOIN users u ON u.id = l.updated_by""";

	private final JdbcTemplate jdbc;

	private final AuditLog auditLog;

	private final JsonMapper json;

	private final Clock clock;

	public LegalPageService(JdbcTemplate jdbc, AuditLog auditLog, JsonMapper json, Clock clock) {
		this.jdbc = jdbc;
		this.auditLog = auditLog;
		this.json = json;
		this.clock = clock;
	}

	// ---------------------------------------------------------------- back office

	/** Every page, A to Z by title (All-brands first on a tie). */
	@Transactional(readOnly = true)
	public List<Row> list() {
		return this.jdbc.query(SELECT + " ORDER BY lower(l.title), l.brand_id NULLS FIRST, l.id",
				(rs, n) -> {
					Page page = page(rs, false);
					return new Row(page.id(), page.title(), page.slug(), page.kind(), page.brand(), page.active(),
							page.updatedAt(), page.updatedBy());
				});
	}

	/** @throws ApiException 404 legal_page_not_found */
	@Transactional(readOnly = true)
	public Page get(UUID id) {
		return this.jdbc.query(SELECT + " WHERE l.id = ?", (rs, n) -> page(rs, true), id)
			.stream()
			.findFirst()
			.orElseThrow(LegalPageService::notFound);
	}

	/** @throws ApiException 400 invalid_legal_page, 409 legal_slug_taken */
	@Transactional
	public Page create(UUID actorId, JsonNode body) {
		Values v = check(body, null);
		UUID id = UUID.randomUUID();
		if (v.slug == null) {
			v.slug = freeSlug(v.title, v.brandId, null);
		}
		Timestamp now = Timestamp.from(this.clock.instant());
		try {
			this.jdbc.update("""
					INSERT INTO legal_pages (id, title, slug, kind, brand_id, active, content, html, created_at, created_by,
					       updated_at, updated_by)
					VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?)""", id, v.title, v.slug, v.kind, v.brandId, v.active,
					v.content.toString(), v.html, now, actorId, now, actorId);
		}
		catch (DuplicateKeyException ex) {
			throw slugTaken();
		}
		Page created = get(id);
		this.auditLog.record(AuditAction.LEGAL_PAGE_CREATED, actorId, TARGET, id, null, view(created));
		return created;
	}

	/**
	 * The full page. Left out: slug, kind, brandId and active stay as they are; title and content are
	 * required.
	 * @throws ApiException 400 invalid_legal_page, 404, 409 legal_slug_taken
	 */
	@Transactional
	public Page update(UUID actorId, UUID id, JsonNode body) {
		Page before = lock(id);
		Values v = check(body, before);
		boolean contentChanged = !v.html.equals(before.html()) || !v.content.equals(before.content());
		if (v.title.equals(before.title()) && v.slug.equals(before.slug()) && v.kind.equals(before.kind())
				&& java.util.Objects.equals(v.brandId, brandUuid(before)) && v.active == before.active()
				&& !contentChanged) {
			return before;
		}
		try {
			this.jdbc.update("""
					UPDATE legal_pages SET title = ?, slug = ?, kind = ?, brand_id = ?, active = ?, content = ?::jsonb,
					       html = ?, updated_at = ?, updated_by = ?
					WHERE id = ?""", v.title, v.slug, v.kind, v.brandId, v.active, v.content.toString(), v.html,
					Timestamp.from(this.clock.instant()), actorId, id);
		}
		catch (DuplicateKeyException ex) {
			throw slugTaken();
		}
		Page after = get(id);
		Map<String, Object> oldValue = view(before);
		Map<String, Object> newValue = view(after);
		oldValue.keySet().removeIf((key) -> java.util.Objects.equals(oldValue.get(key), newValue.get(key)));
		newValue.keySet().removeIf((key) -> !oldValue.containsKey(key));
		if (contentChanged) {
			newValue.put("contentChanged", true);
		}
		this.auditLog.record(AuditAction.LEGAL_PAGE_UPDATED, actorId, TARGET, id, oldValue, newValue);
		return after;
	}

	/**
	 * The list switch: {"active": true|false} and nothing else. No change = no log entry.
	 * @throws ApiException 400 invalid_legal_page, 404 legal_page_not_found
	 */
	@Transactional
	public Page setActive(UUID actorId, UUID id, JsonNode body) {
		JsonNode active = (body != null && body.isObject()) ? body.get("active") : null;
		if (active == null || !active.isBoolean() || body.size() != 1) {
			throw invalid(List.of("active: true or false (and nothing else)"));
		}
		Page before = lock(id);
		if (before.active() == active.booleanValue()) {
			return before;
		}
		this.jdbc.update("UPDATE legal_pages SET active = ?, updated_at = ?, updated_by = ? WHERE id = ?",
				active.booleanValue(), Timestamp.from(this.clock.instant()), actorId, id);
		this.auditLog.record(active.booleanValue() ? AuditAction.LEGAL_PAGE_ACTIVATED
				: AuditAction.LEGAL_PAGE_DEACTIVATED, actorId, TARGET, id,
				Map.of("title", before.title(), "active", before.active()),
				Map.of("title", before.title(), "active", active.booleanValue()));
		return get(id);
	}

	/** @throws ApiException 404 legal_page_not_found */
	@Transactional
	public void delete(UUID actorId, UUID id) {
		Page before = lock(id);
		this.jdbc.update("DELETE FROM legal_pages WHERE id = ?", id);
		this.auditLog.record(AuditAction.LEGAL_PAGE_DELETED, actorId, TARGET, id, view(before), null);
	}

	/**
	 * Is this slug free for this brand (or All brands)?
	 * @param slug any text: it is cleaned first
	 * @param brand the brand id or publicId; empty = All brands
	 * @param exceptId the page being edited
	 */
	@Transactional(readOnly = true)
	public SlugCheck slugAvailable(String slug, String brand, UUID exceptId) {
		String normalized = Slugs.normalize(slug);
		if (!validSlug(normalized)) {
			return new SlugCheck(false, normalized.isEmpty() ? null : normalized, "invalid");
		}
		UUID brandId = null;
		if (brand != null && !brand.isBlank()) {
			brandId = brandId(brand.strip());
			if (brandId == null) {
				throw invalid(List.of("brandId: unknown brand"));
			}
		}
		return slugTaken(normalized, brandId, exceptId) ? new SlugCheck(false, normalized, "taken")
				: new SlugCheck(true, normalized, null);
	}

	// ---------------------------------------------------------------- public

	/**
	 * The page a website shows: the brand's own active page, else the active All-brands page.
	 * An unknown or turned-off brand gets the All-brands page.
	 * @throws ApiException 404 not_found
	 */
	@Transactional(readOnly = true)
	public PublicPage publicPage(String slug, String brandPublicId) {
		UUID brandId = publicBrand(brandPublicId);
		return this.jdbc.query("""
				SELECT title, slug, kind, html, content, updated_at FROM legal_pages
				WHERE slug = ? AND active AND (brand_id IS NULL OR brand_id = ?)
				ORDER BY brand_id NULLS LAST LIMIT 1""",
				(rs, n) -> new PublicPage(rs.getString("title"), rs.getString("slug"), rs.getString("kind"),
						rs.getString("html"),
						this.json.readTree(rs.getString("content")), rs.getTimestamp("updated_at").toInstant()),
				(slug != null) ? slug : "", (brandId != null) ? brandId : NO_ID)
			.stream()
			.findFirst()
			.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_found", "Page not found"));
	}

	/** The pages a brand sees (one per slug: its own wins), A to Z by title. */
	@Transactional(readOnly = true)
	public List<PublicRow> publicList(String brandPublicId) {
		UUID brandId = publicBrand(brandPublicId);
		return this.jdbc.query("""
				SELECT title, slug, kind, updated_at FROM (
				  SELECT DISTINCT ON (slug) title, slug, kind, updated_at FROM legal_pages
				  WHERE active AND (brand_id IS NULL OR brand_id = ?)
				  ORDER BY slug, brand_id NULLS LAST) seen
				ORDER BY lower(title), slug""",
				(rs, n) -> new PublicRow(rs.getString("title"), rs.getString("slug"), rs.getString("kind"),
						rs.getTimestamp("updated_at").toInstant()),
				(brandId != null) ? brandId : NO_ID);
	}

	/** The active brand with this publicId, or null. */
	private UUID publicBrand(String publicId) {
		if (publicId == null || publicId.isBlank()) {
			return null;
		}
		return this.jdbc.query("SELECT id FROM brands WHERE public_id = ? AND active", (rs, n) -> rs.getObject("id",
				UUID.class), publicId.strip()).stream().findFirst().orElse(null);
	}

	// ---------------------------------------------------------------- rules

	private Values check(JsonNode body, Page before) {
		List<String> reasons = new ArrayList<>();
		if (body == null || !body.isObject()) {
			throw invalid(List.of("body: a JSON object"));
		}
		Values v = new Values();
		String title = string(body.get("title"));
		title = (title != null) ? title.strip().replaceAll("\\s+", " ") : "";
		if (title.isEmpty() || title.length() > TITLE_MAX) {
			reasons.add("title: 1 to " + TITLE_MAX + " characters");
		}
		v.title = title;

		JsonNode slug = body.get("slug");
		if (slug == null || slug.isNull()) {
			v.slug = (before != null) ? before.slug() : null;
		}
		else {
			String given = string(slug);
			String normalized = (given != null) ? given.strip() : "";
			if (!validSlug(normalized)) {
				reasons.add("slug: a-z, 0-9 and single hyphens, 1 to " + SLUG_MAX + " characters");
			}
			v.slug = normalized;
		}

		if (!body.has("brandId")) {
			v.brandId = (before != null) ? brandUuid(before) : null;
		}
		else {
			String brand = string(body.get("brandId"));
			if (brand == null || brand.isBlank()) {
				v.brandId = null;
			}
			else {
				v.brandId = brandId(brand.strip());
				if (v.brandId == null) {
					reasons.add("brandId: unknown brand");
				}
				else if (before == null || !v.brandId.equals(brandUuid(before))) {
					Boolean active = this.jdbc.queryForObject("SELECT active FROM brands WHERE id = ?", Boolean.class,
							v.brandId);
					if (!Boolean.TRUE.equals(active)) {
						reasons.add("brandId: this brand is turned off");
					}
				}
			}
		}

		// The type (V56): required on create; left out on an edit = unchanged.
		JsonNode kind = body.get("kind");
		if (kind == null || kind.isNull()) {
			if (before != null) {
				v.kind = before.kind();
			}
			else {
				reasons.add("kind: required");
			}
		}
		else {
			String given = string(kind);
			String upper = (given != null) ? given.strip().toUpperCase(java.util.Locale.ROOT) : null;
			if (upper == null || !KINDS.contains(upper)) {
				reasons.add("kind: unknown");
			}
			else {
				v.kind = upper;
			}
		}

		JsonNode active = body.get("active");
		if (active == null || active.isNull()) {
			v.active = (before == null) || before.active();
		}
		else if (!active.isBoolean()) {
			reasons.add("active: true or false");
		}
		else {
			v.active = active.booleanValue();
		}

		JsonNode content = body.get("content");
		if (content == null || content.isNull()) {
			reasons.add("content: required");
		}
		else if (LegalContent.bytes(content) > LegalContent.MAX_BYTES) {
			reasons.add("content: 500 KB at most");
		}
		else {
			try {
				v.content = LegalContent.clean(content);
				v.html = LegalContent.html(v.content);
			}
			catch (IllegalArgumentException ex) {
				reasons.add(ex.getMessage());
			}
		}
		if (!reasons.isEmpty()) {
			throw invalid(reasons);
		}
		return v;
	}

	static boolean validSlug(String slug) {
		return slug != null && !slug.isEmpty() && slug.length() <= SLUG_MAX && SLUG.matcher(slug).matches();
	}

	/** The title cleaned, then -2, -3... when taken for this brand. */
	private String freeSlug(String title, UUID brandId, UUID exceptId) {
		String base = Slugs.normalize(title);
		if (base.isEmpty()) {
			base = "page";
		}
		base = cut(base, SLUG_MAX);
		if (!slugTaken(base, brandId, exceptId)) {
			return base;
		}
		for (int n = 2;; n++) {
			String suffix = "-" + n;
			String candidate = cut(base, SLUG_MAX - suffix.length()) + suffix;
			if (!slugTaken(candidate, brandId, exceptId)) {
				return candidate;
			}
		}
	}

	private static String cut(String slug, int max) {
		return ((slug.length() > max) ? slug.substring(0, max) : slug).replaceAll("-+$", "");
	}

	private boolean slugTaken(String slug, UUID brandId, UUID exceptId) {
		Integer count = this.jdbc.queryForObject("""
				SELECT count(*) FROM legal_pages WHERE slug = ? AND brand_id IS NOT DISTINCT FROM ? AND id <> ?""",
				Integer.class, slug, brandId, (exceptId != null) ? exceptId : NO_ID);
		return count != null && count > 0;
	}

	/** A brand by its id (UUID) or its publicId; null when unknown. */
	private UUID brandId(String value) {
		UUID id = null;
		try {
			id = UUID.fromString(value);
		}
		catch (IllegalArgumentException ex) {
			// a publicId
		}
		List<UUID> found = (id != null)
				? this.jdbc.query("SELECT id FROM brands WHERE id = ?", (rs, n) -> rs.getObject("id", UUID.class), id)
				: this.jdbc.query("SELECT id FROM brands WHERE public_id = ?", (rs, n) -> rs.getObject("id", UUID.class),
						value);
		return found.isEmpty() ? null : found.get(0);
	}

	private static UUID brandUuid(Page page) {
		return (page.brand() != null) ? page.brand().id() : null;
	}

	private Page lock(UUID id) {
		List<UUID> found = this.jdbc.query("SELECT id FROM legal_pages WHERE id = ? FOR UPDATE",
				(rs, n) -> rs.getObject("id", UUID.class), id);
		if (found.isEmpty()) {
			throw notFound();
		}
		return get(id);
	}

	/** What the action log keeps (no body: it can be 500 KB). */
	private static Map<String, Object> view(Page page) {
		Map<String, Object> view = new LinkedHashMap<>();
		view.put("title", page.title());
		view.put("slug", page.slug());
		view.put("kind", page.kind());
		view.put("brand", (page.brand() != null) ? page.brand().name() : "All brands");
		view.put("active", page.active());
		return view;
	}

	private Page page(ResultSet rs, boolean withBody) throws SQLException {
		UUID brandId = rs.getObject("brand_id", UUID.class);
		UUID by = rs.getObject("updated_by", UUID.class);
		return new Page(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("slug"),
				rs.getString("kind"), (brandId != null) ? new BrandRef(brandId, rs.getString("brand_public_id"), rs.getString("brand_name"))
						: null,
				rs.getBoolean("active"), withBody ? this.json.readTree(rs.getString("content")) : null,
				withBody ? rs.getString("html") : null, rs.getTimestamp("updated_at").toInstant(),
				(by != null) ? new UserResponse.Inviter(by, rs.getString("updated_by_name")) : null);
	}

	private static String string(JsonNode value) {
		return (value != null && value.isString()) ? value.asString() : null;
	}

	static ApiException invalid(List<String> reasons) {
		return ApiException.badRequest("invalid_legal_page", "The legal page is not valid", reasons);
	}

	static ApiException notFound() {
		return new ApiException(HttpStatus.NOT_FOUND, "legal_page_not_found", "Legal page not found");
	}

	static ApiException slugTaken() {
		return new ApiException(HttpStatus.CONFLICT, "legal_slug_taken",
				"This URL is already used by another page for the same brand");
	}

	private static final class Values {

		String title;

		String slug;

		String kind;

		UUID brandId;

		boolean active = true;

		JsonNode content;

		String html;

	}

	/** @param id the brand id; @param publicId the id the websites use */
	public record BrandRef(UUID id, String publicId, String name) {
	}

	/**
	 * A legal page.
	 * @param kind TERMS, PRIVACY, CANCELLATION, REFUND, COOKIES, LEGAL_NOTICE or OTHER
	 * @param brand null = All brands
	 * @param content the cleaned Tiptap JSON
	 * @param html made by the server from content (read-only)
	 */
	public record Page(UUID id, String title, String slug, String kind, BrandRef brand, boolean active, JsonNode content,
			String html, Instant updatedAt, UserResponse.Inviter updatedBy) {
	}

	/** One row of the list. */
	public record Row(UUID id, String title, String slug, String kind, BrandRef brand, boolean active, Instant updatedAt,
			UserResponse.Inviter updatedBy) {
	}

	/** @param reason invalid or taken (null when available) */
	public record SlugCheck(boolean available, String normalized, String reason) {
	}

	public record PublicPage(String title, String slug, String kind, String html, JsonNode content, Instant updatedAt) {
	}

	public record PublicRow(String title, String slug, String kind, Instant updatedAt) {
	}

}
