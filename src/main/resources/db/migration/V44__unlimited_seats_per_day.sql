-- Update 3: seats per day may be unlimited (null). Options keep it in options.capacity.seatsPerDay;
-- the product-level copy (passed through) may be null too. Existing values stay.
ALTER TABLE products ALTER COLUMN seats_per_day DROP NOT NULL;
