package io.github.stoicmonkie.campuswari.media;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** All SQL for {@code uploads}. Named parameters only. */
@Repository
class UploadRepository {

    record Upload(UUID id, UUID ownerId, UploadPurpose purpose, UploadStatus status, String declaredContentType,
                  long declaredSize, String incomingKey, String publicKey, Integer width, Integer height,
                  Instant expiresAt) {
    }

    /** The object keys of a row that was just deleted, so the files can be removed too. */
    record Removed(String incomingKey, String publicKey) {
    }

    private static final RowMapper<Removed> REMOVED = (rs, n) -> new Removed(rs.getString("incoming_key"), rs.getString("public_key"));

    /** Image keys currently used by a live post or by any avatar, whatever base URL they were saved with. */
    private static final String USED_KEYS = "WITH used AS ("
            + "SELECT substring(image_url FROM 'img/[0-9a-f]{48}\\.(?:jpg|png)$') AS k FROM posts "
            + "WHERE image_url IS NOT NULL AND status <> 'DELETED' "
            + "UNION "
            + "SELECT substring(avatar_url FROM 'img/[0-9a-f]{48}\\.(?:jpg|png)$') FROM users WHERE avatar_url IS NOT NULL) ";

    private static final String RETURNING = " RETURNING incoming_key, public_key";

    private static final RowMapper<Upload> MAPPER = (rs, n) -> new Upload(
            rs.getObject("id", UUID.class),
            rs.getObject("owner_id", UUID.class),
            UploadPurpose.valueOf(rs.getString("purpose")),
            UploadStatus.valueOf(rs.getString("status")),
            rs.getString("declared_content_type"),
            rs.getLong("declared_size"),
            rs.getString("incoming_key"),
            rs.getString("public_key"),
            (Integer) rs.getObject("width"),
            (Integer) rs.getObject("height"),
            rs.getObject("expires_at", OffsetDateTime.class).toInstant());

    private static final String COLUMNS = """
            id, owner_id, purpose, status, declared_content_type, declared_size, incoming_key, public_key,
            width, height, expires_at""";

    private final JdbcClient jdbc;

    UploadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Upload insert(UUID ownerId, UploadPurpose purpose, String contentType, long size, String incomingKey,
                  Instant expiresAt) {
        return jdbc.sql("INSERT INTO uploads (owner_id, purpose, declared_content_type, declared_size, incoming_key, expires_at)"
                        + " VALUES (:owner, :purpose, :type, :size, :key, :expires) RETURNING " + COLUMNS)
                .param("owner", ownerId)
                .param("purpose", purpose.name())
                .param("type", contentType)
                .param("size", size)
                .param("key", incomingKey)
                .param("expires", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .query(MAPPER).single();
    }

    Optional<Upload> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM uploads WHERE id = :id")
                .param("id", id).query(MAPPER).optional();
    }

    /** PENDING to READY. @return false if the row was no longer PENDING (someone else finished it first). */
    boolean markReady(UUID id, String publicKey, int width, int height, long sizeBytes) {
        return jdbc.sql("UPDATE uploads SET status = 'READY', public_key = :pk, width = :w, height = :h, size_bytes = :s"
                        + " WHERE id = :id AND status = 'PENDING'")
                .param("pk", publicKey)
                .param("w", width)
                .param("h", height)
                .param("s", sizeBytes)
                .param("id", id)
                .update() == 1;
    }

    void markRejected(UUID id) {
        jdbc.sql("UPDATE uploads SET status = 'REJECTED' WHERE id = :id AND status = 'PENDING'")
                .param("id", id).update();
    }

    /**
     * READY to ATTACHED in one statement, only for the owner and the purpose. Two simultaneous claims cannot both
     * succeed: the second finds the status already changed.
     *
     * @return the public object key, or empty if there was nothing to claim
     */
    Optional<String> claim(UUID uploadId, UUID ownerId, UploadPurpose purpose) {
        return jdbc.sql("UPDATE uploads SET status = 'ATTACHED'"
                        + " WHERE id = :id AND owner_id = :owner AND purpose = :purpose AND status = 'READY'"
                        + " RETURNING public_key")
                .param("id", uploadId)
                .param("owner", ownerId)
                .param("purpose", purpose.name())
                .query(String.class).optional();
    }

    // ---- cleanup (Patch 11a). Each deletes at most `limit` rows in the given state and returns their file keys. ----

    /** Slots whose upload window closed before the cutoff and were never finished. */
    List<Removed> deleteStalePending(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM uploads WHERE id IN (SELECT id FROM uploads WHERE status = 'PENDING' "
                        + "AND expires_at < :cutoff LIMIT :limit) AND status = 'PENDING'" + RETURNING)
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).param("limit", limit)
                .query(REMOVED).list();
    }

    List<Removed> deleteOldRejected(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM uploads WHERE id IN (SELECT id FROM uploads WHERE status = 'REJECTED' "
                        + "AND updated_at < :cutoff LIMIT :limit) AND status = 'REJECTED'" + RETURNING)
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).param("limit", limit)
                .query(REMOVED).list();
    }

    /** Finished uploads nobody attached. The status check in the delete means a claim that got there first wins. */
    List<Removed> deleteUnusedReady(Instant cutoff, int limit) {
        return jdbc.sql("DELETE FROM uploads WHERE id IN (SELECT id FROM uploads WHERE status = 'READY' "
                        + "AND updated_at < :cutoff LIMIT :limit) AND status = 'READY'" + RETURNING)
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).param("limit", limit)
                .query(REMOVED).list();
    }

    /** Attached uploads that no live post and no avatar points to any more. */
    List<Removed> deleteOrphanedAttached(Instant cutoff, int limit) {
        return jdbc.sql(USED_KEYS + "DELETE FROM uploads WHERE id IN (SELECT u.id FROM uploads u "
                        + "WHERE u.status = 'ATTACHED' AND u.updated_at < :cutoff "
                        + "AND NOT EXISTS (SELECT 1 FROM used WHERE used.k = u.public_key) LIMIT :limit)" + RETURNING)
                .param("cutoff", OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC)).param("limit", limit)
                .query(REMOVED).list();
    }
}
