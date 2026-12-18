package io.github.stoicmonkie.campuswari.common;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SecureTokensTest {

    @Test
    void generatesUrlSafeTokensOfExpectedLength() {
        String token = SecureTokens.generate();

        // 32 bytes -> 43 Base64URL characters without padding
        assertThat(token).hasSize(43).matches("^[A-Za-z0-9_-]+$");
    }

    @Test
    void generatedTokensAreUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 10_000; i++) {
            assertThat(seen.add(SecureTokens.generate())).isTrue();
        }
    }

    @Test
    void hashIs32BytesAndDeterministic() {
        byte[] first = SecureTokens.hash("some-token");
        byte[] second = SecureTokens.hash("some-token");

        assertThat(first).hasSize(32).isEqualTo(second);
        assertThat(SecureTokens.hash("other-token")).isNotEqualTo(first);
    }

    @Test
    void matchesAcceptsOnlyTheOriginalToken() {
        String token = SecureTokens.generate();
        byte[] stored = SecureTokens.hash(token);

        assertThat(SecureTokens.matches(stored, token)).isTrue();
        assertThat(SecureTokens.matches(stored, token + "x")).isFalse();
        assertThat(SecureTokens.matches(stored, "")).isFalse();
        assertThat(SecureTokens.matches(stored, SecureTokens.generate())).isFalse();
    }
}
