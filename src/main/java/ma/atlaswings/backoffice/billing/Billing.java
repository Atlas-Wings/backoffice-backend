package ma.atlaswings.backoffice.billing;

import java.math.BigDecimal;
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
import java.util.UUID;

import ma.atlaswings.backoffice.audit.AuditAction;
import ma.atlaswings.backoffice.audit.AuditLog;
import ma.atlaswings.backoffice.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batch 23 (design/batch-23/billing-contract.md): receipts and invoices. Each has its own gap-free yearly counter,
 * taken under a row lock in the same transaction as the document. A document is a snapshot of the booking at issue
 * time and is never changed or deleted.
 */
@Service
public class Billing {

	public static final String RECEIPT = "RECEIPT";

	public static final String INVOICE = "INVOICE";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final JdbcTemplate jdbc;

	private final Clock clock;

	private final AuditLog auditLog;

	private final ZoneId zone;

	public Billing(JdbcTemplate jdbc, Clock clock, AuditLog auditLog, @Value("${app.time-zone}") String timeZone) {
		this.jdbc = jdbc;
		this.clock = clock;
		this.auditLog = auditLog;
		this.zone = ZoneId.of(timeZone);
	}

	/** A document as the lists show it. */
	public record Doc(UUID id, String type, String number, Instant issuedAt, Ref issuedBy) {
	}

	public record Ref(UUID id, String name) {
	}

	/** A booking's two documents. */
	public record BookingDocs(Doc receipt, Doc invoice) {
	}

	/**
	 * The booking's receipt, issued in the caller's transaction right after the booking was saved.
	 * @param actorId who made the booking (null = the form or the system)
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Doc issueReceipt(UUID bookingId, UUID actorId) {
		return issue(RECEIPT, bookingId, actorId);
	}

	/**
	 * The owner makes the invoice of a booking (one per booking).
	 * @throws ApiException 404 booking_not_found, 409 invoice_exists
	 */
	@Transactional
	public Doc createInvoice(UUID actorId, UUID bookingId) {
		List<UUID> found = this.jdbc.queryForList("SELECT id FROM bookings WHERE id = ? FOR UPDATE", UUID.class,
				bookingId);
		if (found.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "booking_not_found", "Booking not found");
		}
		Doc existing = documents(bookingId).invoice();
		if (existing != null) {
			throw ApiException.withReasons(HttpStatus.CONFLICT, "invoice_exists",
					"This booking already has invoice " + existing.number(), List.of("number: " + existing.number()));
		}
		Doc doc = issue(INVOICE, bookingId, actorId);
		this.auditLog.record(AuditAction.BILLING_INVOICE_CREATED, actorId, "BOOKING", bookingId, null,
				Map.of("number", doc.number()));
		return doc;
	}

	private Doc issue(String type, UUID bookingId, UUID actorId) {
		Instant now = this.clock.instant();
		int year = now.atZone(this.zone).getYear();
		this.jdbc.update("INSERT INTO billing_counters (type, year, last_seq) VALUES (?, ?, 0) ON CONFLICT DO NOTHING",
				type, year);
		Integer last = this.jdbc.queryForObject(
				"SELECT last_seq FROM billing_counters WHERE type = ? AND year = ? FOR UPDATE", Integer.class, type, year);
		BillingEdits.lockNumbers(this.jdbc);
		int seq = ((last != null) ? last : 0) + 1;
		String number = number(type, year, seq);
		// Billing edit: a number an edited document took is skipped.
		while (BillingEdits.numberTaken(this.jdbc, type, number, null)) {
			seq++;
			number = number(type, year, seq);
		}
		this.jdbc.update("UPDATE billing_counters SET last_seq = ? WHERE type = ? AND year = ?", seq, type, year);
		UUID id = UUID.randomUUID();
		this.jdbc.update("""
				INSERT INTO billing_documents (id, type, number, year, seq, booking_id, issued_at, issued_by, snapshot)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""", id, type, number, year, seq, bookingId, Timestamp.from(now),
				actorId, JSON.writeValueAsString(snapshot(bookingId)));
		return new Doc(id, type, number, now, null);
	}

	private static String number(String type, int year, int seq) {
		return (RECEIPT.equals(type) ? "R-" : "F-") + year + "-" + String.format(Locale.ROOT, "%04d", seq);
	}

	/** The trip time printed (option times, 2026-12-30): "01:00 (next day)", "Time slot: 18:00–03:00 (next day)", none. */
	private String timeText(Map<String, Object> b) {
		JsonNode windows = node(b.get("schedule_windows"));
		List<ma.atlaswings.backoffice.product.ProductRequest.TimeWindow> list = new ArrayList<>();
		if (windows != null) {
			for (JsonNode w : windows) {
				list.add(new ma.atlaswings.backoffice.product.ProductRequest.TimeWindow(w.path("from").asString(""),
						w.path("to").asString("")));
			}
		}
		return ma.atlaswings.backoffice.booking.BookingResponse.timeText((String) b.get("start_time"),
				Boolean.TRUE.equals(b.get("starts_next_day")), (String) b.get("schedule_mode"), list);
	}

	/** The booking as it is now (the document keeps it as it was). */
	Map<String, Object> snapshot(UUID bookingId) {
		Map<String, Object> b = this.jdbc.queryForMap("""
				SELECT bk.reference, bk.source, bk.brand_id, br.name AS brand_name, bk.customer_name, bk.customer_email,
				       bk.customer_phone, coalesce(p.name, 'Transfer') AS product_name, bk.option_name, bk.trip_date,
				       bk.start_time, bk.starts_next_day, bk.schedule_mode, bk.schedule_windows::text AS schedule_windows,
				       bk.people::text AS people, (bk.transfer IS NOT NULL) AS is_transfer, bk.flight, bk.extras::text AS extras, bk.pickup_address,
				       bk.dropoff ->> 'address' AS dropoff_address, bk.pickup_zone::text AS pickup_zone,
				       bk.dropoff_zone::text AS dropoff_zone, bk.guide::text AS guide, bk.safety::text AS safety,
				       bk.promo::text AS promo, bk.custom_price::text AS custom_price, bk.total, bk.amount_paid
				FROM bookings bk LEFT JOIN products p ON p.id = bk.product_id LEFT JOIN brands br ON br.id = bk.brand_id
				WHERE bk.id = ?""", bookingId);
		Map<String, Object> s = new LinkedHashMap<>();
		s.put("source", "booking");
		s.put("booking", map("id", bookingId.toString(), "reference", b.get("reference"), "source", b.get("source")));
		s.put("brand", (b.get("brand_id") != null) ? map("id", b.get("brand_id").toString(), "name", b.get("brand_name"))
				: null);
		s.put("customer", map("name", b.get("customer_name"), "email", b.get("customer_email"), "phone",
				b.get("customer_phone")));
		JsonNode people = node(b.get("people"));
		List<Map<String, Object>> peopleCounts = new ArrayList<>();
		List<Map<String, Object>> lines = new ArrayList<>();
		boolean transfer = Boolean.TRUE.equals(b.get("is_transfer"));
		if (people != null) {
			for (JsonNode p : people) {
				String label = p.path("label").asString("");
				if (transfer) {
					// Transfers have passengers only (owner, 2026-12-30), also old ones.
					label = label.startsWith("Travelers") ? "Passengers" + label.substring("Travelers".length()) : label;
					peopleCounts.add(map("label", "Passengers", "count", p.path("count").asInt()));
				}
				else {
					peopleCounts.add(map("label", label, "count", p.path("count").asInt()));
				}
				lines.add(line(label + " × " + p.path("count").asInt(), null, p.path("amount").decimalValue()));
			}
		}
		s.put("trip", map("product", b.get("product_name"), "option", b.get("option_name"), "date",
				String.valueOf(b.get("trip_date")), "time", timeText(b),
				"people", peopleCounts, "pickup",
				b.get("pickup_address"), "dropoff", b.get("dropoff_address"),
				// Owner, 2026-12-30: a transfer leg's flight (none = no row on the PDF).
				"flight", Boolean.TRUE.equals(b.get("is_transfer")) ? blankToNull((String) b.get("flight")) : null));
		priced(lines, node(b.get("pickup_zone")), "Pickup", "zone");
		priced(lines, node(b.get("dropoff_zone")), "Drop-off", "zone");
		JsonNode guide = node(b.get("guide"));
		if (guide != null && !guide.path("included").asBoolean(false)) {
			// Owner, 2026-12-30: the guide's name when it has one, else the type (as before).
			priced(lines, guide, "Guide", guide.hasNonNull("name") ? "name" : "type");
		}
		JsonNode extras = node(b.get("extras"));
		if (extras != null) {
			for (JsonNode e : extras) {
				if ("included".equals(e.path("pricing").asString(""))) {
					continue;
				}
				int q = e.path("quantity").asInt(1);
				lines.add(line(e.path("name").asString(""), (q > 1) ? "× " + q : null, e.path("amount").decimalValue()));
			}
		}
		JsonNode safety = node(b.get("safety"));
		if (safety != null) {
			for (JsonNode x : safety) {
				lines.add(line(x.path("name").asString("") + " × " + x.path("quantity").asInt(), null,
						x.path("amount").decimalValue()));
			}
		}
		JsonNode promo = node(b.get("promo"));
		if (promo != null && promo.has("discount")) {
			lines.add(line("Promo " + promo.path("code").asString(""), null, promo.path("discount").decimalValue().negate()));
		}
		JsonNode custom = node(b.get("custom_price"));
		if (custom != null && custom.hasNonNull("total") && custom.hasNonNull("computedTotal")) {
			BigDecimal diff = custom.path("total").decimalValue().subtract(custom.path("computedTotal").decimalValue());
			if (diff.signum() != 0) {
				lines.add(line("Price agreed with you", null, diff));
			}
		}
		s.put("lines", lines);
		BigDecimal total = (BigDecimal) b.get("total");
		BigDecimal paid = (BigDecimal) b.get("amount_paid");
		s.put("total", total);
		s.put("paid", paid);
		s.put("leftToPay", total.subtract(paid).max(BigDecimal.ZERO));
		s.put("currency", "EUR");
		return s;
	}

	private static void priced(List<Map<String, Object>> lines, JsonNode node, String label, String detailField) {
		if (node == null || !node.hasNonNull("price")) {
			return;
		}
		BigDecimal price = node.path("price").decimalValue();
		if (price.signum() > 0) {
			lines.add(line(label, node.hasNonNull(detailField) ? node.path(detailField).asString() : null, price));
		}
	}

	private static Map<String, Object> line(String label, String detail, BigDecimal amount) {
		return map("label", label, "detail", detail, "amount", amount);
	}

	private static String blankToNull(String text) {
		return (text == null || text.isBlank()) ? null : text.strip();
	}

	private static Map<String, Object> map(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private static JsonNode node(Object text) {
		return (text != null) ? JSON.readTree(text.toString()) : null;
	}

	// ---------------------------------------------------------------- reading

	/** A booking's receipt and invoice (null when none). */
	public BookingDocs documents(UUID bookingId) {
		Doc receipt = null;
		Doc invoice = null;
		for (Doc d : this.jdbc.query("""
				SELECT d.id, d.type, coalesce(c.number, d.number) AS number, d.issued_at, d.issued_by, u.display_name
				FROM billing_documents d LEFT JOIN billing_document_current c ON c.document_id = d.id
				LEFT JOIN users u ON u.id = d.issued_by WHERE d.booking_id = ?""", (rs, n) -> new Doc(
				rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("number"),
				rs.getTimestamp("issued_at").toInstant(),
				(rs.getObject("issued_by") != null) ? new Ref(rs.getObject("issued_by", UUID.class),
						rs.getString("display_name")) : null), bookingId)) {
			if (RECEIPT.equals(d.type())) {
				receipt = d;
			}
			else {
				invoice = d;
			}
		}
		return new BookingDocs(receipt, invoice);
	}

	/** One booking row of the Billing page. */
	public record Row(BookingRef booking, Doc receipt, Doc invoice) {
	}

	public record BookingRef(UUID id, String reference, String customerName, String product, LocalDate tripDate,
			String status, BigDecimal total) {
	}

	public record Page(List<Row> items, int page, int size, long totalItems, int totalPages, Map<String, Long> counts) {
	}

	/**
	 * The Billing page: one row per booking, newest first.
	 * @param dateField issued (the receipt's issue date, default), invoiceIssued (the invoice's issue date; bookings
	 * without an invoice are left out when from/to is set) or trip
	 * @throws ApiException 400 invalid_filter
	 */
	@Transactional(readOnly = true)
	public Page list(String search, String from, String to, String dateField, Boolean hasInvoice, Integer page,
			Integer size) {
		int p = (page != null && page >= 0) ? page : 0;
		int s = (size != null && size >= 1 && size <= 100) ? size : 25;
		List<String> reasons = new ArrayList<>();
		LocalDate fromDate = date(from, "from", reasons);
		LocalDate toDate = date(to, "to", reasons);
		String field = (dateField == null || dateField.isBlank()) ? "issued" : dateField.strip();
		if (!field.equals("issued") && !field.equals("invoiceIssued") && !field.equals("trip")) {
			reasons.add("dateField: issued, invoiceIssued or trip");
		}
		if (!reasons.isEmpty()) {
			throw ApiException.badRequest("invalid_filter", "Check the filters", reasons);
		}
		StringBuilder where = new StringBuilder(" WHERE 1 = 1");
		List<Object> args = new ArrayList<>();
		String day = field.equals("trip") ? "b.trip_date"
				: "(" + (field.equals("invoiceIssued") ? "i" : "r") + ".issued_at AT TIME ZONE '" + this.zone.getId()
						+ "')::date";
		if (fromDate != null) {
			where.append(" AND ").append(day).append(" >= ?");
			args.add(java.sql.Date.valueOf(fromDate));
		}
		if (toDate != null) {
			where.append(" AND ").append(day).append(" <= ?");
			args.add(java.sql.Date.valueOf(toDate));
		}
		if (search != null && !search.isBlank()) {
			String like = "%" + search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%")
				.replace("_", "\\_") + "%";
			where.append(" AND (lower(b.reference) LIKE ? OR lower(b.customer_name) LIKE ? OR lower(coalesce(p.name, "
					+ "'transfer')) LIKE ? OR lower(coalesce(rc.number, r.number, '')) LIKE ? "
					+ "OR lower(coalesce(ic.number, i.number, '')) LIKE ?)");
			for (int n = 0; n < 5; n++) {
				args.add(like);
			}
		}
		String from_ = " FROM bookings b LEFT JOIN products p ON p.id = b.product_id"
				+ " LEFT JOIN billing_documents r ON r.booking_id = b.id AND r.type = 'RECEIPT'"
				+ " LEFT JOIN billing_documents i ON i.booking_id = b.id AND i.type = 'INVOICE'"
				+ " LEFT JOIN billing_document_current rc ON rc.document_id = r.id"
				+ " LEFT JOIN billing_document_current ic ON ic.document_id = i.id";
		Map<String, Long> counts = new LinkedHashMap<>();
		this.jdbc.query("SELECT count(*) AS all_, count(i.id) AS with_" + from_ + where,
				(org.springframework.jdbc.core.RowCallbackHandler) (rs) -> {
					counts.put("all", rs.getLong("all_"));
					counts.put("withInvoice", rs.getLong("with_"));
					counts.put("withoutInvoice", rs.getLong("all_") - rs.getLong("with_"));
				}, args.toArray());
		if (hasInvoice != null) {
			where.append(hasInvoice ? " AND i.id IS NOT NULL" : " AND i.id IS NULL");
		}
		Long total = this.jdbc.queryForObject("SELECT count(*)" + from_ + where, Long.class, args.toArray());
		List<Object> pageArgs = new ArrayList<>(args);
		pageArgs.add(s);
		pageArgs.add((long) p * s);
		List<Row> rows = this.jdbc.query("""
				SELECT b.id, b.reference, b.customer_name, coalesce(p.name, 'Transfer') AS product, b.trip_date, b.status,
				       b.total, r.id AS r_id, coalesce(rc.number, r.number) AS r_number, r.issued_at AS r_at, i.id AS i_id,
				       coalesce(ic.number, i.number) AS i_number,
				       i.issued_at AS i_at""" + from_ + where + " ORDER BY b.created_at DESC, b.id LIMIT ? OFFSET ?",
				(rs, n) -> new Row(new BookingRef(rs.getObject("id", UUID.class), rs.getString("reference"),
						rs.getString("customer_name"), rs.getString("product"), rs.getDate("trip_date").toLocalDate(),
						rs.getString("status"), rs.getBigDecimal("total")),
						(rs.getObject("r_id") != null) ? new Doc(rs.getObject("r_id", UUID.class), RECEIPT,
								rs.getString("r_number"), rs.getTimestamp("r_at").toInstant(), null) : null,
						(rs.getObject("i_id") != null) ? new Doc(rs.getObject("i_id", UUID.class), INVOICE,
								rs.getString("i_number"), rs.getTimestamp("i_at").toInstant(), null) : null),
				pageArgs.toArray());
		long totalItems = (total != null) ? total : 0;
		return new Page(rows, p, s, totalItems, (int) ((totalItems + s - 1) / s), counts);
	}

	private static LocalDate date(String text, String field, List<String> reasons) {
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			return LocalDate.parse(text.strip());
		}
		catch (java.time.format.DateTimeParseException ex) {
			reasons.add(field + ": a date like 2027-01-31");
			return null;
		}
	}

	/**
	 * A stored document, for its PDF.
	 * @param data the current version (billing edit); null = as issued (read from the snapshot)
	 */
	public record Stored(UUID id, String type, String number, Instant issuedAt, JsonNode snapshot, String bookingStatus,
			BillingData.Data data) {

		public Stored(UUID id, String type, String number, Instant issuedAt, JsonNode snapshot, String bookingStatus) {
			this(id, type, number, issuedAt, snapshot, bookingStatus, null);
		}

	}

	/** @throws ApiException 404 document_not_found */
	@Transactional(readOnly = true)
	public Stored stored(UUID id) {
		List<Stored> found = this.jdbc.query("""
				SELECT d.id, d.type, coalesce(c.number, d.number) AS number, d.issued_at, d.snapshot::text AS snapshot,
				       b.status, c.data::text AS data
				FROM billing_documents d LEFT JOIN bookings b ON b.id = d.booking_id
				LEFT JOIN billing_document_current c ON c.document_id = d.id WHERE d.id = ?""",
				(rs, n) -> new Stored(rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("number"),
						rs.getTimestamp("issued_at").toInstant(), JSON.readTree(rs.getString("snapshot")),
						rs.getString("status"),
						(rs.getString("data") != null) ? JSON.readValue(rs.getString("data"), BillingData.Data.class)
								: null), id);
		if (found.isEmpty()) {
			throw new ApiException(HttpStatus.NOT_FOUND, "document_not_found", "Document not found");
		}
		return found.get(0);
	}

	ZoneId zone() {
		return this.zone;
	}

}
