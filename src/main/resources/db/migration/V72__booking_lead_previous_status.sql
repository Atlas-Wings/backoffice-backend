-- Batch 21 fix (owner, 2026-12-23): a lead converted by a booking that is then cancelled before any payment
-- (payment failed, the pay time ran out, the client left Stripe) goes back to the status it had before.
ALTER TABLE booking_leads ADD COLUMN previous_status VARCHAR(20);
