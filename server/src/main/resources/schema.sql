CREATE TABLE IF NOT EXISTS outings (
 id VARCHAR(36) PRIMARY KEY, owner_id VARCHAR(64) NOT NULL, created BIGINT NOT NULL,
 phase VARCHAR(12) NOT NULL, request TEXT NOT NULL, result TEXT, lease BIGINT NOT NULL DEFAULT 0,
 attempts INTEGER NOT NULL DEFAULT 0, share_key VARCHAR(48) UNIQUE, expires BIGINT, reaction INTEGER DEFAULT 0
);
CREATE INDEX IF NOT EXISTS by_owner ON outings(owner_id, created);
CREATE INDEX IF NOT EXISTS pending ON outings(phase, lease);
CREATE TABLE IF NOT EXISTS provider_usage (
 provider VARCHAR(16) NOT NULL, usage_day VARCHAR(10) NOT NULL, consumed INTEGER NOT NULL,
 PRIMARY KEY(provider, usage_day)
);
