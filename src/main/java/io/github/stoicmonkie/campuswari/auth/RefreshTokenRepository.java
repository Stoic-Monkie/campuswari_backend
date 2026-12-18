package io.github.stoicmonkie.campuswari.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL for the {@code refresh_tokens} table. Only SHA-256 hashes are ever stored or looked up, so a
 * database leak yields nothing that can be replayed.
 *
 * <p>Rotation methods ({@link #findForUpdate}, {@link #markUsed}) must run inside one transaction:
 * the row lock taken by {@code FOR UPDATE} is what makes two simultaneous refreshes with the same
 * token take turns instead of both succeeding.
 */
@Repository
public class RefreshTokenRepository {

    private final JdbcClient jdbc;

    public RefreshTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param familyId   shared by every token descended from one login; reuse of a spent token
     *                   revokes the whole family (Patch 4b)
     * @param tokenHash  SHA-256 of the raw token (32 bytes)
     * @param ipAddress  may be null
     * @return the new row's id
     */
    public UUID insert(UUID userId, UUID familyId, byte[] tokenHash, OffsetDateTime expiresAt,
                       String userAgent, String ipAddress) {
        return jdbc.sql("""
                        INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at, user_agent, ip_address)
                        VALUES (:userId, :familyId, :tokenHash, :expiresAt, :userAgent, CAST(:ipAddress AS inet))
                        RETURNING id""")
                .param("userId", userId)
                .param("familyId", familyId)
                .param("tokenHash", tokenHash)
                .param("expiresAt", expiresAt)
                .param("userAgent", userAgent)
                .param("ipAddress", ipAddress)
                .query(UUID.class)
                .single();
    }

    /** One stored token, as needed to decide whether a presented token may be rotated. */
    public record Stored(UUID id, UUID userId, UUID familyId, Instant expiresAt, Instant usedAt, Instant revokedAt) {
    }

    /** Looks a token up by hash and locks its row until the surrounding transaction ends. */
    public Optional<Stored> findForUpdate(byte[] tokenHash) {
        return jdbc.sql("""
                        SELECT id, user_id, family_id, expires_at, used_at, revoked_at
                        FROM refresh_tokens WHERE token_hash = :hash FOR UPDATE""")
                .param("hash", tokenHash)
                .query((rs, n) -> new Stored(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("family_id", UUID.class),
                        instant(rs.getObject("expires_at", OffsetDateTime.class)),
                        instant(rs.getObject("used_at", OffsetDateTime.class)),
                        instant(rs.getObject("revoked_at", OffsetDateTime.class))))
                .optional();
    }

    /** Spends a token. Returns false if it was already spent (the guard against a lost race). */
    public boolean markUsed(UUID id, OffsetDateTime now) {
        return jdbc.sql("UPDATE refresh_tokens SET used_at = :now WHERE id = :id AND used_at IS NULL")
                .param("id", id)
                .param("now", now)
                .update() == 1;
    }

    /** Revokes every still-live token of one login chain. */
    public int revokeFamily(UUID familyId, OffsetDateTime now) {
        return jdbc.sql("UPDATE refresh_tokens SET revoked_at = :now WHERE family_id = :family AND revoked_at IS NULL")
                .param("family", familyId)
                .param("now", now)
                .update();
    }

    /** Revokes every still-live token of a user (logout-all, suspension). */
    public int revokeAllForUser(UUID userId, OffsetDateTime now) {
        return jdbc.sql("UPDATE refresh_tokens SET revoked_at = :now WHERE user_id = :user AND revoked_at IS NULL")
                .param("user", userId)
                .param("now", now)
                .update();
    }

    /** Family of a presented token, for logout. Does not lock anything. */
    public Optional<UUID> findFamily(byte[] tokenHash) {
        return jdbc.sql("SELECT family_id FROM refresh_tokens WHERE token_hash = :hash")
                .param("hash", tokenHash)
                .query(UUID.class)
                .optional();
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
