-- Two-factor login with an authenticator app (ACC-11..14).

-- Set by the OWNER per user: the user must use 2FA.
ALTER TABLE users ADD COLUMN two_factor_required   BOOLEAN NOT NULL DEFAULT FALSE;
-- TOTP secret, encrypted with AES-GCM (APP_TOTP_ENCRYPTION_KEY). Null = 2FA not set up.
ALTER TABLE users ADD COLUMN totp_secret           VARCHAR(255);
-- Secret made by "setup", waiting for the first good code ("confirm").
ALTER TABLE users ADD COLUMN totp_pending_secret   VARCHAR(255);
ALTER TABLE users ADD COLUMN two_factor_enabled_at TIMESTAMPTZ;
-- Last 30-second step used: the same code cannot be used twice.
ALTER TABLE users ADD COLUMN totp_last_step        BIGINT;

ALTER TABLE users ADD CONSTRAINT users_two_factor_ck CHECK ((totp_secret IS NULL) = (two_factor_enabled_at IS NULL));

-- 10 single-use backup codes per user, hashed (Argon2).
CREATE TABLE backup_codes (
    id         UUID         PRIMARY KEY,
    user_id    UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash  VARCHAR(255) NOT NULL,
    used_at    TIMESTAMPTZ,
    created_at TIMESTAMPTZ  NOT NULL
);

CREATE INDEX backup_codes_user_idx ON backup_codes (user_id);
