-- Option privacy (design/option-capacity-guide-dropoff, Update 2): private, shared or both. Existing options
-- get null (the editor asks before the next save, which requires it). A booking keeps the option's privacy.
UPDATE products
SET options = (SELECT jsonb_agg(CASE WHEN o ? 'privacy' THEN o ELSE o || '{"privacy": null}' END ORDER BY t.n)
               FROM jsonb_array_elements(options) WITH ORDINALITY AS t(o, n))
WHERE jsonb_array_length(options) > 0;

ALTER TABLE bookings ADD COLUMN option_privacy VARCHAR(7);
ALTER TABLE bookings ADD CONSTRAINT bookings_option_privacy_ck
    CHECK (option_privacy IS NULL OR option_privacy IN ('private', 'shared', 'both'));
