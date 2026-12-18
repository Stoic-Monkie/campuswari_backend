package io.github.stoicmonkie.campuswari.post;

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
 * All SQL for the {@code posts} table, written out in full (same rules as {@code UserRepository}:
 * named parameters only, never concatenated values).
 *
 * <p><b>Pagination is keyset, not OFFSET.</b> A page is "the next {@code limit} rows strictly older
 * than the last row the client saw", expressed as the row-value comparison
 * {@code (created_at, id) < (:ts, :id)}. PostgreSQL compares the pair lexicographically and can walk
 * the {@code idx_posts_feed} / {@code idx_posts_author} indexes straight to that spot, so page 500
 * costs the same as page 1. {@code id} is the tie-breaker for posts with the same timestamp, so no
 * row is skipped or shown twice. OFFSET, by contrast, re-counts every skipped row each time and
 * shifts whenever a new post arrives, which shows readers duplicates or drops rows.
 *
 * <p>The first page and the later pages are separate SQL strings on purpose: a single
 * {@code :cursor IS NULL OR ...} query tends to lose its index once PostgreSQL caches a generic plan.
 *
 * <p>Every read requires {@code posts.status = 'VISIBLE'} <i>and</i> an ACTIVE author, so deleted,
 * hidden and suspended-author content disappears everywhere at once. The {@code likedByMe} flag
 * comes from an {@code EXISTS} in the same query: one round trip per page, no N+1.
 *
 * <p><b>Blocks (Patch 9a):</b> every read also requires that no block exists, in either direction,
 * between the viewer and the post's author ({@link BlockFilter}). That is why the methods that decide
 * whether a post is visible take the viewer's id: there is deliberately no way to ask "is this post
 * visible" without saying to whom.
 */
@Repository
class PostRepository {

    private static final String SELECT = """
            SELECT p.id, p.author_id, u.username, u.display_name, u.avatar_url, p.content,
                   p.image_url, p.like_count, p.comment_count, p.created_at,
                   EXISTS (SELECT 1 FROM post_likes l WHERE l.post_id = p.id AND l.user_id = :viewerId) AS liked_by_me
            FROM posts p
            JOIN users u ON u.id = p.author_id
            """;

    private static final String LIVE = "p.status = 'VISIBLE' AND u.status = 'ACTIVE'";
    /** Live, and no block in either direction between the viewer (:viewerId) and the author. */
    private static final String READABLE = LIVE + " AND " + BlockFilter.between("p.author_id", ":viewerId");
    private static final String NEWEST_FIRST = " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit";

    private static final RowMapper<PostView> MAPPER = (rs, rowNum) -> new PostView(
            rs.getObject("id", UUID.class),
            rs.getObject("author_id", UUID.class),
            rs.getString("username"),
            rs.getString("display_name"),
            rs.getString("avatar_url"),
            rs.getString("content"),
            rs.getString("image_url"),
            rs.getInt("like_count"),
            rs.getInt("comment_count"),
            rs.getBoolean("liked_by_me"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    PostRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param imageUrl the public URL of a validated image, or null for a text-only post
     * @return the new post's id */
    UUID insert(UUID authorId, String content, String imageUrl) {
        return jdbc.sql("INSERT INTO posts (author_id, content, image_url) VALUES (:authorId, :content, :imageUrl) RETURNING id")
                .param("authorId", authorId)
                .param("content", content)
                .param("imageUrl", imageUrl)
                .query(UUID.class)
                .single();
    }

    /** A post a reader may see (visible, live author), or empty. */
    Optional<PostView> findLive(UUID postId, UUID viewerId) {
        return jdbc.sql(SELECT + "WHERE p.id = :postId AND " + READABLE)
                .param("viewerId", viewerId)
                .param("postId", postId)
                .query(MAPPER)
                .optional();
    }

    /**
     * Whether this viewer may see this post (visible, live author, no block either way). Used by likes
     * and the comment list, which need no row data.
     */
    boolean isLive(UUID postId, UUID viewerId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM posts p JOIN users u ON u.id = p.author_id WHERE p.id = :postId AND "
                        + READABLE + ")")
                .param("postId", postId)
                .param("viewerId", viewerId)
                .query(Boolean.class)
                .single();
    }

    /**
     * Adds one to {@code comment_count}, but only if the post is live, in a single statement. That is
     * the check and the write in one step: the row lock this takes means a concurrent delete of the
     * post either finishes first (this returns false) or waits until the comment is committed.
     * Caller and comment insert share one transaction, so a refused or failed comment leaves no trace.
     *
     * @return false if the viewer may not see the post (not live, or blocked either way)
     */
    boolean incrementCommentCountIfLive(UUID postId, UUID viewerId) {
        return jdbc.sql("""
                        UPDATE posts AS p SET comment_count = p.comment_count + 1
                        FROM users u
                        WHERE p.id = :postId AND u.id = p.author_id
                        """ + " AND " + READABLE)
                .param("postId", postId)
                .param("viewerId", viewerId)
                .update() == 1;
    }

    /**
     * Takes one off {@code comment_count}. Deliberately no {@code GREATEST(..., 0)}: if the counter ever
     * disagrees with reality, the table's {@code >= 0} check fails the request and rolls it back, which is
     * loud and leaves the data as it was, instead of hiding the drift.
     */
    void decrementCommentCount(UUID postId) {
        jdbc.sql("UPDATE posts SET comment_count = comment_count - 1 WHERE id = :postId")
                .param("postId", postId)
                .update();
    }

    /** Up to {@code limit} live posts, newest first, strictly older than {@code after} when given. */
    List<PostView> feed(UUID viewerId, Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(SELECT + "WHERE " + READABLE + NEWEST_FIRST)
                    .param("viewerId", viewerId)
                    .param("limit", limit)
                    .query(MAPPER)
                    .list();
        }
        return jdbc.sql(SELECT + "WHERE " + READABLE
                        + " AND (p.created_at, p.id) < (:afterTs, :afterId)" + NEWEST_FIRST)
                .param("viewerId", viewerId)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(MAPPER)
                .list();
    }

    /** Same as {@link #feed} but only one author's posts. */
    List<PostView> byAuthor(UUID authorId, UUID viewerId, Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(SELECT + "WHERE p.author_id = :authorId AND " + READABLE + NEWEST_FIRST)
                    .param("viewerId", viewerId)
                    .param("authorId", authorId)
                    .param("limit", limit)
                    .query(MAPPER)
                    .list();
        }
        return jdbc.sql(SELECT + "WHERE p.author_id = :authorId AND " + READABLE
                        + " AND (p.created_at, p.id) < (:afterTs, :afterId)" + NEWEST_FIRST)
                .param("viewerId", viewerId)
                .param("authorId", authorId)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(MAPPER)
                .list();
    }

    /**
     * Moves a post from one status to another only if it is currently in {@code from} (hide:
     * VISIBLE to HIDDEN; unhide: HIDDEN to VISIBLE). The guard makes a repeat, or a race with a delete, a
     * no-op. Both values are fixed strings from the service, never request data.
     *
     * @return true if this call changed the post
     */
    boolean changeStatus(UUID postId, String from, String to) {
        return jdbc.sql("UPDATE posts SET status = :to WHERE id = :postId AND status = :from")
                .param("postId", postId)
                .param("from", from)
                .param("to", to)
                .update() == 1;
    }

    /** Puts one back on {@code comment_count} (a hidden comment became visible again). Never fails on a gone post. */
    void incrementCommentCount(UUID postId) {
        jdbc.sql("UPDATE posts SET comment_count = comment_count + 1 WHERE id = :postId")
                .param("postId", postId)
                .update();
    }

    /** What the delete check needs, with no filtering: the service decides who may know what. */
    Optional<Ownership> findOwnership(UUID postId) {
        return jdbc.sql("SELECT author_id, status FROM posts WHERE id = :postId")
                .param("postId", postId)
                .query((rs, n) -> new Ownership(rs.getObject("author_id", UUID.class), rs.getString("status")))
                .optional();
    }

    /**
     * Soft delete: the row stays (moderation evidence, reports that point at it) but disappears from
     * every read. The status guard makes a second delete a no-op.
     *
     * @return true if this call changed the post
     */
    boolean softDelete(UUID postId) {
        return jdbc.sql("UPDATE posts SET status = 'DELETED' WHERE id = :postId AND status <> 'DELETED'")
                .param("postId", postId)
                .update() == 1;
    }

    record Ownership(UUID authorId, String status) {
    }
}
