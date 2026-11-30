-- Back office users and one-time password reset tokens.

CREATE TABLE users (
    id                  UUID         PRIMARY KEY,
    email               VARCHAR(320) NOT NULL,
    password_hash       VARCHAR(255) NOT NULL,
    role                VARCHAR(20)  NOT NULL,
    enabled             BOOLEAN      NOT NULL DEFAULT TRUE,
    -- Wrong passwords in a row. 5 = locked for 15 minutes (locked_until), then back to 0.
    failed_attempts     INT          NOT NULL DEFAULT 0,
    locked_until        TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL,
    password_changed_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT users_email_uk UNIQUE (email),
    CONSTRAINT users_email_lower_ck CHECK (email = lower(email)),
    CONSTRAINT users_role_ck CHECK (role IN ('OWNER', 'MANAGER', 'FLEET')),
    CONSTRAINT users_failed_attempts_ck CHECK (failed_attempts >= 0)
);

-- Only the SHA-256 hash of a token is stored, never the token itself.
CREATE TABLE password_reset_tokens (
    id         UUID        PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT password_reset_tokens_hash_uk UNIQUE (token_hash)
);

CREATE INDEX password_reset_tokens_user_idx ON password_reset_tokens (user_id);
