-- One "Pay" made two bookings 4 s apart (2026-12-22). Each public booking request first claims a key here (unique,
-- so two requests at the same moment cannot both win); a repeat gets the first booking's answer.
-- claim_key: "key:<Idempotency-Key header>" (kept 24 h) or "fp:<sha-256 of the request without startedAt, browser
-- and tracking>" for forms without the header (kept 60 s). reference is null while the first request is still working.
CREATE TABLE public_request_claims (
    claim_key    VARCHAR(120)   PRIMARY KEY,
    booking_id   UUID           REFERENCES bookings (id) ON DELETE CASCADE,
    reference    VARCHAR(20),
    checkout_url VARCHAR(1000),
    amount       NUMERIC(12, 2),
    currency     VARCHAR(3),
    choice       VARCHAR(10),
    expires_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ    NOT NULL
);
CREATE INDEX public_request_claims_created_ix ON public_request_claims (created_at);
