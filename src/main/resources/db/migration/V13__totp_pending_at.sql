-- When the 2FA setup secret was made: it must be confirmed within app.two-factor.pending-timeout.
-- Setups already waiting have no time: they count as expired (the user just starts setup again).
ALTER TABLE users ADD COLUMN totp_pending_at TIMESTAMPTZ;
