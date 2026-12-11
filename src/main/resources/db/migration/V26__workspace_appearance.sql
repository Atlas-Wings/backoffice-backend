-- Settings > General is OWNER only (owner, 2026-12-11): one appearance for the whole workspace, the same
-- for every user. Same JSON as users.preferences (AppearancePreferences). Seeded from the OWNER's own
-- settings, so the owner's current look is kept. users.preferences stays (deprecated, not deleted).
ALTER TABLE workspace_settings ADD COLUMN appearance JSONB NOT NULL DEFAULT '{}';

UPDATE workspace_settings
SET appearance = coalesce((SELECT u.preferences FROM users u WHERE u.role = 'OWNER'
                           ORDER BY u.created_at, u.id LIMIT 1), '{}')
WHERE id = 1;
