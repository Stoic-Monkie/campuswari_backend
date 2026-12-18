package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.moderation.dto.ReportResponse;
import io.github.stoicmonkie.campuswari.common.Cursor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * All SQL for {@code reports} (created in V4, so no migration). Named parameters only.
 *
 * <p>The UNIQUE constraint {@code (reporter_id, target_type, target_id)} is what makes "one report per
 * reporter per target" true even for two simultaneous requests: the second insert does nothing.
 */
@Repository
class ReportRepository {

    /**
     * The staff view: the report, who filed it, and a look at what it points to (staff see hidden content too),
     * including (Patch 14) the target's post and author. {@code ta} is the author of the target: the post's or the
     * comment's author, or the reported person; every join is a LEFT JOIN, so a vanished target gives nulls.
     */
    private static final String SELECT = """
            SELECT r.id, r.reporter_id, ru.username AS reporter_username, r.target_type, r.target_id,
                   r.reason, r.details, r.status, r.created_at, r.resolved_by, r.resolved_at,
                   CASE r.target_type WHEN 'POST' THEN p.status WHEN 'COMMENT' THEN c.status WHEN 'USER' THEN tu.status END AS target_status,
                   CASE r.target_type WHEN 'POST' THEN left(p.content, 200) WHEN 'COMMENT' THEN left(c.content, 200) WHEN 'USER' THEN tu.username END AS target_preview,
                   CASE r.target_type WHEN 'POST' THEN p.id WHEN 'COMMENT' THEN c.post_id END AS target_post_id,
                   ta.id AS target_author_id, ta.username AS target_author_username, ta.status AS target_author_status
            FROM reports r
            JOIN users ru ON ru.id = r.reporter_id
            LEFT JOIN posts p ON r.target_type = 'POST' AND p.id = r.target_id
            LEFT JOIN comments c ON r.target_type = 'COMMENT' AND c.id = r.target_id
            LEFT JOIN users tu ON r.target_type = 'USER' AND tu.id = r.target_id
            LEFT JOIN users ta ON ta.id = CASE r.target_type WHEN 'POST' THEN p.author_id WHEN 'COMMENT' THEN c.author_id WHEN 'USER' THEN tu.id END
            WHERE r.status = :status
            """;
    private static final String OLDEST_FIRST = " ORDER BY r.created_at ASC, r.id ASC LIMIT :limit";

    private static final RowMapper<ReportResponse> MAPPER = (rs, n) -> {
        OffsetDateTime resolvedAt = rs.getObject("resolved_at", OffsetDateTime.class);
        return new ReportResponse(
                rs.getObject("id", UUID.class),
                rs.getObject("reporter_id", UUID.class),
                rs.getString("reporter_username"),
                rs.getString("target_type"),
                rs.getObject("target_id", UUID.class),
                rs.getString("reason"),
                rs.getString("details"),
                rs.getString("status"),
                rs.getString("target_status"),
                rs.getString("target_preview"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("resolved_by", UUID.class),
                resolvedAt == null ? null : resolvedAt.toInstant(),
                rs.getObject("target_post_id", UUID.class),
                rs.getObject("target_author_id", UUID.class),
                rs.getString("target_author_username"),
                rs.getString("target_author_status"));
    };

    private final JdbcClient jdbc;

    ReportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @return the new report's id, or empty if this reporter had already reported this target */
    Optional<UUID> insert(UUID reporterId, String targetType, UUID targetId, String reason, String details) {
        return jdbc.sql("""
                        INSERT INTO reports (reporter_id, target_type, target_id, reason, details)
                        VALUES (:reporter, :type, :target, :reason, :details)
                        ON CONFLICT (reporter_id, target_type, target_id) DO NOTHING
                        RETURNING id""")
                .param("reporter", reporterId)
                .param("type", targetType)
                .param("target", targetId)
                .param("reason", reason)
                .param("details", details)
                .query(UUID.class)
                .optional();
    }

    record Existing(UUID id, String status) {
    }

    Optional<Existing> findExisting(UUID reporterId, String targetType, UUID targetId) {
        return jdbc.sql("""
                        SELECT id, status FROM reports
                        WHERE reporter_id = :reporter AND target_type = :type AND target_id = :target""")
                .param("reporter", reporterId)
                .param("type", targetType)
                .param("target", targetId)
                .query((rs, n) -> new Existing(rs.getObject("id", UUID.class), rs.getString("status")))
                .optional();
    }

    /** Reports in one status, oldest first (a queue), strictly after {@code after} when given. */
    List<ReportResponse> list(String status, Cursor after, int limit) {
        if (after == null) {
            return jdbc.sql(SELECT + OLDEST_FIRST)
                    .param("status", status)
                    .param("limit", limit)
                    .query(MAPPER)
                    .list();
        }
        return jdbc.sql(SELECT + " AND (r.created_at, r.id) > (:afterTs, :afterId)" + OLDEST_FIRST)
                .param("status", status)
                .param("afterTs", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                .param("afterId", after.id())
                .param("limit", limit)
                .query(MAPPER)
                .list();
    }

    /** Closes a report that is still OPEN. @return false if it was not OPEN (already resolved, or no such report) */
    boolean resolve(UUID reportId, String status, UUID staffId) {
        return jdbc.sql("""
                        UPDATE reports SET status = :status, resolved_by = :staff, resolved_at = now()
                        WHERE id = :id AND status = 'OPEN'""")
                .param("id", reportId)
                .param("status", status)
                .param("staff", staffId)
                .update() == 1;
    }

    boolean exists(UUID reportId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM reports WHERE id = :id)")
                .param("id", reportId)
                .query(Boolean.class)
                .single();
    }
}
