package io.github.stoicmonkie.campuswari.comment.dto;

import io.github.stoicmonkie.campuswari.post.dto.AuthorResponse;

import java.time.Instant;
import java.util.UUID;

/** A comment as clients see it. The author is the same public subset used on posts. */
public record CommentResponse(UUID id, UUID postId, AuthorResponse author, String content, Instant createdAt) {
}
