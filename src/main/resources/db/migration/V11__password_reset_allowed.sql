-- Set by the OWNER per user: false = "forgot password" sends no reset email to this user
-- (the public answer stays the same). Existing users keep it on.
ALTER TABLE users ADD COLUMN password_reset_allowed BOOLEAN NOT NULL DEFAULT TRUE;
