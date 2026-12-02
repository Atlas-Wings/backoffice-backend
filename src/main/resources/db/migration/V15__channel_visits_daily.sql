-- Channel stats (Module 2): visits and requests per channel, per day (Africa/Casablanca),
-- optionally per brand. Nothing writes here yet: the booking forms will (Module 4).
CREATE TABLE channel_visits_daily (
    channel_id UUID    NOT NULL REFERENCES channels (id) ON DELETE CASCADE,
    -- Null: visits not tied to one brand.
    brand_id   UUID    REFERENCES brands (id) ON DELETE CASCADE,
    day        DATE    NOT NULL,
    visits     INTEGER NOT NULL DEFAULT 0,
    requests   INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT channel_visits_daily_counts_ck CHECK (visits >= 0 AND requests >= 0)
);

-- One row per channel, brand (or none) and day.
CREATE UNIQUE INDEX channel_visits_daily_uk
    ON channel_visits_daily (channel_id, COALESCE(brand_id, '00000000-0000-0000-0000-000000000000'::uuid), day);

CREATE INDEX channel_visits_daily_day_idx ON channel_visits_daily (day);
