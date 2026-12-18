package io.github.stoicmonkie.campuswari.post;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.UUID;

/**
 * SQL for {@code post_likes} and the {@code posts.like_count} counter.
 *
 * <p>The rule that keeps the counter honest: <b>it changes only when a like row really was added or
 * removed</b>, and the row change and the counter change happen in the same transaction. Both are
 * decided by the number of rows the statement reports, never by a "check first, then write" read,
 * which two simultaneous requests could both pass.
 */
@Repository
class LikeRepository {

    private final JdbcClient jdbc;

    LikeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @return true if a row was added, false if this user had already liked the post. A second,
     * simultaneous insert for the same pair waits for the first to commit (the primary key is the
     * lock) and then does nothing.
     */
    boolean insert(UUID postId, UUID userId) {
        return jdbc.sql("""
                        INSERT INTO post_likes (post_id, user_id) VALUES (:postId, :userId)
                        ON CONFLICT (post_id, user_id) DO NOTHING""")
                .param("postId", postId)
                .param("userId", userId)
                .update() == 1;
    }

    /** @return true if a row was removed, false if there was no like to remove */
    boolean delete(UUID postId, UUID userId) {
        return jdbc.sql("DELETE FROM post_likes WHERE post_id = :postId AND user_id = :userId")
                .param("postId", postId)
                .param("userId", userId)
                .update() == 1;
    }

    /** One atomic statement ({@code x = x + 1}), never read-then-write. */
    void addToLikeCount(UUID postId, int delta) {
        jdbc.sql("UPDATE posts SET like_count = like_count + :delta WHERE id = :postId")
                .param("delta", delta)
                .param("postId", postId)
                .update();
    }

    int likeCount(UUID postId) {
        return jdbc.sql("SELECT like_count FROM posts WHERE id = :postId")
                .param("postId", postId)
                .query(Integer.class)
                .single();
    }
}
