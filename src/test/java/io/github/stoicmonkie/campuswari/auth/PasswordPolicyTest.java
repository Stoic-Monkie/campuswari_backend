package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.support.TestFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {

    // min length 10, max 128 (see TestFixtures)
    private final PasswordPolicy policy = new PasswordPolicy(TestFixtures.appProperties());

    @Test
    void acceptsALongPassphrase() {
        assertThatCode(() -> policy.check("correct horse battery staple")).doesNotThrowAnyException();
        assertThatCode(() -> policy.check("purple-giraffe-42-ladder")).doesNotThrowAnyException();
    }

    @Test
    void doesNotDemandSymbolsDigitsOrCapitals() {
        assertThatCode(() -> policy.check("only lowercase words here")).doesNotThrowAnyException();
    }

    @Test
    void rejectsTooShort() {
        assertRejected("short1!", "at least 10");
    }

    @Test
    void rejectsTooLong() {
        assertRejected("a1b2c3d4e5".repeat(13), "at most 128");   // 130 characters
    }

    @Test
    void acceptsExactlyTheLimits() {
        assertThatCode(() -> policy.check("kzqxwvtpmj")).doesNotThrowAnyException();                   // 10
        assertThatCode(() -> policy.check("a1b2c3d4e5".repeat(12) + "f6g7h8i9")).doesNotThrowAnyException(); // 128
    }

    @ParameterizedTest
    @ValueSource(strings = {"password123", "Password@123", "PASSWORD1234", "1234567890", "qwertyuiop", "iloveyou123"})
    void rejectsCommonPasswordsInAnyCase(String candidate) {
        assertRejected(candidate, "too common");
    }

    @ParameterizedTest
    @ValueSource(strings = {"welcome2026!!", "Admin@2026#", "Student!!!2026"})
    void rejectsCommonWordsWithOnlyDigitsOrSymbolsAdded(String candidate) {
        assertRejected(candidate, "too common");
    }

    @ParameterizedTest
    @ValueSource(strings = {"aaaaaaaaaaaa", "abababababab", "1111111111111"})
    void rejectsRepetitivePasswords(String candidate) {
        assertRejected(candidate, "repetitive");
    }

    @Test
    void rejectsPasswordsContainingPersonalDetails() {
        assertThatThrownBy(() -> policy.check("MyPremanand-2026-x", "premanand", "ab"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("name, username or email");
    }

    @Test
    void ignoresVeryShortContextWords() {
        assertThatCode(() -> policy.check("correct horse battery staple", "ab", "", null))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsNull() {
        assertRejected(null, "required");
    }

    @Test
    void usesTheValidationErrorCodeAndNeverEchoesThePassword() {
        String secret = "Password@123";

        assertThatThrownBy(() -> policy.check(secret))
                .isInstanceOfSatisfying(BadRequestException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
                    assertThat(e.getMessage()).doesNotContain(secret).doesNotContainIgnoringCase("password@123");
                });
    }

    private void assertRejected(String candidate, String reasonFragment) {
        assertThatThrownBy(() -> policy.check(candidate))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining(reasonFragment);
    }
}
