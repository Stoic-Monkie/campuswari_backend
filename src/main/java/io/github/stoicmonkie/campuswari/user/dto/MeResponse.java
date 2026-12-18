package io.github.stoicmonkie.campuswari.user.dto;

import io.github.stoicmonkie.campuswari.user.User;

import java.time.Instant;
import java.util.UUID;

/**
 * The signed-in user's own view of their account. Includes the email address (the owner may see it)
 * but never the password hash, lockout counters, or other server-side fields.
 *
 * <p>Fields are listed explicitly instead of copying from {@link User}, so a new column added to
 * the table can never leak into the API by accident.
 */
public record MeResponse(
        UUID id,
        String email,
        String username,
        String displayName,
        String bio,
        String avatarUrl,
        String role,
        boolean emailVerified,
        Instant createdAt) {

    public static MeResponse from(User user) {
        return new MeResponse(
                user.id(),
                user.email(),
                user.username(),
                user.displayName(),
                user.bio(),
                user.avatarUrl(),
                user.role().name(),
                user.isEmailVerified(),
                user.createdAt());
    }
}
