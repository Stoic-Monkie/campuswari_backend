package io.github.stoicmonkie.campuswari.comment;

import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.moderation.BlockFilter;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * All SQL for the {@code comments} table (named parameters only, never concatenated values).
 *
 * <p>Same keyset idea as the feed, but <b>oldest first</b>: the next page is the rows strictly
 * <i>after</i> the last one seen, {@code (created_at, id) > (:ts, :id)}, which {@code idx_comments_post}
 * ({@code post_id, created_at, id}) serves directly. A reader sees only {@code VISIBLE} comments by
 * {@code ACTIVE} authors. Comments by anyone with a block (either direction) against the viewer are left out.
 *
 * <p>This class never touches {@code posts.comment_count}: the counter belongs to the post feature
 * and is changed through {@code PostService}, inside the same transaction.
 */
@Repository
class CommentRepository {

    private static final String SELECT = """
            SELECT c.id, c.post_id, c.author_id, u.username, u.display_name, u.avatar_url, c.content, c.created_at
            FROM comments c
            JOIN users u ON u.id = c.author_id
            """;

    private static final String LIVE = "c.status = 'VISIBLE' AND u.status = 'ACTIVE'";
    /** Live, and no block in either direction between the viewer (:viewerId) and the comment's author. */
    private static final String READABLE = LIVE + " AND " + BlockFilter.between("c.author_id", ":viewerId");
    private static final String OLDEST_FIRST = " ORDER BY c.created_at ASC, c.id ASC LIMIT :limit";

    private static final RowMapper<CommentView> MAPPER = (rs, rowNum) -> new CommentView(
            rs.getObject("id", UUID.class),
            rs.getObject("post_id", UUID.class),
            rs.getObject("author_id", UUID.class),
            rs.getString("username"),
            rs.getString("display_name"),
            rs.getString("avatar_url"),
            rs.getString("content"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    CommentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the new comment's id */
    UUID insert(UUID postId, UUID authorId, String content) {
        return jdbc.sql("""
                        INSERT INTO comments (post_id, author_id, content)
                        VALUES (:postId, :authorId, :content) RETURNING id""")
                .param("postId", postId)
                .param("authorId", authorId)
                .param("content", content)
                .query(UUID.class)
                .single();
    }

    Optional<CommentView> findVisible(UUID commentId) {
        return jdbc.sql(SELECT + "WHERE c.id = :commentId AND " + LIVE)
                .param("commentId", commentId)
                .query(MAPPER)
                .optional();
    }

    /** Up to {@code limit} live comments on a post, oldest first, strictly after {@code after} when given. */
    List<CommentView> forPost(UUID viewerId, UUID postId, Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(SELECT + "WHERE c.post_id = :postId AND " + READABLE + OLDEST_FIRST)
                    .param("viewerId", viewerId)
                    .param("postId", postId)
                    .param("limit", limit)
                    .query(MAPPER)
                    .list();
        }
        return jdbc.sql(SELECT + "WHERE c.post_id = :postId AND " + READABLE
                        + " AND (c.created_at, c.id) > (:afterTs, :afterId)" + OLDEST_FIRST)
                .param("viewerId", viewerId)
                .param("postId", postId)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(MAPPER)
                .list();
    }

    /**
     * What the delete check needs, with no filtering (the service decides who may know what), and with
     * a row lock: two simultaneous deletes of the same comment take turns, so only the first one sees
     * a live comment and only it takes a number off the post's counter.
     */
    Optional<Ownership> lockOwnership(UUID commentId) {
        return jdbc.sql("SELECT post_id, author_id, status FROM comments WHERE id = :commentId FOR UPDATE")
                .param("commentId", commentId)
                .query((rs, n) -> new Ownership(rs.getObject("post_id", UUID.class),
                        rs.getObject("author_id", UUID.class), rs.getString("status")))
                .optional();
    }

    /** Whether this viewer may see this comment: it is live, its author and its post are live, and no block either way with either author. */
    boolean isVisibleTo(UUID commentId, UUID viewerId) {
        return jdbc.sql("""
                        SELECT EXISTS (
                            SELECT 1 FROM comments c
                            JOIN users u ON u.id = c.author_id
                            JOIN posts p ON p.id = c.post_id
                            JOIN users pu ON pu.id = p.author_id
                            WHERE c.id = :commentId
                              AND p.status = 'VISIBLE' AND pu.status = 'ACTIVE'
                              AND""" + " " + LIVE + " AND " + BlockFilter.between("c.author_id", ":viewerId")
                        + " AND " + BlockFilter.between("p.author_id", ":viewerId") + ")")
                .param("commentId", commentId)
                .param("viewerId", viewerId)
                .query(Boolean.class)
                .single();
    }

    /** Sets the status of a comment whose row the caller already holds locked (see {@link #lockOwnership}). */
    void setStatus(UUID commentId, String status) {
        jdbc.sql("UPDATE comments SET status = :status WHERE id = :commentId")
                .param("commentId", commentId)
                .param("status", status)
                .update();
    }

    /** Soft delete: the row stays (moderation evidence, reports that point at it) but disappears from reads. */
    void markDeleted(UUID commentId) {
        jdbc.sql("UPDATE comments SET status = 'DELETED' WHERE id = :commentId")
                .param("commentId", commentId)
                .update();
    }

    record Ownership(UUID postId, UUID authorId, String status) {
    }
}
