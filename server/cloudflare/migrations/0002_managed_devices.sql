CREATE TABLE IF NOT EXISTS managed_devices (
    device_id TEXT PRIMARY KEY,
    token_digest TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL,
    workspace_id TEXT,
    role TEXT,
    revoked_at INTEGER,
    CHECK (
        (workspace_id IS NULL AND role IS NULL)
        OR (workspace_id IS NOT NULL AND role IS NOT NULL AND role IN ('sender', 'reader'))
    )
);
CREATE INDEX IF NOT EXISTS managed_devices_pending
    ON managed_devices (created_at)
    WHERE role IS NULL AND revoked_at IS NULL;
