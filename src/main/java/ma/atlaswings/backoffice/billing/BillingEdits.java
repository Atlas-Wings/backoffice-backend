package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.billing.BillingData.Client;
import ma.atlaswings.backoffice.billing.BillingData.Data;
import ma.atlaswings.backoffice.billing.BillingData.Exchange;
import ma.atlaswings.backoffice.billing.BillingData.Line;
import ma.atlaswings.backoffice.billing.BillingData.Tax;
import ma.atlaswings.backoffice.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Editing a billing document after issue (design/billing-edit/contract.md). The original {@code billing_documents}
 * row never changes; the current version lives in {@code billing_document_current}, each change in
 * {@code billing_document_changes} (append-only) and the action log. A number is unique per series (type).
 */
@Service
public class BillingEdits {

	public static final String TARGET = "BILLING_DOCUMENT";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Pattern NUMBER = Pattern.compile("[A-Za-z0-9./-]{1,20}");

	private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	static final BigDecimal QUANTITY_MAX = new BigDecimal("9999");

	static final BigDecimal PRICE_MAX = new BigDecimal("1000000");

	static final BigDecimal RATE_MAX = new BigDecimal("100000");

	static final int LINES_MAX = 50;

	private final JdbcTemplate jdbc;

	private final BillingIssuers issuers;

	private final ExchangeRates rates;

	private final AuditLog auditLog;

	private final Clock clock;

	private final ZoneId zone;

	public BillingEdits(JdbcTemplate jdbc, BillingIssuers issuers, ExchangeRates rates, AuditLog auditLog, Clock clock,
			@Value("${app.time-zone}") String timeZone) {
		this.jdbc = jdbc;
		this.issuers = issuers;
		this.rates = rates;
		this.auditLog = auditLog;
		this.clock = clock;
		this.zone = ZoneId.of(timeZone);
	}

	/**
	 * A document as it is now.
	 * @param version 1 = as issued (never edited)
	 * @param number the current number (the original stays in {@code billing_documents})
	 */
	public record Current(UUID id, String type, String number, int version, boolean edited, Data data, JsonNode snapshot,
			UUID bookingId, String bookingStatus, Instant issuedAt, Billing.Ref issuedBy, Instant updatedAt) {

		BigDecimal paidEur() {
			return BillingData.decimal(this.snapshot.path("paid"));
		}

	}

	/** PUT body: the whole document and the version that was read. */
	public record Request(Integer version, String number, Client client, String currency, List<Line> lines, Tax tax,
			String notes, Exchange exchange) {
	}

	public record HistoryItem(int version, Instant at, Billing.Ref by, JsonNode changes) {
	}

	public record History(List<HistoryItem> items) {
	}

	// ---------------------------------------------------------------- reading

	/** @throws ApiException 404 document_not_found */
	@Transactional(readOnly = true)
	public Current current(UUID id) {
		List<Current> found = this.jdbc.query("""
				SELECT d.id, d.type, d.number, d.booking_id, d.issued_at, d.issued_by, u.display_name,
				       d.snapshot::text AS snapshot, b.status, c.number AS c_number, c.version, c.data::text AS data,
				       c.updated_at
				FROM billing_documents d LEFT JOIN billing_document_current c ON c.document_id = d.id
				LEFT JOIN users u ON u.id = d.issued_by LEFT JOIN bookings b ON b.id = d.booking_id
				WHERE d.id = ?""", (rs, n) -> {
			String type = rs.getString("type");
			JsonNode snapshot = JSON.readTree(rs.getString("snapshot"));
			boolean edited = rs.getString("data") != null;
			Data data = edited ? JSON.readValue(rs.getString("data"), Data.class)
					: BillingData.initial(rs.getString("number"), snapshot, this.issuers.forType(type).vatRate());
			return new Current(rs.getObject("id", UUID.class), type, edited ? rs.getString("c_number") : rs.getString("number"),
					edited ? rs.getInt("version") : 1, edited, data, snapshot, rs.getObject("booking_id", UUID.class),
					rs.getString("status"), rs.getTimestamp("issued_at").toInstant(),
					(rs.getObject("issued_by") != null) ? new Billing.Ref(rs.getObject("issued_by", UUID.class),
							rs.getString("display_name")) : null,
					edited ? rs.getTimestamp("updated_at").toInstant() : null);
		}, id);
		if (found.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "document_not_found", "Document not found");
		}
		return found.get(0);
	}

	/** @throws ApiException 404 document_not_found */
	@Transactional(readOnly = true)
	public History history(UUID id) {
		current(id);
		return new History(this.jdbc.query("""
				SELECT h.version, h.changed_at, h.changed_by, u.display_name, h.changes::text AS changes
				FROM billing_document_changes h LEFT JOIN users u ON u.id = h.changed_by
				WHERE h.document_id = ? ORDER BY h.version DESC""", (rs, n) -> new HistoryItem(rs.getInt("version"),
				rs.getTimestamp("changed_at").toInstant(),
				(rs.getObject("changed_by") != null) ? new Billing.Ref(rs.getObject("changed_by", UUID.class),
						rs.getString("display_name")) : null,
				JSON.readTree(rs.getString("changes"))), id));
	}

	/** Another document of the series has this number now (its edited one, or its original when never edited). */
	static boolean numberTaken(JdbcTemplate jdbc, String type, String number, UUID exclude) {
		Integer count = jdbc.queryForObject("""
				SELECT count(*) FROM billing_documents d LEFT JOIN billing_document_current c ON c.document_id = d.id
				WHERE d.type = ? AND coalesce(c.number, d.number) = ? AND d.id <> ?""", Integer.class, type, number,
				(exclude != null) ? exclude : new UUID(0, 0));
		return count != null && count > 0;
	}

	/** Numbers are taken and changed one at a time (issue and edit). */
	static void lockNumbers(JdbcTemplate jdbc) {
		jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended('billing-numbers', 0))", Object.class);
	}

	// ---------------------------------------------------------------- editing

	/**
	 * Saves a new version when something changed.
	 * @throws ApiException 404 document_not_found, 400 invalid_document, 409 version_conflict
	 */
	@Transactional
	public Current update(UUID actorId, UUID id, Request body) {
		if (body == null) {
			throw ApiException.badRequest("invalid_document", "The document is not valid", List.of("body: required"));
		}
		List<UUID> locked = this.jdbc.queryForList("SELECT id FROM billing_documents WHERE id = ? FOR UPDATE",
				UUID.class, id);
		if (locked.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "document_not_found", "Document not found");
		}
		lockNumbers(this.jdbc);
		Current before = current(id);
		if (body.version() == null || body.version() != before.version()) {
			throw ApiException.withReasons(HttpStatus.CONFLICT, "version_conflict",
					"Someone saved this document first; read it again",
					List.of("version: now " + before.version()));
		}
		List<String> reasons = new ArrayList<>();
		Data next = check(before, body, reasons);
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_document", "The document is not valid", reasons);
		}
		List<Map<String, Object>> changes = changes(before.data(), next);
		if (changes.isEmpty()) {
			return before;
		}
		int version = before.version() + 1;
		Timestamp now = Timestamp.from(this.clock.instant());
		this.jdbc.update("""
				INSERT INTO billing_document_current (document_id, type, number, version, data, updated_at, updated_by)
				VALUES (?, ?, ?, ?, ?::jsonb, ?, ?)
				ON CONFLICT (document_id) DO UPDATE SET number = EXCLUDED.number, version = EXCLUDED.version,
				  data = EXCLUDED.data, updated_at = EXCLUDED.updated_at, updated_by = EXCLUDED.updated_by""", id,
				before.type(), next.number(), version, JSON.writeValueAsString(next), now, actorId);
		this.jdbc.update("""
				INSERT INTO billing_document_changes (document_id, version, changed_at, changed_by, changes)
				VALUES (?, ?, ?, ?, ?::jsonb)""", id, version, now, actorId, JSON.writeValueAsString(changes));
		Map<String, Object> old = new LinkedHashMap<>();
		Map<String, Object> neu = new LinkedHashMap<>();
		old.put("number", before.number());
		neu.put("number", next.number());
		for (Map<String, Object> c : changes) {
			old.put((String) c.get("field"), c.get("before"));
			neu.put((String) c.get("field"), c.get("after"));
		}
		this.auditLog.record(AuditAction.BILLING_DOCUMENT_EDITED, actorId, TARGET, id, old, neu);
		return current(id);
	}

	private Data check(Current before, Request b, List<String> reasons) {
		// Number.
		String number = trim(b.number());
		if (number == null || !NUMBER.matcher(number).matches()) {
			reasons.add("number: 1 to 20 letters, digits, - / or .");
		}
		else if (!number.equals(before.number()) && numberTaken(this.jdbc, before.type(), number, before.id())) {
			reasons.add("number: already used by another " + (Billing.INVOICE.equals(before.type()) ? "invoice"
					: "receipt"));
		}
		// Client.
		Client c = (b.client() != null) ? b.client() : new Client(null, null, null, null, null, null);
		String name = limit(c.name(), 120, "client.name", false, reasons);
		String company = limit(c.company(), 120, "client.company", false, reasons);
		String address = limit(c.address(), 300, "client.address", true, reasons);
		String taxId = limit(c.taxId(), 40, "client.taxId", false, reasons);
		String email = limit(c.email(), 254, "client.email", false, reasons);
		if (email != null && !EMAIL.matcher(email).matches()) {
			reasons.add("client.email: not a valid email");
		}
		String phone = limit(c.phone(), 30, "client.phone", false, reasons);
		// Currency.
		String currency = (b.currency() != null) ? b.currency().strip().toUpperCase(Locale.ROOT) : null;
		if (!"EUR".equals(currency) && !"MAD".equals(currency)) {
			reasons.add("currency: EUR or MAD");
			currency = before.data().currency();
		}
		// Tax.
		Tax tax = b.tax();
		// The default rate of a new line: the one sent, else the document's, else 10.
		BigDecimal rate = (tax != null) ? tax.rate() : null;
		if (rate == null) {
			rate = (before.data().tax() != null && before.data().tax().rate() != null) ? before.data().tax().rate()
					: BigDecimal.TEN;
		}
		else if (!taxRate(rate)) {
			reasons.add("tax.rate: 0 to 100, 2 decimals at most");
			rate = BigDecimal.TEN;
		}
		// The default mode of a new line: the one sent, else the document's, else INCLUDED.
		String mode = (tax != null && tax.mode() != null) ? tax.mode().strip().toUpperCase(Locale.ROOT) : null;
		if (mode == null) {
			mode = (before.data().tax() != null && BillingData.ADDED.equals(before.data().tax().mode()))
					? BillingData.ADDED : BillingData.INCLUDED;
		}
		else if (!BillingData.INCLUDED.equals(mode) && !BillingData.ADDED.equals(mode)) {
			reasons.add("tax.mode: INCLUDED or ADDED");
			mode = BillingData.INCLUDED;
		}
		// Notes.
		String notes = limit(b.notes(), 1000, "notes", true, reasons);
		// Lines.
		List<Line> lines = new ArrayList<>();
		if (b.lines() == null || b.lines().isEmpty() || b.lines().size() > LINES_MAX) {
			reasons.add("lines: 1 to " + LINES_MAX + " lines");
		}
		else {
			for (int i = 0; i < b.lines().size(); i++) {
				Line l = b.lines().get(i);
				String at = "lines[" + i + "]";
				if (l == null) {
					reasons.add(at + ": required");
					continue;
				}
				String label = limit(l.label(), 200, at + ".label", false, reasons);
				if (trim(l.label()) == null) {
					reasons.add(at + ".label: 1 to 200 characters");
				}
				BigDecimal q = l.quantity();
				if (q == null || q.signum() <= 0 || q.compareTo(QUANTITY_MAX) > 0 || q.stripTrailingZeros().scale() > 2) {
					reasons.add(at + ".quantity: more than 0, at most 9999, 2 decimals");
					q = BigDecimal.ONE;
				}
				BigDecimal unit = price(l.unitPrice(), at + ".unitPrice", true, reasons);
				BigDecimal eur = price(l.unitPriceEur(), at + ".unitPriceEur", false, reasons);
				BigDecimal lineRate = (l.taxRate() != null) ? l.taxRate() : rate;
				if (!taxRate(lineRate)) {
					reasons.add(at + ".taxRate: 0 to 100, 2 decimals at most");
					lineRate = rate;
				}
				String lineMode = (l.taxMode() != null) ? l.taxMode().strip().toUpperCase(Locale.ROOT) : mode;
				if (!BillingData.INCLUDED.equals(lineMode) && !BillingData.ADDED.equals(lineMode)) {
					reasons.add(at + ".taxMode: INCLUDED or ADDED");
					lineMode = mode;
				}
				lines.add(new Line(label, q.stripTrailingZeros().scale() < 0 ? q.setScale(0) : q.stripTrailingZeros(),
						unit, eur, plain(lineRate), lineMode));
			}
		}
		// Exchange.
		Exchange exchange = null;
		if ("EUR".equals(currency)) {
			// EUR prices are their own EUR price (so a switch to MAD can convert them).
			lines = lines.stream().map((l) -> l.withPrices(l.unitPrice(), l.unitPrice())).toList();
		}
		else if (reasons.isEmpty() || b.exchange() == null) {
			exchange = exchange(b.exchange(), lines, reasons);
			if (exchange != null && !BillingData.MANUAL.equals(exchange.mode())) {
				BigDecimal r = exchange.rate();
				lines = lines.stream()
					.map((l) -> (l.unitPriceEur() != null)
							? l.withPrices(l.unitPriceEur().multiply(r).setScale(2, RoundingMode.HALF_UP), l.unitPriceEur())
							: l)
					.toList();
			}
		}
		return new Data(number, new Client(name, company, address, taxId, email, phone), currency, lines,
				new Tax(plain(rate), mode),
				notes, exchange);
	}

	private Exchange exchange(Exchange given, List<Line> lines, List<String> reasons) {
		if (given == null || given.mode() == null) {
			reasons.add("exchange: required for MAD (mode AUTO, RATE or MANUAL)");
			return null;
		}
		String mode = given.mode().strip().toUpperCase(Locale.ROOT);
		String today = LocalDate.now(this.clock.withZone(this.zone)).toString();
		switch (mode) {
			case BillingData.AUTO -> {
				Optional<ExchangeRates.Rate> r = this.rates.eurToMad();
				if (r.isEmpty()) {
					reasons.add("exchange.mode: no daily rate is available; type the rate (RATE)");
					return null;
				}
				return new Exchange(BillingData.AUTO, r.get().rate(), r.get().rateDate().toString(), r.get().source(),
						false);
			}
			case BillingData.RATE -> {
				BigDecimal rate = given.rate();
				if (rate == null || rate.signum() <= 0 || rate.compareTo(RATE_MAX) > 0
						|| rate.stripTrailingZeros().scale() > 6) {
					reasons.add("exchange.rate: more than 0, 6 decimals at most");
					return null;
				}
				return new Exchange(BillingData.RATE, rate.stripTrailingZeros(), today, "manual", true);
			}
			case BillingData.MANUAL -> {
				// The MAD prices were typed: the rate is what they make of the EUR prices (for information).
				BigDecimal mad = BigDecimal.ZERO;
				BigDecimal eur = BigDecimal.ZERO;
				for (Line l : lines) {
					if (l.unitPriceEur() != null && l.unitPrice() != null) {
						mad = mad.add(l.quantity().multiply(l.unitPrice()));
						eur = eur.add(l.quantity().multiply(l.unitPriceEur()));
					}
				}
				BigDecimal rate = (eur.signum() != 0) ? mad.divide(eur, 6, RoundingMode.HALF_UP).stripTrailingZeros()
						: given.rate();
				return new Exchange(BillingData.MANUAL, rate, today, "manual", true);
			}
			default -> {
				reasons.add("exchange.mode: AUTO, RATE or MANUAL");
				return null;
			}
		}
	}

	/** What changed, field by field ({field, before, after}). */
	static List<Map<String, Object>> changes(Data a, Data b) {
		List<Map<String, Object>> out = new ArrayList<>();
		add(out, "number", a.number(), b.number());
		Client ca = (a.client() != null) ? a.client() : new Client(null, null, null, null, null, null);
		Client cb = b.client();
		add(out, "client.name", ca.name(), cb.name());
		add(out, "client.company", ca.company(), cb.company());
		add(out, "client.address", ca.address(), cb.address());
		add(out, "client.taxId", ca.taxId(), cb.taxId());
		add(out, "client.email", ca.email(), cb.email());
		add(out, "client.phone", ca.phone(), cb.phone());
		add(out, "currency", a.currency(), b.currency());
		if (!sameLines(a.lines(), b.lines())) {
			out.add(change("lines", JSON.valueToTree(a.lines()), JSON.valueToTree(b.lines())));
		}
		addNumber(out, "tax.rate", a.tax().rate(), b.tax().rate());
		add(out, "tax.mode", a.tax().mode(), b.tax().mode());
		add(out, "notes", a.notes(), b.notes());
		addNumber(out, "exchange.rate", (a.exchange() != null) ? a.exchange().rate() : null,
				(b.exchange() != null) ? b.exchange().rate() : null);
		add(out, "exchange.mode", (a.exchange() != null) ? a.exchange().mode() : null,
				(b.exchange() != null) ? b.exchange().mode() : null);
		return out;
	}

	private static boolean sameLines(List<Line> a, List<Line> b) {
		if (a.size() != b.size()) {
			return false;
		}
		for (int i = 0; i < a.size(); i++) {
			Line x = a.get(i);
			Line y = b.get(i);
			if (!Objects.equals(x.label(), y.label()) || !same(x.quantity(), y.quantity())
					|| !same(x.unitPrice(), y.unitPrice()) || !same(x.unitPriceEur(), y.unitPriceEur())
					|| !same(x.taxRate(), y.taxRate()) || !Objects.equals(x.taxMode(), y.taxMode())) {
				return false;
			}
		}
		return true;
	}

	private static boolean same(BigDecimal a, BigDecimal b) {
		return (a == null) ? b == null : (b != null && a.compareTo(b) == 0);
	}

	private static void add(List<Map<String, Object>> out, String field, String a, String b) {
		if (!Objects.equals(a, b)) {
			out.add(change(field, a, b));
		}
	}

	private static void addNumber(List<Map<String, Object>> out, String field, BigDecimal a, BigDecimal b) {
		if (!same(a, b)) {
			out.add(change(field, a, b));
		}
	}

	private static Map<String, Object> change(String field, Object before, Object after) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("field", field);
		m.put("before", before);
		m.put("after", after);
		return m;
	}

	/** 0 to 100, 2 decimals at most. */
	private static boolean taxRate(BigDecimal rate) {
		return rate != null && rate.signum() >= 0 && rate.compareTo(BigDecimal.valueOf(100)) <= 0
				&& rate.stripTrailingZeros().scale() <= 2;
	}

	/** 10 (not 1E+1), 5.5. */
	private static BigDecimal plain(BigDecimal value) {
		BigDecimal s = value.stripTrailingZeros();
		return (s.scale() < 0) ? s.setScale(0) : s;
	}

	private static BigDecimal price(BigDecimal value, String field, boolean required, List<String> reasons) {
		if (value == null) {
			if (required) {
				reasons.add(field + ": required");
			}
			return required ? BigDecimal.ZERO : null;
		}
		if (value.abs().compareTo(PRICE_MAX) > 0 || value.stripTrailingZeros().scale() > 2) {
			reasons.add(field + ": -1000000 to 1000000, 2 decimals at most");
			return required ? BigDecimal.ZERO : null;
		}
		return value.setScale(2, RoundingMode.UNNECESSARY);
	}

	/** Trimmed, empty = null; too long or (without lines) on several lines = a reason. */
	private static String limit(String value, int max, String field, boolean lines, List<String> reasons) {
		String t = trim(value);
		if (t == null) {
			return null;
		}
		if (t.codePointCount(0, t.length()) > max) {
			reasons.add(field + ": " + max + " characters at most");
			return null;
		}
		if (!lines && (t.contains("\n") || t.contains("\r"))) {
			reasons.add(field + ": one line");
			return null;
		}
		return t;
	}

	private static String trim(String value) {
		return (value == null || value.isBlank()) ? null : value.strip();
	}

}
