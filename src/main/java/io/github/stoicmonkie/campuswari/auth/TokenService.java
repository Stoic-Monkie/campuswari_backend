package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

/**
 * Issues the two kinds of token:
 * <ul>
 *   <li><b>Access token</b>: a short-lived signed JWT (15 minutes by default) carrying the user id,
 *       role and a unique id. Stateless, so it cannot be revoked early; keeping it short is the
 *       defence, plus a per-request check against {@code password_changed_at} and account status
 *       ({@code AccountStateJwtDecoder}).</li>
 *   <li><b>Refresh token</b>: 256 bits of randomness, valid for 14 days. Only its hash is stored.
 *       It is exchanged for a new pair at {@code /api/auth/refresh}; every use spends it.</li>
 * </ul>
 */
@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    private final JwtEncoder encoder;
    private final RefreshTokenRepository refreshTokens;
    private final UserRepository users;
    private final TransactionTemplate tx;
    private final AppProperties props;
    private final Clock clock;
    private final AuditService audit;

    public TokenService(JwtEncoder encoder, RefreshTokenRepository refreshTokens, UserRepository users,
                        TransactionTemplate tx, AppProperties props, Clock clock, AuditService audit) {
        this.encoder = encoder;
        this.refreshTokens = refreshTokens;
        this.users = users;
        this.tx = tx;
        this.props = props;
        this.clock = clock;
        this.audit = audit;
    }

    /** A fresh pair for a successful login. Starts a new refresh-token family. */
    public IssuedTokens issueForLogin(User user, ClientInfo client) {
        Instant now = clock.instant();
        AppProperties.Jwt jwt = props.security().jwt();

        String accessToken = accessToken(user, now, jwt);

        String refreshToken = SecureTokens.generate();
        refreshTokens.insert(
                user.id(),
                UUID.randomUUID(),
                SecureTokens.hash(refreshToken),
                OffsetDateTime.ofInstant(now.plus(jwt.refreshTokenTtl()), ZoneOffset.UTC),
                client.userAgent(),
                client.ipAddress());

        return new IssuedTokens(accessToken, jwt.accessTokenTtl().toSeconds(), refreshToken);
    }

    /**
     * Result of presenting a refresh token. Only {@link Rotated} carries tokens; everything else is
     * reported to the client as the same generic 401.
     */
    public sealed interface RefreshOutcome {
        record Rotated(IssuedTokens tokens) implements RefreshOutcome {
        }

        /** {@code userId} and {@code familyId} are set only for reuse, so the caller can audit it. */
        record Rejected(String reason, UUID userId, UUID familyId) implements RefreshOutcome {
            public Rejected(String reason) {
                this(reason, null, null);
            }
        }
    }

    /**
     * Exchanges a refresh token for a new pair, spending the old one (rotation).
     *
     * <p>Spending a token that was already spent means it was copied: either the thief or the owner
     * is replaying it, and we cannot tell which. The response is to revoke the whole family, which
     * logs both out. That revocation must be <em>committed</em>, so this method reports rejection
     * as a return value rather than by throwing (an exception would roll the revocation back).
     */
    public RefreshOutcome refresh(String rawToken, ClientInfo client) {
        if (!SecureTokens.looksLikeToken(rawToken)) {
            return new RefreshOutcome.Rejected("malformed");
        }
        byte[] hash = SecureTokens.hash(rawToken);
        RefreshOutcome outcome = tx.execute(status -> rotate(hash, client));
        if (outcome instanceof RefreshOutcome.Rejected rejected) {
            log.info("refresh_rejected reason={}", rejected.reason());
            if (rejected.familyId() != null) {
                // After the transaction, so the revocation is already committed and an audit failure
                // cannot touch it.
                audit.record(AuditEvent.REFRESH_TOKEN_REUSE, rejected.userId(), client,
                        Map.of("familyId", rejected.familyId().toString()));
            }
        }
        return outcome;
    }

    private RefreshOutcome rotate(byte[] hash, ClientInfo client) {
        Instant now = clock.instant();
        OffsetDateTime nowUtc = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

        var found = refreshTokens.findForUpdate(hash);
        if (found.isEmpty()) {
            return new RefreshOutcome.Rejected("unknown");
        }
        var stored = found.get();

        if (stored.revokedAt() != null) {
            return new RefreshOutcome.Rejected("revoked");
        }
        if (stored.usedAt() != null) {
            int revoked = refreshTokens.revokeFamily(stored.familyId(), nowUtc);
            log.warn("refresh_token_reuse userId={} familyId={} revokedTokens={}",
                    stored.userId(), stored.familyId(), revoked);
            return new RefreshOutcome.Rejected("reuse", stored.userId(), stored.familyId());
        }
        if (!stored.expiresAt().isAfter(now)) {
            return new RefreshOutcome.Rejected("expired");
        }

        var user = users.findById(stored.userId()).filter(User::isActive);
        if (user.isEmpty()) {
            refreshTokens.revokeFamily(stored.familyId(), nowUtc);
            return new RefreshOutcome.Rejected("inactive_user");
        }
        if (!refreshTokens.markUsed(stored.id(), nowUtc)) {
            return new RefreshOutcome.Rejected("lost_race");
        }

        AppProperties.Jwt jwt = props.security().jwt();
        String refreshToken = SecureTokens.generate();
        refreshTokens.insert(
                stored.userId(),
                stored.familyId(),
                SecureTokens.hash(refreshToken),
                OffsetDateTime.ofInstant(now.plus(jwt.refreshTokenTtl()), ZoneOffset.UTC),
                client.userAgent(),
                client.ipAddress());
        return new RefreshOutcome.Rotated(
                new IssuedTokens(accessToken(user.get(), now, jwt), jwt.accessTokenTtl().toSeconds(), refreshToken));
    }

    /** Ends one login chain. Silent if the token is unknown, so logout cannot be used to probe tokens. */
    public void logout(String rawToken) {
        if (!SecureTokens.looksLikeToken(rawToken)) {
            return;
        }
        refreshTokens.findFamily(SecureTokens.hash(rawToken)).ifPresent(family -> {
            int revoked = refreshTokens.revokeFamily(family, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            log.info("logout familyId={} revokedTokens={}", family, revoked);
        });
    }

    /** Ends every session of a user: refresh tokens revoked, outstanding access tokens voided. */
    public void logoutEverywhere(java.util.UUID userId) {
        OffsetDateTime nowUtc = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        tx.executeWithoutResult(status -> {
            refreshTokens.revokeAllForUser(userId, nowUtc);
            users.markSessionsInvalidated(userId, nowUtc);
        });
        log.info("logout_all userId={}", userId);
    }

    private String accessToken(User user, Instant now, AppProperties.Jwt jwt) {
        Duration ttl = jwt.accessTokenTtl();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(jwt.issuer())
                .subject(user.id().toString())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .id(UUID.randomUUID().toString())
                .claim("role", user.role().name())
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.ES256).build(), claims))
                .getTokenValue();
    }
}
