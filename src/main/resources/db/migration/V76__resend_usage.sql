-- Settings › Integrations, Resend card (batch 24): "N emails left". Resend has no usage API; its send responses carry
-- the USED counts (x-resend-monthly-quota; x-resend-daily-quota on the free plan only). The owner sets the plan's
-- limits here (free plan: 100 a day, 3000 a month; paid plans have no daily limit = NULL). One row.
CREATE TABLE resend_usage (
    id             SMALLINT     PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    daily_limit    INTEGER      CHECK (daily_limit > 0),
    monthly_limit  INTEGER      NOT NULL CHECK (monthly_limit > 0),
    -- The counts of the last send that had the headers, and when (UTC day / month decide if they still count).
    daily_used     INTEGER,
    monthly_used   INTEGER,
    used_at        TIMESTAMPTZ,
    -- A send refused with 429 daily_quota_exceeded / monthly_quota_exceeded, and when.
    quota_reached  VARCHAR(7)   CHECK (quota_reached IN ('daily', 'monthly')),
    quota_at       TIMESTAMPTZ,
    updated_at     TIMESTAMPTZ,
    updated_by     UUID         REFERENCES users (id) ON DELETE SET NULL
);
INSERT INTO resend_usage (id, daily_limit, monthly_limit) VALUES (1, 100, 3000);
