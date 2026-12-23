-- V70 (owner, 2026-12-23): on the booking form the client may choose "Decide later" for the pickup (sends the place
-- on WhatsApp at least 24 h before). Cleared when staff set a pickup address or zone.
ALTER TABLE bookings ADD COLUMN pickup_later BOOLEAN NOT NULL DEFAULT false;
CREATE INDEX bookings_pickup_later_idx ON bookings (trip_date) WHERE pickup_later;
