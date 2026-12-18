-- V4: moderation (blocks, reports) and audit log

CREATE TABLE user_blocks
(
    blocker_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    blocked_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT user_blocks_not_self CHECK (blocker_id <> blocked_id)
);

CREATE INDEX idx_user_blocks_blocked ON user_blocks (blocked_id);

CREATE TABLE reports
(
    id          uuid PRIMARY KEY     DEFAULT gen_random_uuid(),
    reporter_id uuid        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    target_type text        NOT NULL,
    target_id   uuid        NOT NULL,   -- polymorphic; validated in the service layer
    reason      text        NOT NULL,
    details     text,
    status      text        NOT NULL DEFAULT 'OPEN',
    resolved_by uuid REFERENCES users (id) ON DELETE SET NULL,
    resolved_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT reports_target_type_valid CHECK (target_type IN ('POST', 'COMMENT', 'USER')),
    CONSTRAINT reports_reason_valid CHECK (reason IN ('SPAM', 'HARASSMENT', 'HATE', 'NSFW', 'IMPERSONATION', 'OTHER')),
    CONSTRAINT reports_status_valid CHECK (status IN ('OPEN', 'ACTIONED', 'DISMISSED')),
    CONSTRAINT reports_details_len CHECK (details IS NULL OR length(details) <= 500),
    -- one report per reporter per target
    CONSTRAINT reports_unique_per_reporter UNIQUE (reporter_id, target_type, target_id)
);

CREATE INDEX idx_reports_open ON reports (created_at) WHERE status = 'OPEN';
CREATE INDEX idx_reports_target ON reports (target_type, target_id);

-- Security-relevant events: logins, failures, lockouts, token reuse, moderation actions.
CREATE TABLE audit_log
(
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    uuid REFERENCES users (id) ON DELETE SET NULL,
    event      text        NOT NULL,
    ip_address inet,
    user_agent text,
    metadata   jsonb       NOT NULL DEFAULT '{}'::jsonb,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_audit_log_user ON audit_log (user_id, created_at DESC);
CREATE INDEX idx_audit_log_event ON audit_log (event, created_at DESC);
