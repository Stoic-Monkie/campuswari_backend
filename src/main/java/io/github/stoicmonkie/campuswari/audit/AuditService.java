package io.github.stoicmonkie.campuswari.audit;

import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

/**
 * Writes security events to {@code audit_log} (created in V4, so no migration).
 *
 * <p>Rules:
 * <ul>
 *   <li><b>Auditing never breaks a request.</b> A failed write is logged and {@link #record} returns
 *       {@code false}; the login, refresh or reset it describes still completes.</li>
 *   <li><b>No secrets, no personal data in {@code metadata}.</b> Callers pass fixed reason codes and
 *       ids only: never passwords, tokens or email addresses. The address and user agent columns hold
 *       what {@link ClientInfo} already sanitised.</li>
 *   <li><b>Call it outside a database transaction</b> (or accept that a failed insert would abort
 *       that transaction in PostgreSQL). Every caller in this codebase does.</li>
 * </ul>
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;

    public AuditService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param userId   the account concerned, or null when there is none (unknown email, rate limit)
     * @param client   where the request came from; may be null
     * @param metadata small map of fixed codes and ids; may be null
     * @return true if the row was written
     */
    public boolean record(AuditEvent event, UUID userId, ClientInfo client, Map<String, String> metadata) {
        try {
            String json = JSON.writeValueAsString(metadata == null ? Map.of() : metadata);
            jdbc.sql("""
                            INSERT INTO audit_log (user_id, event, ip_address, user_agent, metadata)
                            VALUES (CAST(:userId AS uuid), :event, CAST(:ip AS inet), :userAgent, CAST(:metadata AS jsonb))""")
                    .param("userId", userId == null ? null : userId.toString())
                    .param("event", event.name())
                    .param("ip", client == null ? null : client.ipAddress())
                    .param("userAgent", client == null ? null : client.userAgent())
                    .param("metadata", json)
                    .update();
            return true;
        } catch (RuntimeException e) {
            log.error("audit_write_failed event={} error={}", event, e.toString());
            return false;
        }
    }

    /**
     * How many times this event was recorded for this user since {@code since}. Used as a durable
     * "at most once per day" cap. Throws on a database error: callers decide how to fail.
     */
    public int countSince(AuditEvent event, UUID userId, Instant since) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_log
                        WHERE user_id = :userId AND event = :event AND created_at > :since""")
                .param("userId", userId)
                .param("event", event.name())
                .param("since", OffsetDateTime.ofInstant(since, ZoneOffset.UTC))
                .query(Integer.class)
                .single();
    }
}
