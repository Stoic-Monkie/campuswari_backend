-- V3: posts, comments, likes
-- IDs are time-ordered-friendly via created_at; feed pagination uses (created_at, id) keyset.

CREATE TABLE posts
(
    id            uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    author_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    content       text        NOT NULL,
    image_url     text,
    -- denormalised counters, maintained by the application inside the same transaction
    like_count    integer     NOT NULL DEFAULT 0,
    comment_count integer     NOT NULL DEFAULT 0,
    status        text        NOT NULL DEFAULT 'VISIBLE',
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT posts_content_len CHECK (length(btrim(content)) BETWEEN 1 AND 2000),
    CONSTRAINT posts_status_valid CHECK (status IN ('VISIBLE', 'HIDDEN', 'DELETED')),
    CONSTRAINT posts_counts_nonneg CHECK (like_count >= 0 AND comment_count >= 0)
);

-- Keyset pagination: WHERE (created_at, id) < (:cursor_ts, :cursor_id) ORDER BY created_at DESC, id DESC
CREATE INDEX idx_posts_feed ON posts (created_at DESC, id DESC) WHERE status = 'VISIBLE';
CREATE INDEX idx_posts_author ON posts (author_id, created_at DESC, id DESC) WHERE status = 'VISIBLE';

CREATE TRIGGER trg_posts_updated_at
    BEFORE UPDATE
    ON posts
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

CREATE TABLE comments
(
    id         uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    post_id    uuid        NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    author_id  uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    content    text        NOT NULL,
    status     text        NOT NULL DEFAULT 'VISIBLE',
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT comments_content_len CHECK (length(btrim(content)) BETWEEN 1 AND 1000),
    CONSTRAINT comments_status_valid CHECK (status IN ('VISIBLE', 'HIDDEN', 'DELETED'))
);

CREATE INDEX idx_comments_post ON comments (post_id, created_at, id) WHERE status = 'VISIBLE';
CREATE INDEX idx_comments_author ON comments (author_id);

CREATE TRIGGER trg_comments_updated_at
    BEFORE UPDATE
    ON comments
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();

-- Composite PK makes double-likes impossible at the database level.
CREATE TABLE post_likes
(
    post_id    uuid        NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
    user_id    uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (post_id, user_id)
);

CREATE INDEX idx_post_likes_user ON post_likes (user_id);
