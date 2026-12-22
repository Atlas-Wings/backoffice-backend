-- Batch 13: drop-off zones by radius (like pickup radius). A booking keeps a copy of where it is dropped off:
-- {mode, lat, lng, placeId, zone (the address given), ringKm, price}, like pickup_zone (V31). The ring price is per
-- booking and part of bookings.total. Option data does not change (dropoff.mode "radius" is new).
ALTER TABLE bookings ADD COLUMN dropoff_zone JSONB;
