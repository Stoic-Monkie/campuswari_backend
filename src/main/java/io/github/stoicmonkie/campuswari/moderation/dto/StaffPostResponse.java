package io.github.stoicmonkie.campuswari.moderation.dto;

import io.github.stoicmonkie.campuswari.post.dto.AuthorResponse;

import java.time.Instant;
import java.util.UUID;

/**
 * A post as staff see it in the "hidden" listing. {@code authorStatus} is the author's account status
 * (ACTIVE or SUSPENDED), so a screen can offer Suspend or Reinstate without a second call. No email.
 */
public record StaffPostResponse(
        UUID id,
        AuthorResponse author,
        String authorStatus,
        String content,
        String imageUrl,
        String status,
        int likeCount,
        int commentCount,
        Instant createdAt) {
}
