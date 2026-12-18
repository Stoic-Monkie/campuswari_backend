package io.github.stoicmonkie.campuswari.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Opaque random tokens (refresh tokens, email verification, password reset).
 *
 * <p>Pattern: generate a token, give the raw value to the user once, store only {@link #hash}.
 * A database leak then yields nothing that can be replayed. SHA-256 is appropriate here (not a
 * slow password hash) because the input is 256 bits of randomness, not a guessable password.
 */
public final class SecureTokens {

    /** 256 bits of entropy. */
    public static final int TOKEN_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    private SecureTokens() {
    }

    /** A new URL-safe token, 43 characters, no padding. */
    public static String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** SHA-256 of the token: 32 bytes, matches the {@code octet_length(token_hash) = 32} DB checks. */
    public static byte[] hash(String token) {
        try {
            // MessageDigest is not thread-safe, so create one per call.
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }

    /** Constant-time comparison of a stored hash against a presented raw token. */
    public static boolean matches(byte[] expectedHash, String presentedToken) {
        return MessageDigest.isEqual(expectedHash, hash(presentedToken));
    }

    private static final int ENCODED_LENGTH = 43;

    /**
     * Cheap shape check (43 URL-safe base64 characters) so garbage input is rejected before any
     * hashing or database work. A well-formed string is still just a guess until looked up.
     */
    public static boolean looksLikeToken(String candidate) {
        if (candidate == null || candidate.length() != ENCODED_LENGTH) {
            return false;
        }
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
