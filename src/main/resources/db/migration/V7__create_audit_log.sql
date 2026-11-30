-- Action log (ACC-17..22): one append-only table for every module.
-- No foreign keys on purpose: a row must never change, even when a pending invite is removed.

CREATE TABLE audit_log (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    created_at  TIMESTAMPTZ  NOT NULL,
    -- USER (actor_id set) or SYSTEM (actor_id null).
    actor_type  VARCHAR(10)  NOT NULL,
    actor_id    UUID,
    -- Email of the actor at that time (users can change later).
    actor_email VARCHAR(320),
    action      VARCHAR(60)  NOT NULL,
    category    VARCHAR(20)  NOT NULL,
    target_type VARCHAR(40),
    target_id   VARCHAR(64),
    old_value   JSONB,
    new_value   JSONB,
    -- First X-Forwarded-For address (can be spoofed until the backend is hidden), and the direct peer.
    client_ip   VARCHAR(45),
    peer_ip     VARCHAR(45),
    user_agent  VARCHAR(512),
    CONSTRAINT audit_log_actor_ck CHECK ((actor_type = 'USER' AND actor_id IS NOT NULL)
        OR (actor_type = 'SYSTEM' AND actor_id IS NULL)),
    CONSTRAINT audit_log_category_ck CHECK (category IN ('ACCESS', 'USERS', 'OPERATIONS', 'CONFIG'))
);

CREATE INDEX audit_log_created_idx ON audit_log (created_at DESC);
CREATE INDEX audit_log_actor_idx ON audit_log (actor_id, created_at DESC);
CREATE INDEX audit_log_target_idx ON audit_log (target_type, target_id, created_at DESC);
CREATE INDEX audit_log_category_idx ON audit_log (category, created_at DESC);

-- ACC-20: read-only for everyone, also at the database level.
CREATE FUNCTION audit_log_read_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only: % is not allowed', TG_OP;
END;
$$;

CREATE TRIGGER audit_log_no_update_delete
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_read_only();

CREATE TRIGGER audit_log_no_truncate
    BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_read_only();

-- Move the login history (2.1) into the action log, then drop the old table.
INSERT INTO audit_log (created_at, actor_type, actor_id, actor_email, action, category, target_type, target_id,
                       client_ip, peer_ip, user_agent)
SELECT e.created_at, 'USER', e.user_id, u.email, e.event, 'ACCESS', 'USER', e.user_id::text, e.ip, e.ip, e.user_agent
FROM login_events e
LEFT JOIN users u ON u.id = e.user_id
ORDER BY e.created_at;

DROP TABLE login_events;
