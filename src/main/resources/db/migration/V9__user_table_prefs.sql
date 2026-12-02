-- Saved table settings per user and table (column order, hidden columns), on every device.
-- The server does not know the columns: only slugs are stored ([a-z0-9-], max 40 chars).
CREATE TABLE user_table_prefs (
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    table_id     VARCHAR(40) NOT NULL,
    column_order JSONB       NOT NULL DEFAULT '[]',
    hidden       JSONB       NOT NULL DEFAULT '[]',
    updated_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, table_id)
);
