-- Batch 16b (owner, 2026-12-23): how each payment was made. Online: CARD, GOOGLE_PAY, APPLE_PAY, LINK, PAYPAL, OTHER
-- (from Stripe's payment details, with the card brand and last 4 digits); by hand in the back office (provider
-- "manual"): CARD, GOOGLE_PAY, APPLE_PAY, PAYPAL, CASH. Old rows stay null (online = shown as a card).
ALTER TABLE booking_payments ADD COLUMN method VARCHAR(20);
ALTER TABLE booking_payments ADD COLUMN card_brand VARCHAR(20);
ALTER TABLE booking_payments ADD COLUMN last4 VARCHAR(4);
-- The staff user who entered a manual payment (null for online payments).
ALTER TABLE booking_payments ADD COLUMN created_by UUID REFERENCES users (id) ON DELETE SET NULL;
