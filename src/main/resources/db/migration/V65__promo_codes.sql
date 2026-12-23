-- Batch 17 (owner, 2026-12-23, design/batch-17/promo-codes-contract.md): promo codes typed on the booking and transfer
-- forms. A use = a booking with the code that is not cancelled (a transfer round trip: the outbound leg only), so a
-- cancel or a payment-hold expiry gives the use back by itself.
CREATE TABLE promo_codes (
    id             UUID           PRIMARY KEY,
    code           VARCHAR(20)    NOT NULL,
    type           VARCHAR(10)    NOT NULL,
    value          NUMERIC(12, 2) NOT NULL,
    -- all | products | categories | none (none + transfers = the transfer form only)
    applies_to     VARCHAR(12)    NOT NULL,
    product_ids    UUID[]         NOT NULL DEFAULT '{}',
    category_ids   UUID[]         NOT NULL DEFAULT '{}',
    transfers      BOOLEAN        NOT NULL DEFAULT false,
    valid_from     DATE,
    -- Included: the code works until 23:59 that day (Africa/Casablanca).
    valid_until    DATE,
    max_uses       INTEGER,
    min_total      NUMERIC(12, 2),
    once_per_email BOOLEAN        NOT NULL DEFAULT false,
    active         BOOLEAN        NOT NULL DEFAULT true,
    created_at     TIMESTAMPTZ    NOT NULL,
    updated_at     TIMESTAMPTZ    NOT NULL,
    updated_by     UUID           REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT promo_codes_type_ck CHECK (type IN ('percent', 'fixed')),
    CONSTRAINT promo_codes_applies_ck CHECK (applies_to IN ('all', 'products', 'categories', 'none'))
);
CREATE UNIQUE INDEX promo_codes_code_ux ON promo_codes (upper(code));

-- The code on a booking: a copy {promoCodeId, code, type, value, discount, totalBeforePromo}; total is after it.
ALTER TABLE bookings ADD COLUMN promo JSONB;
-- The use it counts as (null on a transfer's return leg: one use per trip).
ALTER TABLE bookings ADD COLUMN promo_code_id UUID REFERENCES promo_codes (id) ON DELETE SET NULL;
CREATE INDEX bookings_promo_ix ON bookings (promo_code_id) WHERE promo_code_id IS NOT NULL;
