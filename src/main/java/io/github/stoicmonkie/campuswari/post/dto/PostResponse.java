package io.github.stoicmonkie.campuswari.post.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * A post as clients see it. {@code likedByMe} is about the caller, so the same post can be
 * {@code true} for one reader and {@code false} for another. {@code imageUrl} is absent when the post has no image.
 */
public record PostResponse(
        UUID id,
        AuthorResponse author,
        String content,
        String imageUrl,
        int likeCount,
        int commentCount,
        boolean likedByMe,
        Instant createdAt) {
}
