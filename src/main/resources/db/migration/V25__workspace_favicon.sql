-- One row of workspace-wide settings (owner, 2026-12-11). First: the workspace favicon, shown in every
-- browser tab and on the login page. The bytes are in the image storage (like product images); this row
-- keeps where, the type and a version that changes on every upload (cache busting).
CREATE TABLE workspace_settings (
    id                   SMALLINT     PRIMARY KEY,
    favicon_key          VARCHAR(200),
    favicon_content_type VARCHAR(20),
    favicon_size_bytes   INTEGER,
    favicon_version      VARCHAR(12),
    updated_at           TIMESTAMPTZ  NOT NULL,
    updated_by           UUID         REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT workspace_settings_one_row_ck CHECK (id = 1),
    CONSTRAINT workspace_settings_favicon_ck CHECK ((favicon_key IS NULL) = (favicon_content_type IS NULL)
        AND (favicon_key IS NULL) = (favicon_version IS NULL))
);

INSERT INTO workspace_settings (id, updated_at) VALUES (1, now());
