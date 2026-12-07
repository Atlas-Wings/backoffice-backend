-- Module 4, Bookings (BKG-01..12, 22..31). One booking = one product, one option, one date, one start time.
-- Prices are a snapshot taken when booked (PRD-23, 27): product or calendar changes never change a booking.

CREATE TABLE bookings (
    id                UUID           PRIMARY KEY,
    -- "AW-" + 5 characters from 23456789ABCDEFGHJKLMNPQRSTUVWXYZ (BKG-05).
    reference         VARCHAR(8)     NOT NULL,
    product_id        UUID           NOT NULL REFERENCES products (id),
    option_id         UUID           NOT NULL,
    option_name       VARCHAR(80)    NOT NULL,
    trip_date         DATE           NOT NULL,
    start_time        VARCHAR(5)     NOT NULL,
    status            VARCHAR(10)    NOT NULL,
    payment_status    VARCHAR(12)    NOT NULL DEFAULT 'UNPAID',
    -- [{code, label, count, basePrice, unitPrice, amount}]
    people            JSONB          NOT NULL,
    people_count      INTEGER        NOT NULL,
    -- People counted in the seats of the day (infants only if the form settings say so).
    seats             INTEGER        NOT NULL,
    -- [{id, name, type, pricing, quantity, amount}]
    extras            JSONB          NOT NULL DEFAULT '[]',
    -- The product's deposit rule when booked.
    payment_rule      JSONB          NOT NULL,
    total             NUMERIC(12, 2) NOT NULL,
    deposit_due       NUMERIC(12, 2) NOT NULL,
    amount_paid       NUMERIC(12, 2) NOT NULL DEFAULT 0,
    paid_by_system    BOOLEAN        NOT NULL DEFAULT false,
    pickup_address    VARCHAR(200),
    flight            VARCHAR(40),
    vehicle_class_id  UUID           REFERENCES vehicle_classes (id),
    customer_name     VARCHAR(100)   NOT NULL,
    customer_phone    VARCHAR(16)    NOT NULL,
    customer_email    VARCHAR(254),
    source            VARCHAR(10)    NOT NULL,
    brand_id          UUID           REFERENCES brands (id),
    channel_id        UUID           REFERENCES channels (id),
    internal_note     VARCHAR(2000),
    cancel_reason     VARCHAR(20),
    cancel_note       VARCHAR(500),
    cancelled_at      TIMESTAMPTZ,
    cancelled_by      UUID           REFERENCES users (id) ON DELETE SET NULL,
    assigned_to       UUID           REFERENCES users (id) ON DELETE SET NULL,
    assigned_at       TIMESTAMPTZ,
    seen_at           TIMESTAMPTZ,
    locked_at         TIMESTAMPTZ,
    created_at        TIMESTAMPTZ    NOT NULL,
    created_by        UUID           REFERENCES users (id) ON DELETE SET NULL,
    updated_at        TIMESTAMPTZ    NOT NULL,
    updated_by        UUID           REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT bookings_reference_uk UNIQUE (reference),
    CONSTRAINT bookings_status_ck CHECK (status IN ('NEW', 'CONFIRMED', 'ASSIGNED', 'DONE', 'CANCELLED')),
    CONSTRAINT bookings_payment_status_ck CHECK (payment_status IN ('UNPAID', 'DEPOSIT_PAID', 'FULLY_PAID')),
    CONSTRAINT bookings_source_ck CHECK (source IN ('FORM', 'MANUAL')),
    CONSTRAINT bookings_people_ck CHECK (people_count >= 1 AND seats >= 0 AND seats <= people_count),
    CONSTRAINT bookings_money_ck CHECK (total >= 0 AND deposit_due >= 0 AND amount_paid >= 0 AND amount_paid <= total),
    CONSTRAINT bookings_assigned_ck CHECK (status <> 'ASSIGNED' OR assigned_to IS NOT NULL)
);

-- Seats taken per product and day (calendar, capacity check).
CREATE INDEX bookings_product_day_ix ON bookings (product_id, trip_date);
CREATE INDEX bookings_created_ix ON bookings (created_at DESC);
CREATE INDEX bookings_trip_date_ix ON bookings (trip_date);
CREATE INDEX bookings_assigned_ix ON bookings (assigned_to, trip_date);
CREATE INDEX bookings_brand_ix ON bookings (brand_id);
CREATE INDEX bookings_channel_ix ON bookings (channel_id);
