-- Users & roles (ACC-07..10): display name, FLEET type, invitations, activation.

-- An invited user has no password until they accept the invite.
ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL;
ALTER TABLE users ALTER COLUMN password_changed_at DROP NOT NULL;

ALTER TABLE users ADD COLUMN display_name VARCHAR(100);
UPDATE users SET display_name = CASE WHEN role = 'OWNER' THEN 'Owner' ELSE split_part(email, '@', 1) END;
ALTER TABLE users ALTER COLUMN display_name SET NOT NULL;

ALTER TABLE users ADD COLUMN fleet_type        VARCHAR(10);
ALTER TABLE users ADD COLUMN invited_by        UUID REFERENCES users (id) ON DELETE SET NULL;
ALTER TABLE users ADD COLUMN invited_at        TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN activated_at      TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN email_verified_at TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN last_login_at     TIMESTAMPTZ;

-- Users from before this migration already had a password: they are active.
UPDATE users SET activated_at = created_at;

ALTER TABLE users ADD CONSTRAINT users_fleet_type_ck CHECK (fleet_type IN ('DRIVER', 'CAR'));
-- FLEET users have a fleet type, other roles do not.
ALTER TABLE users ADD CONSTRAINT users_fleet_type_role_ck CHECK ((role = 'FLEET') = (fleet_type IS NOT NULL));
-- An active user always has a password.
ALTER TABLE users ADD CONSTRAINT users_active_password_ck CHECK (activated_at IS NULL OR password_hash IS NOT NULL);

-- One-time invite tokens. Only the SHA-256 hash is stored, never the token itself.
CREATE TABLE invitation_tokens (
    id         UUID        PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT invitation_tokens_hash_uk UNIQUE (token_hash)
);

CREATE INDEX invitation_tokens_user_idx ON invitation_tokens (user_id);
