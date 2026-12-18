package io.github.stoicmonkie.campuswari.post.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * {@code POST /api/posts}. Only {@code content} and an optional {@code imageUploadId} (a READY upload of purpose
 * POST_IMAGE that the caller owns; see {@code /api/uploads}) can be sent. There is no author, status, counter or
 * timestamp field, and unknown JSON fields are rejected, so a client cannot post as someone else or
 * set its own like count (mass assignment).
 *
 * <p>The size here is only a coarse guard against huge payloads (it counts UTF-16 units, so 2000
 * emoji fit). The real limit, 1 to 2000 characters after cleaning, is enforced in {@code PostService}.
 */
public record CreatePostRequest(@NotNull @Size(max = 8000) String content, UUID imageUploadId) {

    /** A text-only post. */
    public CreatePostRequest(String content) {
        this(content, null);
    }
}
