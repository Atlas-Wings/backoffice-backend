-- Appearance settings per user (Settings > General), so they follow the user on every device.
-- Only known keys are written (checked in AppearancePreferences); '{}' = all defaults.
ALTER TABLE users ADD COLUMN preferences JSONB NOT NULL DEFAULT '{}';
