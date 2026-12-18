package io.github.stoicmonkie.campuswari.comment;

import java.time.Instant;
import java.util.UUID;

/** One comment as read from the database, joined with its author's public fields. Internal. */
record CommentView(
        UUID id,
        UUID postId,
        UUID authorId,
        String authorUsername,
        String authorDisplayName,
        String authorAvatarUrl,
        String content,
        Instant createdAt) {
}
