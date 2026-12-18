package io.github.stoicmonkie.campuswari.auth.dto;

/**
 * Body of refresh and logout for clients that do not use the cookie. Ignored when the cookie is
 * present. No validation annotations on purpose: a missing or malformed token is answered with the
 * same generic 401 as a wrong one.
 */
public record RefreshRequest(String refreshToken) {

    @Override
    public String toString() {
        return "RefreshRequest[redacted]";
    }
}
