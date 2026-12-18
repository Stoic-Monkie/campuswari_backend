package io.github.stoicmonkie.campuswari.moderation.dto;

import io.github.stoicmonkie.campuswari.post.dto.AuthorResponse;

import java.time.Instant;
import java.util.UUID;

/** A comment as staff see it in the "hidden" listing; {@code postId} lets the screen open its post. No email. */
public record StaffCommentResponse(
        UUID id,
        UUID postId,
        AuthorResponse author,
        String authorStatus,
        String content,
        String status,
        Instant createdAt) {
}
