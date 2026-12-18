package io.github.stoicmonkie.campuswari.common;

import io.github.stoicmonkie.campuswari.exception.UnauthorizedException;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** Who is calling: always the verified token's {@code sub}, never anything the client typed. */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static UUID id(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new UnauthorizedException("Authentication is required.");
        }
    }
}
