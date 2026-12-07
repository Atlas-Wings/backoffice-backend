-- Product calendar v3: changes for one day of a product (price, active, seats limit).
-- No row = the day follows the product. One row per product and day. "Exact prices" come later.

CREATE TABLE product_day_overrides (
    id                 UUID           PRIMARY KEY,
    product_id         UUID           NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    day                DATE           NOT NULL,
    active             BOOLEAN        NOT NULL DEFAULT true,
    seats_limit        INTEGER,
    price_change_type  VARCHAR(10),
    price_change_value NUMERIC(12, 2),
    created_at         TIMESTAMPTZ    NOT NULL,
    created_by         UUID           REFERENCES users (id) ON DELETE SET NULL,
    updated_at         TIMESTAMPTZ    NOT NULL,
    updated_by         UUID           REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT product_day_overrides_day_uq UNIQUE (product_id, day),
    CONSTRAINT product_day_overrides_seats_ck CHECK (seats_limit IS NULL OR seats_limit BETWEEN 1 AND 10000),
    -- value: + raises, - lowers. percent: -100 to +1000.
    CONSTRAINT product_day_overrides_price_ck CHECK (
        (price_change_type IS NULL AND price_change_value IS NULL)
        OR (price_change_type = 'percent' AND price_change_value <> 0
            AND price_change_value BETWEEN -100 AND 1000)
        OR (price_change_type = 'amount' AND price_change_value <> 0))
);
