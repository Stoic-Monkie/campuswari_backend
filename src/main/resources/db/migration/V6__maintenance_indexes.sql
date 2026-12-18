-- V6: indexes for the scheduled cleanup jobs (Patch 11a). Indexes only, no data or table changes.

-- audit log pruning deletes by age
CREATE INDEX idx_audit_log_created ON audit_log (created_at);

-- stale unverified accounts: a tiny partial index (verified users are not in it)
CREATE INDEX idx_users_unverified_created ON users (created_at) WHERE email_verified_at IS NULL;

-- upload cleanup looks up rows by state and age
CREATE INDEX idx_uploads_status_updated ON uploads (status, updated_at);
