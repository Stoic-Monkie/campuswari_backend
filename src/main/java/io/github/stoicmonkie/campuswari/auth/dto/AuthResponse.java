package io.github.stoicmonkie.campuswari.auth.dto;

import io.github.stoicmonkie.campuswari.auth.IssuedTokens;
import io.github.stoicmonkie.campuswari.auth.TokenDelivery;

/**
 * Token response (OAuth 2.0 style field names). {@code expiresIn} is the access token's lifetime in
 * seconds. {@code refreshToken} is present for body delivery (mobile) and {@code null} when it was
 * sent as an httpOnly cookie instead (web).
 */
public record AuthResponse(String accessToken, String tokenType, long expiresIn, String refreshToken) {

    public static AuthResponse bearer(IssuedTokens tokens, TokenDelivery delivery) {
        return new AuthResponse(tokens.accessToken(), "Bearer", tokens.expiresInSeconds(),
                delivery == TokenDelivery.BODY ? tokens.refreshToken() : null);
    }

    @Override
    public String toString() {
        return "AuthResponse[redacted]";
    }
}
