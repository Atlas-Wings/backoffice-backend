-- Batch 9 (owner, 2026-12-14): the forms are a real table with a URL. Two forms: booking and transfer.
-- circuit and day-trip are removed; their categories move to booking. Main categories must have a form;
-- a sub-category may have its own or none (= same as its main category). Every moved category is logged.
ALTER TABLE booking_forms ADD COLUMN url VARCHAR(200);

INSERT INTO booking_forms (key, name, description, active, position, url)
VALUES ('booking', 'Booking form', 'Tours, day trips, circuits and more.', TRUE, 1, 'https://book.atlaswings.ma')
ON CONFLICT (key) DO NOTHING;
UPDATE booking_forms SET url = 'https://transfer.atlaswings.ma', position = 2 WHERE key = 'transfer';

-- Categories: circuit / day-trip / unknown keys / main categories without a form -> booking;
-- a sub-category with an unknown key -> none (same as its main category).
WITH moved AS (
    SELECT c.id, c.booking_form_key AS old_key,
           CASE WHEN c.booking_form_key IN ('circuit', 'day-trip') THEN 'booking'
                WHEN c.parent_id IS NULL AND (c.booking_form_key IS NULL
                     OR c.booking_form_key NOT IN (SELECT key FROM booking_forms)) THEN 'booking'
                WHEN c.parent_id IS NOT NULL AND c.booking_form_key IS NOT NULL
                     AND c.booking_form_key NOT IN (SELECT key FROM booking_forms) THEN NULL
                ELSE c.booking_form_key END AS new_key
    FROM categories c
),
changed AS (
    UPDATE categories c SET booking_form_key = m.new_key
    FROM moved m
    WHERE c.id = m.id AND m.new_key IS DISTINCT FROM m.old_key
    RETURNING c.id, m.old_key, m.new_key
)
INSERT INTO audit_log (created_at, actor_type, action, category, target_type, target_id, old_value, new_value)
SELECT now(), 'SYSTEM', 'CATEGORY_UPDATED', 'CONFIG', 'CATEGORY', id::text,
       jsonb_build_object('bookingFormKey', old_key, 'reason', 'V50 forms are booking and transfer'),
       jsonb_build_object('bookingFormKey', new_key)
FROM changed;

DELETE FROM booking_forms WHERE key IN ('circuit', 'day-trip');

-- A category may only point to an existing form (a form in use can't be deleted).
ALTER TABLE categories ADD CONSTRAINT categories_booking_form_fk
    FOREIGN KEY (booking_form_key) REFERENCES booking_forms (key);
