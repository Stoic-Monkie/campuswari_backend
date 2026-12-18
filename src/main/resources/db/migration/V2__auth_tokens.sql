-- V2: auth tokens
-- Store only SHA-256 hashes of tokens. A DB leak must not yield usable tokens.

-- Refresh tokens, rotated on every use. All tokens from one login share a family_id,
-- so reuse of an already-rotated token (theft signal) can revoke the whole family.
CREATE TABLE refresh_tokens
(
    id          uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    user_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    family_id   uuid        NOT NULL,
    token_hash  bytea       NOT NULL,
    expires_at  timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    used_at     timestamptz,          -- set when rotated; presenting it again = reuse
    revoked_at  timestamptz,
    user_agent  text,
    ip_address  inet,

    CONSTRAINT refresh_tokens_hash_key UNIQUE (token_hash),
    CONSTRAINT refresh_tokens_hash_len CHECK (octet_length(token_hash) = 32),
    CONSTRAINT refresh_tokens_expiry CHECK (expires_at > created_at)
);

CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_family ON refresh_tokens (family_id);
CREATE INDEX idx_refresh_tokens_expires ON refresh_tokens (expires_at);

-- One-time tokens: email verification, password reset.
CREATE TABLE one_time_tokens
(
    id          uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    user_id     uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose     text        NOT NULL,
    token_hash  bytea       NOT NULL,
    expires_at  timestamptz NOT NULL,
    consumed_at timestamptz,
    attempts    integer     NOT NULL DEFAULT 0,   -- for short OTP codes: cap guesses
    created_at  timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT one_time_tokens_purpose_valid CHECK (purpose IN ('EMAIL_VERIFY', 'PASSWORD_RESET')),
    CONSTRAINT one_time_tokens_hash_len CHECK (octet_length(token_hash) = 32),
    CONSTRAINT one_time_tokens_attempts_nonneg CHECK (attempts >= 0)
);

CREATE INDEX idx_one_time_tokens_user_purpose ON one_time_tokens (user_id, purpose);
CREATE UNIQUE INDEX uq_one_time_tokens_hash ON one_time_tokens (token_hash);
CREATE INDEX idx_one_time_tokens_expires ON one_time_tokens (expires_at);
