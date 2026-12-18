package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.common.Cursor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * All SQL for {@code user_blocks} (created in V4, so no migration). Named parameters only.
 *
 * <p>The primary key {@code (blocker_id, blocked_id)} makes a duplicate block impossible and is the
 * lock that makes two simultaneous identical requests safe: the second finds the row and does nothing.
 */
@Repository
class BlockRepository {

    private static final RowMapper<BlockedUserView> MAPPER = (rs, n) -> new BlockedUserView(
            rs.getObject("id", UUID.class),
            rs.getString("username"),
            rs.getString("display_name"),
            rs.getString("avatar_url"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private static final String SELECT = """
            SELECT u.id, u.username, u.display_name, u.avatar_url, b.created_at
            FROM user_blocks b
            JOIN users u ON u.id = b.blocked_id
            WHERE b.blocker_id = :blockerId AND u.status = 'ACTIVE'
            """;
    private static final String NEWEST_FIRST = " ORDER BY b.created_at DESC, b.blocked_id DESC LIMIT :limit";

    private final JdbcClient jdbc;

    BlockRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true if a row was added, false if the block already existed */
    boolean insert(UUID blockerId, UUID blockedId) {
        return jdbc.sql("""
                        INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (:blocker, :blocked)
                        ON CONFLICT (blocker_id, blocked_id) DO NOTHING""")
                .param("blocker", blockerId)
                .param("blocked", blockedId)
                .update() == 1;
    }

    /** @return true if a row was removed, false if there was nothing to remove */
    boolean delete(UUID blockerId, UUID blockedId) {
        return jdbc.sql("DELETE FROM user_blocks WHERE blocker_id = :blocker AND blocked_id = :blocked")
                .param("blocker", blockerId)
                .param("blocked", blockedId)
                .update() == 1;
    }

    /** Whether either user has blocked the other. */
    boolean existsEitherWay(UUID a, UUID b) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM user_blocks
                                       WHERE (blocker_id = :a AND blocked_id = :b)
                                          OR (blocker_id = :b AND blocked_id = :a))""")
                .param("a", a)
                .param("b", b)
                .query(Boolean.class)
                .single();
    }

    /**
     * People this user blocked (never the other direction), newest first, strictly older than
     * {@code after} when given. Keyset on {@code (created_at, blocked_id)}: a user's block list is
     * small, so no extra index is needed.
     */
    List<BlockedUserView> listBlockedBy(UUID blockerId, Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(SELECT + NEWEST_FIRST)
                    .param("blockerId", blockerId)
                    .param("limit", limit)
                    .query(MAPPER)
                    .list();
        }
        return jdbc.sql(SELECT + " AND (b.created_at, b.blocked_id) < (:afterTs, :afterId)" + NEWEST_FIRST)
                .param("blockerId", blockerId)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(MAPPER)
                .list();
    }
}
