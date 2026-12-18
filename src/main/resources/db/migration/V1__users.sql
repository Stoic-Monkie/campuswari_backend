-- V1: users + shared helpers
-- gen_random_uuid() is built in since PostgreSQL 13 (no extension needed).

CREATE FUNCTION set_updated_at() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    NEW.updated_at = now();
    RETURN NEW;
END;
$$;

CREATE TABLE users
(
    id                    uuid PRIMARY KEY     DEFAULT gen_random_uuid(),

    -- The application MUST lowercase email and username before insert.
    -- The CHECK constraints make the database enforce it too.
    email                 text        NOT NULL,
    username              text        NOT NULL,
    display_name          text        NOT NULL,
    password_hash         text        NOT NULL,   -- BCrypt/Argon2 output, never plaintext

    bio                   text,
    avatar_url            text,

    role                  text        NOT NULL DEFAULT 'STUDENT',
    status                text        NOT NULL DEFAULT 'ACTIVE',

    email_verified_at     timestamptz,

    -- brute-force protection
    failed_login_attempts integer     NOT NULL DEFAULT 0,
    locked_until          timestamptz,
    last_login_at         timestamptz,

    -- tokens issued before this instant are rejected (logout-all, password change)
    password_changed_at   timestamptz NOT NULL DEFAULT now(),

    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT users_email_key UNIQUE (email),
    CONSTRAINT users_username_key UNIQUE (username),

    CONSTRAINT users_email_format CHECK (email = lower(email) AND length(email) <= 254 AND position('@' IN email) > 1),
    CONSTRAINT users_username_format CHECK (username ~ '^[a-z0-9_]{3,30}$'),
    CONSTRAINT users_display_name_len CHECK (length(btrim(display_name)) BETWEEN 1 AND 60),
    CONSTRAINT users_bio_len CHECK (bio IS NULL OR length(bio) <= 300),
    CONSTRAINT users_role_valid CHECK (role IN ('STUDENT', 'MODERATOR', 'ADMIN')),
    CONSTRAINT users_status_valid CHECK (status IN ('ACTIVE', 'SUSPENDED', 'DELETED')),
    CONSTRAINT users_failed_attempts_nonneg CHECK (failed_login_attempts >= 0)
);

CREATE TRIGGER trg_users_updated_at
    BEFORE UPDATE
    ON users
    FOR EACH ROW
EXECUTE FUNCTION set_updated_at();
