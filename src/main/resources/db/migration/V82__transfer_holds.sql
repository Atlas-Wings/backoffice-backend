-- The transfer form's holds (owner, 2026-12-26, design/transfer-hold-pay/contract.md): like the booking form's spot
-- holds (V63), but a transfer has no seats: a hold keeps the QUOTE (the trip, the car, the promo and the price) for the
-- hold time, so the price does not change while the client pays. Its own table: day-trip seat counts never see it.
CREATE TABLE transfer_holds (
    id                UUID         PRIMARY KEY,
    token             VARCHAR(64)  NOT NULL UNIQUE,
    brand_id          UUID         NOT NULL REFERENCES brands (id) ON DELETE CASCADE,
    -- What the client chose, normalised (the request must send the same): trip, car, product, promo.
    trip_key          JSONB        NOT NULL,
    vehicle_class_id  UUID         NOT NULL,
    -- The price the quote gave (outbound, return, discount, extras, total): the bookings get these amounts.
    price             JSONB        NOT NULL,
    visitor           VARCHAR(64)  NOT NULL,
    status            VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    booking_id        UUID         REFERENCES bookings (id) ON DELETE SET NULL,
    expires_at        TIMESTAMPTZ  NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT transfer_holds_status_ck CHECK (status IN ('ACTIVE', 'RELEASED', 'EXPIRED', 'CONVERTED'))
);
CREATE INDEX transfer_holds_visitor_ix ON transfer_holds (visitor) WHERE status = 'ACTIVE';
CREATE INDEX transfer_holds_expiry_ix ON transfer_holds (expires_at) WHERE status = 'ACTIVE';
