-- A booking keeps a copy of its option's guide and drop-off (like pickup_zone, V31). Copies, not links.
-- guide: {type, languages, otherLanguage, included, price} when the option has a guide that is included or
-- that the customer added (price per booking, part of total); null = none.
-- dropoff: {mode, place, address} when the option has a drop-off; null = none.
ALTER TABLE bookings ADD COLUMN guide JSONB;
ALTER TABLE bookings ADD COLUMN dropoff JSONB;
