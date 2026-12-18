package io.github.stoicmonkie.campuswari.user;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the {@code users} table. Internal to the server: it carries the password hash and
 * security counters, so it must <b>never</b> be returned from a controller. Map it to a DTO
 * ({@code MeResponse}, {@code UserProfileResponse}) instead.
 *
 * <p>{@link #toString()} is overridden on purpose. A record's default {@code toString} prints every
 * field, which would put the password hash and email address in any log line that mentions a user.
 */
public record User(
        UUID id,
        String email,
        String username,
        String displayName,
        String passwordHash,
        String bio,
        String avatarUrl,
        Role role,
        UserStatus status,
        Instant emailVerifiedAt,
        int failedLoginAttempts,
        Instant lockedUntil,
        Instant lastLoginAt,
        Instant passwordChangedAt,
        Instant createdAt,
        Instant updatedAt) {

    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }

    public boolean isEmailVerified() {
        return emailVerifiedAt != null;
    }

    @Override
    public String toString() {
        return "User[id=" + id + ", username=" + username + ", role=" + role + ", status=" + status + "]";
    }
}
