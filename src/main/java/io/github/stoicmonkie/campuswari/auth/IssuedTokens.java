package io.github.stoicmonkie.campuswari.auth;

/**
 * The raw tokens handed to a client exactly once. {@code refreshToken} exists only here: the
 * database keeps just its SHA-256 hash.
 *
 * <p>{@code toString} is redacted so a stray log statement cannot leak live credentials.
 */
public record IssuedTokens(String accessToken, long expiresInSeconds, String refreshToken) {

    @Override
    public String toString() {
        return "IssuedTokens[redacted]";
    }
}
