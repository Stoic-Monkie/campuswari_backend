package io.github.stoicmonkie.campuswari.moderation;

import java.time.Instant;
import java.util.UUID;

/** One row of "people I blocked": the public subset of the user, plus when. */
record BlockedUserView(UUID id, String username, String displayName, String avatarUrl, Instant blockedAt) {
}
