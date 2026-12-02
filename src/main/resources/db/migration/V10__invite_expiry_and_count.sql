-- Users page: invites are rows of the users table, with an expiry and a send count.
-- invite_expires_at: when the current invite link stops working (same as its token).
-- invite_sent_count: how many times the invite was sent (first + resends).
ALTER TABLE users ADD COLUMN invite_expires_at TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN invite_sent_count INTEGER NOT NULL DEFAULT 0;

-- Existing pending invites: expiry of their current link (or 7 days after the last send).
UPDATE users u
SET invite_expires_at = COALESCE((SELECT max(t.expires_at) FROM invitation_tokens t WHERE t.user_id = u.id),
                                 u.invited_at + INTERVAL '7 days')
WHERE u.activated_at IS NULL AND u.invited_at IS NOT NULL;

-- Everyone who was invited: the first send + every resend in the action log.
UPDATE users u
SET invite_sent_count = 1 + (SELECT count(*) FROM audit_log a
                             WHERE a.action = 'INVITE_RESENT' AND a.target_type = 'USER'
                               AND a.target_id = u.id::text)
WHERE u.invited_at IS NOT NULL;
