-- Batch 16 (owner, 2026-12-22, design/batch-16/spot-hold-contract.md): the booking form holds the spots for a few
-- minutes (form settings payment.holdMinutes, default 15) while the customer pays. An ACTIVE hold not past
-- expires_at takes its seats like a booking (except for the customer's own requests).
CREATE TABLE booking_holds (
    id           UUID         PRIMARY KEY,
    token        VARCHAR(64)  NOT NULL UNIQUE,
    brand_id     UUID         NOT NULL REFERENCES brands (id) ON DELETE CASCADE,
    product_id   UUID         NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    option_id    UUID         NOT NULL,
    trip_date    DATE         NOT NULL,
    start_time   VARCHAR(5),
    -- The ticket counts per type, as the booking request sends them ({"traveler": 4}, {"adult": 2, "child": 1}).
    tickets      JSONB        NOT NULL,
    seats        INTEGER      NOT NULL,
    -- sha-256 of the IP and the browser (User-Agent): at most 2 ACTIVE holds per visitor.
    visitor      VARCHAR(64)  NOT NULL,
    status       VARCHAR(10)  NOT NULL DEFAULT 'ACTIVE',
    booking_id   UUID         REFERENCES bookings (id) ON DELETE SET NULL,
    expires_at   TIMESTAMPTZ  NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT booking_holds_status_ck CHECK (status IN ('ACTIVE', 'RELEASED', 'EXPIRED', 'CONVERTED')),
    CONSTRAINT booking_holds_seats_ck CHECK (seats >= 0)
);
CREATE INDEX booking_holds_active_ix ON booking_holds (product_id, option_id, trip_date) WHERE status = 'ACTIVE';
CREATE INDEX booking_holds_visitor_ix ON booking_holds (visitor) WHERE status = 'ACTIVE';
CREATE INDEX booking_holds_expiry_ix ON booking_holds (expires_at) WHERE status = 'ACTIVE';
