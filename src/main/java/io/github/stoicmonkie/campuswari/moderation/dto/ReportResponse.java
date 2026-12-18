package io.github.stoicmonkie.campuswari.moderation.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * The staff view of a report. {@code targetPreview} is the first 200 characters of the post or comment, or the
 * username for a user report; {@code targetStatus} is the target's current status (a post or comment may already
 * be HIDDEN or DELETED, a user SUSPENDED), or null if the target no longer exists.
 *
 * <p>The four {@code target*} fields (Patch 14) say who and where the target is, so a screen can open the post of
 * a reported comment or act on the author. They are ids and a public username only, and all four are null when the
 * target row no longer exists:
 * <ul>
 *   <li>{@code targetPostId}: the post itself (POST report), the comment's post (COMMENT), null for a USER report;</li>
 *   <li>{@code targetAuthorId} / {@code targetAuthorUsername} / {@code targetAuthorStatus}: the post's or comment's
 *       author, or the reported person themselves (USER). The status is ACTIVE or SUSPENDED.</li>
 * </ul>
 */
public record ReportResponse(
        UUID id,
        UUID reporterId,
        String reporterUsername,
        String targetType,
        UUID targetId,
        String reason,
        String details,
        String status,
        String targetStatus,
        String targetPreview,
        Instant createdAt,
        UUID resolvedBy,
        Instant resolvedAt,
        UUID targetPostId,
        UUID targetAuthorId,
        String targetAuthorUsername,
        String targetAuthorStatus) {
}
