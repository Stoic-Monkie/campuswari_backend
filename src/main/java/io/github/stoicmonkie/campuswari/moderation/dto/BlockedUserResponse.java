package io.github.stoicmonkie.campuswari.moderation.dto;

import java.time.Instant;
import java.util.UUID;

/** A person the caller blocked: the same public subset as an author, plus when. No email, role or status. */
public record BlockedUserResponse(UUID id, String username, String displayName, String avatarUrl, Instant blockedAt) {
}
