-- Module 5, Calendar quick functions (CAL-09..19): stop reservations and raise the price on some days,
-- for all products, a category (with its sub-categories), a brand (its form's bookings) or a product.
-- Removing a rule (reopen / remove) deletes the row; bookings already received never change.

CREATE TABLE calendar_rules (
    id                 UUID           PRIMARY KEY,
    kind               VARCHAR(5)     NOT NULL,
    scope              VARCHAR(8)     NOT NULL,
    -- A category, brand or product id; null for ALL. No foreign key (it points to one of 3 tables).
    scope_id           UUID,
    date_from          DATE           NOT NULL,
    date_to            DATE           NOT NULL,
    price_change_type  VARCHAR(10),
    price_change_value NUMERIC(12, 2),
    reason             VARCHAR(200),
    created_at         TIMESTAMPTZ    NOT NULL,
    created_by         UUID           REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT calendar_rules_kind_ck CHECK (kind IN ('STOP', 'RAISE')),
    CONSTRAINT calendar_rules_scope_ck CHECK (scope IN ('ALL', 'CATEGORY', 'BRAND', 'PRODUCT')),
    CONSTRAINT calendar_rules_scope_id_ck CHECK ((scope = 'ALL') = (scope_id IS NULL)),
    CONSTRAINT calendar_rules_dates_ck CHECK (date_to >= date_from),
    CONSTRAINT calendar_rules_price_ck CHECK (
        (kind = 'STOP' AND price_change_type IS NULL AND price_change_value IS NULL)
        OR (kind = 'RAISE' AND price_change_type IN ('percent', 'amount') AND price_change_value > 0))
);

CREATE INDEX calendar_rules_dates_ix ON calendar_rules (date_from, date_to);
