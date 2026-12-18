package io.github.stoicmonkie.campuswari.comment.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * {@code POST /api/posts/{postId}/comments}. Only {@code content} can be sent. The post comes from the
 * URL and the author from the token; there is no author, post, status or timestamp field, and unknown
 * JSON fields are rejected, so a client cannot comment as someone else (mass assignment).
 *
 * <p>The size here is only a coarse guard against huge payloads (UTF-16 units). The real limit,
 * 1 to 1000 characters after cleaning, is enforced in {@code CommentService}.
 */
public record CreateCommentRequest(@NotNull @Size(max = 4000) String content) {
}
