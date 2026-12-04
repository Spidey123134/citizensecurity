CREATE TABLE IF NOT EXISTS access_tokens (
    token_id TEXT PRIMARY KEY,
    workspace_id TEXT NOT NULL,
    token_digest TEXT NOT NULL UNIQUE,
    expires_at INTEGER NOT NULL,
    revoked_at INTEGER
);
CREATE TABLE IF NOT EXISTS reports (
    workspace_id TEXT NOT NULL,
    id TEXT NOT NULL,
    type TEXT NOT NULL,
    priority TEXT NOT NULL,
    description TEXT NOT NULL,
    occurredAtSeconds INTEGER NOT NULL,
    occurredAtNanos INTEGER NOT NULL,
    locationReference TEXT NOT NULL,
    latitude REAL,
    longitude REAL,
    received_at_ns INTEGER NOT NULL,
    PRIMARY KEY (workspace_id, id)
);
CREATE INDEX IF NOT EXISTS reports_recent
    ON reports (workspace_id, received_at_ns DESC, id);
