-- V7: indexes for the staff listings (Patch 14). Indexes only, no data or table changes.

-- Hidden content is rare, so these partial indexes stay tiny. They serve
-- WHERE status = 'HIDDEN' ORDER BY created_at DESC, id DESC (keyset paging).
CREATE INDEX idx_posts_hidden ON posts (created_at DESC, id DESC) WHERE status = 'HIDDEN';
CREATE INDEX idx_comments_hidden ON comments (created_at DESC, id DESC) WHERE status = 'HIDDEN';

-- The admin users listing, newest account first, per status.
CREATE INDEX idx_users_suspended ON users (created_at DESC, id DESC) WHERE status = 'SUSPENDED';
CREATE INDEX idx_users_active_created ON users (created_at DESC, id DESC) WHERE status = 'ACTIVE';

-- Username prefix search (LIKE 'abc%'). The UNIQUE index from V1 uses the database's default collation, which
-- cannot serve a prefix match unless the collation is "C"; text_pattern_ops can, whatever the collation.
CREATE INDEX idx_users_username_prefix ON users (username text_pattern_ops);
