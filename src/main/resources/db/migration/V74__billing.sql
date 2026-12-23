-- Batch 23 (owner, 2026-12-23, design/batch-23/billing-contract.md): receipts (R-YYYY-NNNN, issued with every
-- booking) and invoices (F-YYYY-NNNN, on demand), each with its own gap-free yearly counter. A document is a snapshot
-- of the booking at issue time; documents are never changed or deleted (trigger below). Year = Africa/Casablanca.
CREATE TABLE billing_counters (
    type      VARCHAR(10)  NOT NULL,
    year      INTEGER      NOT NULL,
    last_seq  INTEGER      NOT NULL,
    PRIMARY KEY (type, year),
    CONSTRAINT billing_counters_type_check CHECK (type IN ('RECEIPT', 'INVOICE'))
);

-- No foreign key to bookings: a document outlives anything that happens to its booking.
CREATE TABLE billing_documents (
    id          UUID          PRIMARY KEY,
    type        VARCHAR(10)   NOT NULL,
    number      VARCHAR(20)   NOT NULL UNIQUE,
    year        INTEGER       NOT NULL,
    seq         INTEGER       NOT NULL,
    booking_id  UUID          NOT NULL,
    issued_at   TIMESTAMPTZ   NOT NULL,
    issued_by   UUID,
    snapshot    JSONB         NOT NULL,
    CONSTRAINT billing_documents_type_check CHECK (type IN ('RECEIPT', 'INVOICE')),
    CONSTRAINT billing_documents_one_per_booking UNIQUE (type, booking_id),
    CONSTRAINT billing_documents_seq_unique UNIQUE (type, year, seq)
);
CREATE INDEX billing_documents_booking_idx ON billing_documents (booking_id);

-- Documents are never edited or deleted. (Only a test database may lift this, with SET billing.allow_delete = 'on'
-- inside its own transaction; the application never does.)
CREATE FUNCTION billing_documents_immutable() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' AND coalesce(current_setting('billing.allow_delete', true), '') = 'on' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION 'billing documents are never changed or deleted';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER billing_documents_no_change BEFORE UPDATE OR DELETE ON billing_documents
    FOR EACH ROW EXECUTE FUNCTION billing_documents_immutable();

-- Backfill: one receipt per existing booking, oldest first, numbered per year of its creation (Casablanca). The
-- snapshot is built from the stored booking ("source": "backfill"). Skips bookings that already have a receipt.
WITH b AS (
    SELECT bk.*, p.name AS product_name, br.name AS brand_name,
           extract(year FROM (bk.created_at AT TIME ZONE 'Africa/Casablanca'))::int AS doc_year
    FROM bookings bk
    LEFT JOIN products p ON p.id = bk.product_id
    LEFT JOIN brands br ON br.id = bk.brand_id
    WHERE NOT EXISTS (SELECT 1 FROM billing_documents d WHERE d.type = 'RECEIPT' AND d.booking_id = bk.id)
),
numbered AS (
    SELECT b.*, coalesce((SELECT max(seq) FROM billing_documents d WHERE d.type = 'RECEIPT' AND d.year = b.doc_year), 0)
               + row_number() OVER (PARTITION BY b.doc_year ORDER BY b.created_at, b.id) AS doc_seq
    FROM b
)
INSERT INTO billing_documents (id, type, number, year, seq, booking_id, issued_at, issued_by, snapshot)
SELECT gen_random_uuid(), 'RECEIPT', 'R-' || n.doc_year || '-' || lpad(n.doc_seq::text, 4, '0'), n.doc_year, n.doc_seq,
       n.id, n.created_at, n.created_by,
       jsonb_build_object(
           'source', 'backfill',
           'booking', jsonb_build_object('id', n.id, 'reference', n.reference, 'source', n.source),
           'brand', CASE WHEN n.brand_id IS NULL THEN NULL
                         ELSE jsonb_build_object('id', n.brand_id, 'name', n.brand_name) END,
           'customer', jsonb_build_object('name', n.customer_name, 'email', n.customer_email, 'phone', n.customer_phone),
           'trip', jsonb_build_object(
               'product', coalesce(n.product_name, 'Transfer'),
               'option', n.option_name,
               'date', n.trip_date,
               'time', n.start_time,
               'people', coalesce((SELECT jsonb_agg(jsonb_build_object('label', x ->> 'label', 'count', (x ->> 'count')::int))
                                   FROM jsonb_array_elements(n.people) x), '[]'::jsonb),
               'pickup', n.pickup_address,
               'dropoff', n.dropoff ->> 'address'),
           'lines',
               coalesce((SELECT jsonb_agg(jsonb_build_object('label', (x ->> 'label') || ' × ' || (x ->> 'count'),
                                                            'detail', NULL, 'amount', (x ->> 'amount')::numeric))
                         FROM jsonb_array_elements(n.people) x), '[]'::jsonb)
               || CASE WHEN (n.pickup_zone ->> 'price') IS NOT NULL AND (n.pickup_zone ->> 'price')::numeric > 0
                       THEN jsonb_build_array(jsonb_build_object('label', 'Pickup', 'detail', n.pickup_zone ->> 'zone',
                                                                 'amount', (n.pickup_zone ->> 'price')::numeric))
                       ELSE '[]'::jsonb END
               || CASE WHEN (n.dropoff_zone ->> 'price') IS NOT NULL AND (n.dropoff_zone ->> 'price')::numeric > 0
                       THEN jsonb_build_array(jsonb_build_object('label', 'Drop-off', 'detail', n.dropoff_zone ->> 'zone',
                                                                 'amount', (n.dropoff_zone ->> 'price')::numeric))
                       ELSE '[]'::jsonb END
               || CASE WHEN (n.guide ->> 'included') = 'false' AND (n.guide ->> 'price') IS NOT NULL
                            AND (n.guide ->> 'price')::numeric > 0
                       THEN jsonb_build_array(jsonb_build_object('label', 'Guide', 'detail', n.guide ->> 'type',
                                                                 'amount', (n.guide ->> 'price')::numeric))
                       ELSE '[]'::jsonb END
               || coalesce((SELECT jsonb_agg(jsonb_build_object('label', x ->> 'name',
                                   'detail', CASE WHEN (x ->> 'quantity')::int > 1 THEN '× ' || (x ->> 'quantity') END,
                                   'amount', (x ->> 'amount')::numeric))
                            FROM jsonb_array_elements(coalesce(n.extras, '[]'::jsonb)) x
                            WHERE coalesce(x ->> 'pricing', '') <> 'included'), '[]'::jsonb)
               || coalesce((SELECT jsonb_agg(jsonb_build_object('label', (x ->> 'name') || ' × ' || (x ->> 'quantity'),
                                   'detail', NULL, 'amount', (x ->> 'amount')::numeric))
                            FROM jsonb_array_elements(coalesce(n.safety, '[]'::jsonb)) x), '[]'::jsonb)
               || CASE WHEN n.promo IS NOT NULL
                       THEN jsonb_build_array(jsonb_build_object('label', 'Promo ' || (n.promo ->> 'code'), 'detail', NULL,
                                                                 'amount', -((n.promo ->> 'discount')::numeric)))
                       ELSE '[]'::jsonb END,
           'total', n.total,
           'paid', n.amount_paid,
           'leftToPay', greatest(n.total - n.amount_paid, 0),
           'currency', 'EUR')
FROM numbered n
ORDER BY n.doc_year, n.doc_seq;

-- The counters continue after the backfill.
INSERT INTO billing_counters (type, year, last_seq)
SELECT 'RECEIPT', year, max(seq) FROM billing_documents WHERE type = 'RECEIPT' GROUP BY year
ON CONFLICT (type, year) DO UPDATE SET last_seq = greatest(billing_counters.last_seq, EXCLUDED.last_seq);
