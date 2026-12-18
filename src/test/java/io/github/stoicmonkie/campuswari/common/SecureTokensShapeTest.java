package io.github.stoicmonkie.campuswari.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class SecureTokensShapeTest {

    @Test
    void generatedTokensPassTheShapeCheck() {
        for (int i = 0; i < 50; i++) {
            assertThat(SecureTokens.looksLikeToken(SecureTokens.generate())).isTrue();
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"short", "garbage", "has space", "="})
    void rejectsObviousGarbage(String candidate) {
        assertThat(SecureTokens.looksLikeToken(candidate)).isFalse();
    }

    @Test
    void rejectsWrongLengthsAndForbiddenCharacters() {
        assertThat(SecureTokens.looksLikeToken("a".repeat(42))).isFalse();
        assertThat(SecureTokens.looksLikeToken("a".repeat(44))).isFalse();
        assertThat(SecureTokens.looksLikeToken("a".repeat(42) + "+")).isFalse();
        assertThat(SecureTokens.looksLikeToken("a".repeat(42) + "/")).isFalse();
        assertThat(SecureTokens.looksLikeToken("a".repeat(42) + "\n")).isFalse();
        assertThat(SecureTokens.looksLikeToken("a".repeat(42) + "é")).isFalse();
    }
}
