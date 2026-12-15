-- Batch 11 (owner, 2026-12-15): online payment with Stripe Checkout (design/batch-11-payments/api-contract.md).
-- 1. A booking can wait for its online payment (seats held); the status is longer than 10 characters.
ALTER TABLE bookings DROP CONSTRAINT bookings_status_ck;
ALTER TABLE bookings ALTER COLUMN status TYPE VARCHAR(20);
ALTER TABLE bookings ADD CONSTRAINT bookings_status_ck
    CHECK (status IN ('NEW', 'AWAITING_PAYMENT', 'CONFIRMED', 'ASSIGNED', 'DONE', 'CANCELLED'));

-- 2. One Stripe Checkout Session per payment try (a transfer round trip = both legs in one session). kind form = a
--    form booking waiting for it (unpaid = cancelled); kind link = a payment link sent by staff (unpaid = nothing).
CREATE TABLE payment_checkouts (
    id                UUID           PRIMARY KEY,
    kind              VARCHAR(10)    NOT NULL DEFAULT 'form',
    stripe_session_id VARCHAR(255)   NOT NULL UNIQUE,
    url               VARCHAR(1000),
    booking_ids       UUID[]         NOT NULL,
    amount            NUMERIC(12, 2) NOT NULL,
    choice            VARCHAR(10)    NOT NULL,
    status            VARCHAR(10)    NOT NULL DEFAULT 'open',
    cancel_token      VARCHAR(64)    NOT NULL,
    expires_at        TIMESTAMPTZ    NOT NULL,
    created_at        TIMESTAMPTZ    NOT NULL,
    created_by        UUID           REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT payment_checkouts_kind_ck CHECK (kind IN ('form', 'link')),
    CONSTRAINT payment_checkouts_choice_ck CHECK (choice IN ('deposit', 'full', 'balance', 'amount')),
    CONSTRAINT payment_checkouts_status_ck CHECK (status IN ('open', 'paid', 'expired', 'cancelled'))
);
CREATE INDEX payment_checkouts_open_ix ON payment_checkouts (expires_at) WHERE status = 'open';

-- 3. The money that moved online (payments and refunds), shown on the booking.
CREATE TABLE booking_payments (
    id                    UUID           PRIMARY KEY,
    booking_id            UUID           NOT NULL REFERENCES bookings (id) ON DELETE CASCADE,
    provider              VARCHAR(20)    NOT NULL,
    kind                  VARCHAR(10)    NOT NULL,
    amount                NUMERIC(12, 2) NOT NULL,
    currency              VARCHAR(3)     NOT NULL,
    stripe_session_id     VARCHAR(255),
    stripe_payment_intent VARCHAR(255),
    stripe_charge_id      VARCHAR(255),
    created_at            TIMESTAMPTZ    NOT NULL,
    CONSTRAINT booking_payments_kind_ck CHECK (kind IN ('payment', 'refund')),
    CONSTRAINT booking_payments_amount_ck CHECK (amount >= 0)
);
CREATE INDEX booking_payments_booking_ix ON booking_payments (booking_id, created_at);

-- 4. Every Stripe event once (webhook idempotency).
CREATE TABLE stripe_events (
    id          VARCHAR(255) PRIMARY KEY,
    type        VARCHAR(100) NOT NULL,
    received_at TIMESTAMPTZ  NOT NULL
);

-- 5. Settings: the form settings get the payment section (off, no default deposit, 30 minutes to pay); the
--    existing transfer settings keep no deposit (none); a later save without it = default.
UPDATE form_settings
SET settings = jsonb_set(settings || '{"version": 3}'::jsonb, '{payment}',
        '{"onlineEnabled": false, "defaultRule": {"depositType": "none", "depositValue": null, "allowFullPayment": true},
          "timeToPayMinutes": 30}'::jsonb)
WHERE id = 1 AND NOT (settings ? 'payment');
UPDATE transfer_settings
SET settings = jsonb_set(settings, '{rules,payment}',
        '{"depositType": "none", "depositValue": null, "allowFullPayment": true}'::jsonb)
WHERE id = 1 AND NOT (settings -> 'rules' ? 'payment');
