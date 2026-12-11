-- Pickup zones per option (design/pickup-zones). The zones live in products.options (JSONB, each
-- option gets "pickup"; an option without it = mode "none"). A booking keeps a copy of where it is
-- picked up: {mode, lat, lng, placeId, zone, ringKm, price}. A copy, not a link: zones may change.
-- The pickup price is per booking and is part of bookings.total.
ALTER TABLE bookings ADD COLUMN pickup_zone JSONB;
