package io.github.stoicmonkie.campuswari.maintenance;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * All SQL for the cleanup job. Every delete handles at most {@code limit} rows, so one statement never runs long
 * or holds many locks; the service repeats until a batch comes back short.
 */
@Repository
class MaintenanceRepository {

    private final JdbcClient jdbc;

    MaintenanceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static OffsetDateTime ts(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** Refresh tokens that expired before the cutoff. A token past its expiry is useless whatever its state. */
    int deleteExpiredRefreshTokens(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM refresh_tokens WHERE id IN ("
                        + "SELECT id FROM refresh_tokens WHERE expires_at < :cutoff LIMIT :limit)")
                .param("cutoff", ts(cutoff)).param("limit", limit).update();
    }

    /** One-time tokens (email verification, password reset) that expired or were consumed before the cutoff. */
    int deleteSpentOneTimeTokens(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM one_time_tokens WHERE id IN ("
                        + "SELECT id FROM one_time_tokens WHERE expires_at < :cutoff OR consumed_at < :cutoff LIMIT :limit)")
                .param("cutoff", ts(cutoff)).param("limit", limit).update();
    }

    int deleteAuditOlderThan(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM audit_log WHERE id IN ("
                        + "SELECT id FROM audit_log WHERE created_at < :cutoff ORDER BY id LIMIT :limit)")
                .param("cutoff", ts(cutoff)).param("limit", limit).update();
    }

    int deleteRateLimitAuditOlderThan(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM audit_log WHERE id IN ("
                        + "SELECT id FROM audit_log WHERE event = 'RATE_LIMITED' AND created_at < :cutoff ORDER BY id LIMIT :limit)")
                .param("cutoff", ts(cutoff)).param("limit", limit).update();
    }

    /**
     * Student accounts that never verified their email. Staff accounts are never touched. Everything that belongs
     * to the account goes with it (ON DELETE CASCADE); audit rows keep their text and lose the user id.
     */
    int deleteStaleUnverifiedUsers(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM users WHERE id IN ("
                        + "SELECT id FROM users WHERE email_verified_at IS NULL AND role = 'STUDENT' "
                        + "AND created_at < :cutoff ORDER BY created_at LIMIT :limit)")
                .param("cutoff", ts(cutoff)).param("limit", limit).update();
    }

    /** Posts whose stored counters disagree with the rows they are supposed to count. */
    List<UUID> findPostsWithDriftedCounters(int limit) {
        return jdbc.sql("SELECT p.id FROM posts p WHERE p.status <> 'DELETED' AND ("
                        + "p.like_count <> (SELECT count(*) FROM post_likes l WHERE l.post_id = p.id) "
                        + "OR p.comment_count <> (SELECT count(*) FROM comments c WHERE c.post_id = p.id AND c.status = 'VISIBLE')) "
                        + "ORDER BY p.created_at LIMIT :limit")
                .param("limit", limit).query(UUID.class).list();
    }

    /**
     * Recomputes one post's counters. Must run in a transaction: it takes the post's row lock first, the same lock
     * every like and comment takes to change the counter, then counts in a fresh statement, so a request in flight
     * cannot make the result stale.
     *
     * @return true if a counter was actually wrong and has been corrected
     */
    boolean reconcilePost(UUID postId) {
        boolean locked = jdbc.sql("SELECT id FROM posts WHERE id = :id AND status <> 'DELETED' FOR UPDATE")
                .param("id", postId).query(UUID.class).optional().isPresent();
        if (!locked) {
            return false;
        }
        return jdbc.sql("UPDATE posts p SET "
                        + "like_count = (SELECT count(*) FROM post_likes l WHERE l.post_id = p.id), "
                        + "comment_count = (SELECT count(*) FROM comments c WHERE c.post_id = p.id AND c.status = 'VISIBLE') "
                        + "WHERE p.id = :id AND ("
                        + "p.like_count <> (SELECT count(*) FROM post_likes l WHERE l.post_id = p.id) "
                        + "OR p.comment_count <> (SELECT count(*) FROM comments c WHERE c.post_id = p.id AND c.status = 'VISIBLE'))")
                .param("id", postId).update() == 1;
    }
}
