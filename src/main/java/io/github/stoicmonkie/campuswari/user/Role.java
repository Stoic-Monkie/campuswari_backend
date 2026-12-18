package io.github.stoicmonkie.campuswari.user;

/** Mirrors the {@code users_role_valid} CHECK constraint. The name becomes {@code ROLE_<name>} in security. */
public enum Role {
    STUDENT,
    MODERATOR,
    ADMIN
}
