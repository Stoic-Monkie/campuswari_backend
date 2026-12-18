package io.github.stoicmonkie.campuswari.auth;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * SQL for {@code one_time_tokens} (email verification now, password reset in Patch 5b). As with
 * refresh tokens, only SHA-256 hashes are stored. A token is bound to a purpose, so a reset token
 * can never verify an email and vice versa.
 */
@Repository
public class OneTimeTokenRepository {

    private static final RowMapper<Stored> STORED = (rs, n) -> new Stored(
            rs.getObject("id", UUID.class),
            rs.getObject("user_id", UUID.class),
            instant(rs.getObject("expires_at", OffsetDateTime.class)),
            instant(rs.getObject("consumed_at", OffsetDateTime.class)));

    private final JdbcClient jdbc;

    public OneTimeTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Stored(UUID id, UUID userId, Instant expiresAt, Instant consumedAt) {
    }

    public void insert(UUID userId, OneTimePurpose purpose, byte[] tokenHash, OffsetDateTime expiresAt) {
        jdbc.sql("""
                        INSERT INTO one_time_tokens (user_id, purpose, token_hash, expires_at)
                        VALUES (:userId, :purpose, :tokenHash, :expiresAt)""")
                .param("userId", userId)
                .param("purpose", purpose.name())
                .param("tokenHash", tokenHash)
                .param("expiresAt", expiresAt)
                .update();
    }

    /** Looks a token up without locking (a first look, before slow work such as password hashing). */
    public Optional<Stored> find(byte[] tokenHash, OneTimePurpose purpose) {
        return jdbc.sql("""
                        SELECT id, user_id, expires_at, consumed_at FROM one_time_tokens
                        WHERE token_hash = :hash AND purpose = :purpose""")
                .param("hash", tokenHash)
                .param("purpose", purpose.name())
                .query(STORED)
                .optional();
    }

    /** Looks a token up and locks its row for the rest of the transaction (so it can be used once). */
    public Optional<Stored> findForUpdate(byte[] tokenHash, OneTimePurpose purpose) {
        return jdbc.sql("""
                        SELECT id, user_id, expires_at, consumed_at FROM one_time_tokens
                        WHERE token_hash = :hash AND purpose = :purpose FOR UPDATE""")
                .param("hash", tokenHash)
                .param("purpose", purpose.name())
                .query(STORED)
                .optional();
    }

    public boolean markConsumed(UUID id, OffsetDateTime now) {
        return jdbc.sql("UPDATE one_time_tokens SET consumed_at = :now WHERE id = :id AND consumed_at IS NULL")
                .param("id", id)
                .param("now", now)
                .update() == 1;
    }

    /** Voids every unused token of this kind for the user, so only the newest link works. */
    public int deleteUnconsumed(UUID userId, OneTimePurpose purpose) {
        return jdbc.sql("DELETE FROM one_time_tokens WHERE user_id = :userId AND purpose = :purpose AND consumed_at IS NULL")
                .param("userId", userId)
                .param("purpose", purpose.name())
                .update();
    }

    /** When the newest unused token was created; used to rate-limit resends. */
    public Optional<Instant> latestUnconsumedCreatedAt(UUID userId, OneTimePurpose purpose) {
        return jdbc.sql("""
                        SELECT created_at FROM one_time_tokens
                        WHERE user_id = :userId AND purpose = :purpose AND consumed_at IS NULL
                        ORDER BY created_at DESC LIMIT 1""")
                .param("userId", userId)
                .param("purpose", purpose.name())
                .query((rs, n) -> instant(rs.getObject("created_at", OffsetDateTime.class)))
                .optional();
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
