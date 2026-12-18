package io.github.stoicmonkie.campuswari.post;

import java.time.Instant;
import java.util.UUID;

/**
 * One post as read from the database, joined with its author's public fields and the viewer's
 * like state. Internal: controllers return {@code PostResponse}, never this.
 *
 * <p>The author's email, role, status and password hash are never selected, so they cannot leak
 * even by mistake.
 */
record PostView(
        UUID id,
        UUID authorId,
        String authorUsername,
        String authorDisplayName,
        String authorAvatarUrl,
        String content,
        String imageUrl,
        int likeCount,
        int commentCount,
        boolean likedByMe,
        Instant createdAt) {
}
