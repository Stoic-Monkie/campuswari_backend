package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.user.UserRepository;
import io.github.stoicmonkie.campuswari.user.UserStatus;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Wraps the signature-checking decoder with the two checks a stateless token cannot do alone:
 *
 * <ul>
 *   <li>the user must still exist and be {@code ACTIVE} (a suspended user is locked out at once,
 *       not when their token expires);</li>
 *   <li>the token must have been issued at or after the user's {@code password_changed_at}
 *       (logout-all and, from Patch 5, password change and reset void older tokens).</li>
 * </ul>
 *
 * <p>Cost: one indexed primary-key lookup per authenticated request. That is the price of instant
 * revocation; if it ever shows up in profiling, a short-lived in-memory cache keyed by user id is
 * the usual fix (with the matching delay in revocation).
 *
 * <p>{@code iat} has whole-second precision, so the stored timestamp is truncated to seconds
 * before comparing. A token issued in the same second as the invalidation survives; the 15-minute
 * lifetime bounds that, and the refresh tokens are revoked regardless.
 */
public class AccountStateJwtDecoder implements JwtDecoder {

    private final JwtDecoder delegate;
    private final UserRepository users;

    public AccountStateJwtDecoder(JwtDecoder delegate, UserRepository users) {
        this.delegate = delegate;
        this.users = users;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        Jwt jwt = delegate.decode(token);

        UUID userId;
        try {
            userId = UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException e) {
            throw new BadJwtException("Subject is not a user id");
        }

        var state = users.findAuthState(userId)
                .orElseThrow(() -> new BadJwtException("Unknown user"));
        if (state.status() != UserStatus.ACTIVE) {
            throw new BadJwtException("Account is not active");
        }
        Instant issuedAt = jwt.getIssuedAt();
        Instant changed = state.passwordChangedAt().truncatedTo(ChronoUnit.SECONDS);
        if (issuedAt == null || issuedAt.isBefore(changed)) {
            throw new BadJwtException("Token was issued before the last credential change");
        }
        return jwt;
    }
}
