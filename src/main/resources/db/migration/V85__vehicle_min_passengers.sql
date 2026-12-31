-- Min passengers on a vehicle class (owner, 2026-12-31): under it, the car is not offered (hub and both forms).
-- Optional: null = no rule. No data change.
ALTER TABLE vehicle_classes ADD COLUMN min_passengers integer NULL;
ALTER TABLE vehicle_classes ADD CONSTRAINT vehicle_classes_min_passengers_check
    CHECK (min_passengers IS NULL OR (min_passengers >= 1 AND (capacity IS NULL OR min_passengers <= capacity)));
