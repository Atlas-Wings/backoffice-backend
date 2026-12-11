-- Permissions module (owner, 2026-12-10): what each MANAGER may do, one row per permission key
-- (PermissionCatalog). OWNER always has every key and FLEET none, so they have no rows.
CREATE TABLE user_permissions (
    user_id        UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    permission_key VARCHAR(60)  NOT NULL,
    CONSTRAINT user_permissions_pk PRIMARY KEY (user_id, permission_key)
);

-- Day one: every manager (invited ones too) keeps exactly what managers could do before:
-- Dashboard, Calendar, Bookings and Products, every action. Same list as PermissionCatalog.MANAGER_DEFAULTS.
INSERT INTO user_permissions (user_id, permission_key)
SELECT u.id, k.permission_key
FROM users u
CROSS JOIN (VALUES ('dashboard.view'),
                   ('calendar.view'), ('calendar.stop'), ('calendar.price'), ('calendar.rules.remove'),
                   ('bookings.view'), ('bookings.create'), ('bookings.edit'), ('bookings.cancel'),
                   ('bookings.assign'), ('bookings.export'),
                   ('products.view'), ('products.create'), ('products.edit'), ('products.toggle'),
                   ('products.delete')) AS k (permission_key)
WHERE u.role = 'MANAGER';
