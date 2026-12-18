package io.github.stoicmonkie.campuswari.user;

/** Mirrors the {@code users_status_valid} CHECK constraint. Only ACTIVE users can use the API. */
public enum UserStatus {
    ACTIVE,
    SUSPENDED,
    DELETED
}
