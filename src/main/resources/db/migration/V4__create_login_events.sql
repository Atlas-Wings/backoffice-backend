-- Login history of known users (the action log screen comes later).
-- Unknown emails are not recorded: people sometimes type a password in the email field.
CREATE TABLE login_events (
    id         UUID         PRIMARY KEY,
    user_id    UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    event      VARCHAR(30)  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    ip         VARCHAR(45),
    user_agent VARCHAR(512),
    CONSTRAINT login_events_event_ck CHECK (event IN ('LOGIN_SUCCESS', 'LOGIN_FAILED', 'ACCOUNT_LOCKED',
        'LOGIN_BLOCKED', 'LOGOUT', 'LOGOUT_ALL', 'PASSWORD_RESET_REQUESTED', 'PASSWORD_RESET'))
);

CREATE INDEX login_events_user_created_idx ON login_events (user_id, created_at);
