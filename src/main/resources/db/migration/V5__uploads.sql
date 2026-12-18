-- V5: image uploads (Patch 10)
-- A row is one upload slot. The client uploads the raw file to a private "incoming" bucket; the server then
-- validates and re-encodes it into the public bucket (status READY), and finally a post or an avatar claims it
-- exactly once (status ATTACHED). Nothing user-controlled is ever used as an object key.

CREATE TABLE uploads
(
    id                    uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    owner_id              uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose               text        NOT NULL,
    status                text        NOT NULL DEFAULT 'PENDING',

    declared_content_type text        NOT NULL,
    declared_size         bigint      NOT NULL,
    incoming_key          text        NOT NULL,   -- where the raw file goes (private bucket)

    -- filled in when the server has validated and re-encoded the image
    public_key            text,                   -- object key in the public bucket
    width                 integer,
    height                integer,
    size_bytes            bigint,

    expires_at            timestamptz NOT NULL,   -- the client must finish uploading before this
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT uploads_purpose_valid CHECK (purpose IN ('POST_IMAGE', 'AVATAR')),
    CONSTRAINT uploads_status_valid CHECK (status IN ('PENDING', 'READY', 'ATTACHED', 'REJECTED')),
    CONSTRAINT uploads_type_valid CHECK (declared_content_type IN ('image/jpeg', 'image/png')),
    CONSTRAINT uploads_declared_size_positive CHECK (declared_size > 0),
    CONSTRAINT uploads_incoming_key_key UNIQUE (incoming_key),
    CONSTRAINT uploads_public_key_key UNIQUE (public_key),
    -- a usable upload always has its public object
    CONSTRAINT uploads_ready_has_key CHECK (status NOT IN ('READY', 'ATTACHED') OR public_key IS NOT NULL)
);

CREATE INDEX idx_uploads_owner ON uploads (owner_id, created_at DESC);
-- for the cleanup job of Patch 11: abandoned slots, oldest first
CREATE INDEX idx_uploads_pending_expiry ON uploads (expires_at) WHERE status = 'PENDING';

CREATE TRIGGER trg_uploads_updated_at
    BEFORE UPDATE
    ON uploads
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();
