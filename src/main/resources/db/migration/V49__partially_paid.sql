-- Batch 8 (owner, 2026-12-14): amount_paid is the truth; the payment status is derived from it, with a new
-- status PARTIALLY_PAID ("Partly paid"). Existing bookings are recomputed; each changed one gets an action log
-- entry (SYSTEM, BOOKING_PAYMENT_CHANGED).
ALTER TABLE bookings DROP CONSTRAINT bookings_payment_status_ck;
ALTER TABLE bookings ALTER COLUMN payment_status TYPE VARCHAR(16);
ALTER TABLE bookings ADD CONSTRAINT bookings_payment_status_ck
    CHECK (payment_status IN ('UNPAID', 'DEPOSIT_PAID', 'PARTIALLY_PAID', 'FULLY_PAID'));

WITH derived AS (
    SELECT id, payment_status AS old_status,
           CASE WHEN amount_paid <= 0 THEN 'UNPAID'
                WHEN amount_paid >= total THEN 'FULLY_PAID'
                WHEN amount_paid = deposit_due THEN 'DEPOSIT_PAID'
                ELSE 'PARTIALLY_PAID' END AS new_status
    FROM bookings
),
changed AS (
    UPDATE bookings b SET payment_status = d.new_status
    FROM derived d
    WHERE b.id = d.id AND d.new_status <> d.old_status
    RETURNING b.id, d.old_status, d.new_status
)
INSERT INTO audit_log (created_at, actor_type, action, category, target_type, target_id, old_value, new_value)
SELECT now(), 'SYSTEM', 'BOOKING_PAYMENT_CHANGED', 'OPERATIONS', 'BOOKING', id::text,
       jsonb_build_object('paymentStatus', old_status, 'reason', 'V49 recomputed from amountPaid'),
       jsonb_build_object('paymentStatus', new_status)
FROM changed;
