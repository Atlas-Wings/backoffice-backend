-- Batch 14 (owner, 2026-12-22): the booking form pays on its own page (Stripe Payment Element,
-- design/batch-14/onpage-payment-contract.md). Its payment is a PaymentIntent, kept with the Checkout sessions:
-- kind 'intent', stripe_session_id = the PaymentIntent id (pi_...), no url.
ALTER TABLE payment_checkouts DROP CONSTRAINT payment_checkouts_kind_ck;
ALTER TABLE payment_checkouts ADD CONSTRAINT payment_checkouts_kind_ck CHECK (kind IN ('form', 'link', 'intent'));

-- A repeated request (V59) gets the same PaymentIntent back, never a second one.
ALTER TABLE public_request_claims ADD COLUMN client_secret VARCHAR(500);
ALTER TABLE public_request_claims ADD COLUMN mode VARCHAR(4);
