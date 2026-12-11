-- The favicon bytes live in the database now (owner, 2026-12-11), like the brand logos: backups and restores
-- include them. favicon_key is only read once more, by the startup step that moves an old file into
-- favicon_bytes (FaviconFileMigration); after it, favicon_key is always NULL.
ALTER TABLE workspace_settings ADD COLUMN favicon_bytes BYTEA;

ALTER TABLE workspace_settings DROP CONSTRAINT workspace_settings_favicon_ck;
ALTER TABLE workspace_settings ADD CONSTRAINT workspace_settings_favicon_ck CHECK (
    (favicon_content_type IS NULL) = (favicon_version IS NULL)
    -- A favicon is its bytes (new) or, until the startup step ran, a file key (old).
    AND (favicon_content_type IS NULL) = (favicon_bytes IS NULL AND favicon_key IS NULL)
    AND (favicon_bytes IS NULL OR octet_length(favicon_bytes) <= 524288));
