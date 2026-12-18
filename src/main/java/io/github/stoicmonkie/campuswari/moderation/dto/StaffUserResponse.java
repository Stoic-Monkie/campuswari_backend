package io.github.stoicmonkie.campuswari.moderation.dto;

import java.time.Instant;
import java.util.UUID;

/** An account as admins see it in the users listing. No email, no password or token data. */
public record StaffUserResponse(
        UUID id,
        String username,
        String displayName,
        String avatarUrl,
        String role,
        String status,
        Instant createdAt) {
}
