package io.github.stoicmonkie.campuswari.user;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UsernamePolicyTest {

    @Test
    void normaliseTrimsAndLowercases() {
        assertThat(UsernamePolicy.normalise("  Alice_01 ")).isEqualTo("alice_01");
    }

    @Test
    void normaliseFoldsFullWidthLookalikesToAscii() {
        assertThat(UsernamePolicy.normalise("ＡＤＭＩＮ")).isEqualTo("admin");
    }

    @Test
    void normaliseNeverReturnsNull() {
        assertThat(UsernamePolicy.normalise(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "a_b", "user_123", "9lives", "a1b2c3"})
    void acceptsWellFormedNames(String candidate) {
        assertThatCode(() -> UsernamePolicy.check(candidate)).doesNotThrowAnyException();
    }

    @Test
    void acceptsTheLengthLimits() {
        assertThatCode(() -> UsernamePolicy.check("abc")).doesNotThrowAnyException();
        assertThatCode(() -> UsernamePolicy.check("a" + "b".repeat(28) + "c")).doesNotThrowAnyException();  // 30
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "ab",              // too short
            "_abc",            // leading underscore
            "abc_",            // trailing underscore
            "a__b",            // double underscore
            "a-b",             // hyphen
            "a b",             // space
            "abc.def",         // dot
            "ABC",             // not normalised (callers must normalise first)
            "café",       // non-ASCII
            "аdmin",      // Cyrillic 'a' look-alike
            "a/b",             // path separator
            "a%20b",
    })
    void rejectsMalformedNames(String candidate) {
        assertThatThrownBy(() -> UsernamePolicy.check(candidate))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Username must be");
    }

    @Test
    void rejectsNamesThatAreTooLong() {
        assertThatThrownBy(() -> UsernamePolicy.check("a".repeat(31)))
                .isInstanceOf(BadRequestException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "api", "root", "moderator", "campuswari", "login"})
    void rejectsReservedNamesWithTheSameMessageAsTakenOnes(String candidate) {
        assertThatThrownBy(() -> UsernamePolicy.check(candidate))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("That username is not available.");
    }

    @Test
    void fullWidthAdminIsCaughtAsReservedAfterNormalising() {
        String normalised = UsernamePolicy.normalise("Ａｄｍｉｎ");

        assertThatThrownBy(() -> UsernamePolicy.check(normalised)).hasMessage("That username is not available.");
    }

    @Test
    void reservedNamesAreStoredLowercaseBecauseTheyAreComparedAfterNormalising() {
        // "me" is on the list for clarity (it must never clash with /api/users/me) even though it is
        // already rejected by the 3-character minimum.
        assertThat(UsernamePolicy.RESERVED).contains("me");
        UsernamePolicy.RESERVED.forEach(name -> assertThat(name).isEqualTo(name.toLowerCase()));
    }

    @Test
    void emailsAreTrimmedAndLowercased() {
        assertThat(EmailAddresses.normalise("  Ada@College.EDU ")).isEqualTo("ada@college.edu");
        assertThat(EmailAddresses.normalise(null)).isEmpty();
    }
}
