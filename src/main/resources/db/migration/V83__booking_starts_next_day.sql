-- Option times (owner, 2026-12-30), kept on the booking as made, so a later schedule edit never changes it:
-- starts_next_day: a repeating window past midnight (18:00-03:00) makes starts after midnight (01:00) that belong to
--   the evening's day; trip_date stays the starting day. Old bookings: false.
-- schedule_mode: the option's mode when booked (fixed, repeating, open, none). Old bookings: NULL.
-- schedule_windows: for "open", the windows of that moment ([{"from","to"}]); else NULL.
ALTER TABLE bookings ADD COLUMN starts_next_day BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bookings ADD COLUMN schedule_mode VARCHAR(12)
    CONSTRAINT bookings_schedule_mode_ck CHECK (schedule_mode IN ('fixed', 'repeating', 'open', 'none'));
ALTER TABLE bookings ADD COLUMN schedule_windows JSONB;
