-- Batch 21 (owner, 2026-12-23, design/batch-21/unfinished-bookings-contract.md): unfinished bookings ("leads").
-- Saved when a client finishes step 2 of the booking form, updated while they fill step 3, CONVERTED when the request
-- is sent. Kept until staff delete them (no auto-delete). visitor = sha-256 of IP + browser (as booking_holds).
CREATE TABLE booking_leads (
    id               UUID          PRIMARY KEY,
    token            VARCHAR(64)   NOT NULL UNIQUE,
    brand_id         UUID          NOT NULL,
    product_id       UUID          NOT NULL,
    option_id        UUID          NOT NULL,
    option_name      VARCHAR(200),
    trip_date        DATE          NOT NULL,
    start_time       VARCHAR(5),
    tickets          JSONB         NOT NULL,
    choices          JSONB,
    estimated_total  NUMERIC(12, 2),
    full_name        VARCHAR(100),
    email            VARCHAR(254),
    phone            VARCHAR(20),
    language         VARCHAR(5),
    last_step        SMALLINT      NOT NULL DEFAULT 2,
    status           VARCHAR(20)   NOT NULL DEFAULT 'NEW',
    visitor          VARCHAR(64)   NOT NULL,
    booking_id       UUID,
    created_at       TIMESTAMPTZ   NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL,
    updated_by       UUID,
    CONSTRAINT booking_leads_status_check CHECK (status IN ('NEW', 'CONTACTED', 'NOT_CONTACTING', 'CONVERTED')),
    CONSTRAINT booking_leads_step_check CHECK (last_step IN (2, 3))
);
CREATE INDEX booking_leads_open_idx ON booking_leads (visitor, product_id, trip_date) WHERE status <> 'CONVERTED';
CREATE INDEX booking_leads_list_idx ON booking_leads (status, updated_at DESC);
