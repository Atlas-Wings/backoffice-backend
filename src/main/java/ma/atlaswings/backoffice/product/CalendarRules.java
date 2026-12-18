package ma.atlaswings.backoffice.product;

import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

import ma.atlaswings.backoffice.product.ProductCalendarService.PriceChange;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Module 5 rules (CAL-09..19) as they hit one product: "stop reservations" and "raise the
 * price" for all products, a category (and its sub-categories), a brand (bookings from that
 * brand's form), a product or one option of a product (batch 12). Price order (owner): the newest raise rule first (no stacking),
 * then the product day override on top. A brand stop blocks only that brand's form: a manual
 * booking is allowed with a warning.
 */
@Component
public class CalendarRules {

	private final JdbcTemplate jdbc;

	public CalendarRules(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * The rules for one option of a product from {@code from} to {@code to}.
	 * @param optionId the option (OPTION rules count only for it); null = no OPTION rule
	 * @param brandId the booking's brand (brand rules count only with a brand), or null
	 */
	public ForProduct forProduct(UUID productId, UUID optionId, UUID categoryId, UUID brandId, LocalDate from,
			LocalDate to) {
		List<UUID> categories = (categoryId != null) ? categoryAndAbove(categoryId) : List.of();
		List<Rule> rules = load(from, to).stream()
			.filter((rule) -> switch (rule.scope()) {
				case "ALL" -> true;
				case "PRODUCT" -> rule.scopeId().equals(productId);
				case "OPTION" -> rule.scopeId().equals(productId) && rule.optionId() != null
						&& rule.optionId().equals(optionId);
				case "CATEGORY" -> categories.contains(rule.scopeId());
				case "BRAND" -> rule.scopeId().equals(brandId);
				default -> false;
			})
			.toList();
		return new ForProduct(rules);
	}

	/** A stored price change: the value is signed (less than 0 = lower). */
	static PriceChange priceChange(String type, java.math.BigDecimal value) {
		return new PriceChange((value.signum() < 0) ? "lower" : "raise", type, value.abs());
	}

	/** Every rule that touches the dates, newest first. */
	public List<Rule> load(LocalDate from, LocalDate to) {
		return this.jdbc.query("""
				SELECT id, kind, scope, scope_id, option_id, date_from, date_to, price_change_type, price_change_value,
				       created_at
				FROM calendar_rules WHERE date_from <= ? AND date_to >= ? ORDER BY created_at DESC, id DESC""",
				(rs, n) -> new Rule(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("scope"),
						rs.getObject("scope_id", UUID.class), rs.getObject("option_id", UUID.class),
						rs.getDate("date_from").toLocalDate(),
						rs.getDate("date_to").toLocalDate(),
						"RAISE".equals(rs.getString("kind"))
								? priceChange(rs.getString("price_change_type"), rs.getBigDecimal("price_change_value"))
								: null,
						rs.getTimestamp("created_at").toInstant()),
				Date.valueOf(to), Date.valueOf(from));
	}

	/** This category and every category above it. */
	public List<UUID> categoryAndAbove(UUID categoryId) {
		return this.jdbc.queryForList("""
				WITH RECURSIVE up AS (SELECT id, parent_id, 0 AS depth FROM categories WHERE id = ?
				  UNION ALL SELECT c.id, c.parent_id, up.depth + 1 FROM categories c JOIN up ON c.id = up.parent_id
				  WHERE up.depth < 20)
				SELECT id FROM up""", UUID.class, categoryId);
	}

	/**
	 * One rule.
	 * @param optionId OPTION only (scopeId is then the product)
	 * @param priceChange RAISE only
	 */
	public record Rule(UUID id, String kind, String scope, UUID scopeId, UUID optionId, LocalDate from, LocalDate to,
			PriceChange priceChange, Instant createdAt) {

		public boolean covers(LocalDate date) {
			return !date.isBefore(this.from) && !date.isAfter(this.to);
		}

	}

	/** The rules that hit one product (newest first). */
	public static final class ForProduct {

		private final List<Rule> rules;

		ForProduct(List<Rule> rules) {
			this.rules = rules;
		}

		/** Stopped for everybody (ALL, category or product stop). */
		public boolean stopped(LocalDate date) {
			return any(date, (rule) -> "STOP".equals(rule.kind()) && !"BRAND".equals(rule.scope()));
		}

		/** Stopped for the brand's form only (a manual booking gets a warning). */
		public boolean brandStopped(LocalDate date) {
			return any(date, (rule) -> "STOP".equals(rule.kind()) && "BRAND".equals(rule.scope()));
		}

		/** The newest raise that hits the day, or null. */
		public PriceChange raise(LocalDate date) {
			return this.rules.stream()
				.filter((rule) -> "RAISE".equals(rule.kind()) && rule.covers(date))
				.findFirst()
				.map(Rule::priceChange)
				.orElse(null);
		}

		private boolean any(LocalDate date, Predicate<Rule> test) {
			return this.rules.stream().anyMatch((rule) -> rule.covers(date) && test.test(rule));
		}

	}

}
