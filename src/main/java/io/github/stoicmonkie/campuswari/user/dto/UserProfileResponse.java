package io.github.stoicmonkie.campuswari.user.dto;

import io.github.stoicmonkie.campuswari.user.User;

import java.time.Instant;
import java.util.UUID;

/**
 * What other users may see. No email, role, status or verification state: those are private.
 * The id is included because other endpoints (block, report) refer to users by id.
 */
public record UserProfileResponse(
        UUID id,
        String username,
        String displayName,
        String bio,
        String avatarUrl,
        Instant createdAt) {

    public static UserProfileResponse from(User user) {
        return new UserProfileResponse(
                user.id(),
                user.username(),
                user.displayName(),
                user.bio(),
                user.avatarUrl(),
                user.createdAt());
    }
}
