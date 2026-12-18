package io.github.stoicmonkie.campuswari.user;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class EmailAddressesTest {

    @ParameterizedTest
    @ValueSource(strings = {"ada@college.edu", "a.b+c@sub.college.edu", "o'brien@college.edu", "r2d2@x-y.ac.in", "9a@college.edu"})
    void acceptsOrdinaryAddresses(String email) {
        assertThat(EmailAddresses.isPlausible(email)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "plain", "@college.edu", "a@college", "a@@college.edu", "a b@college.edu", "a..b@college.edu",
            ".a@college.edu", "a@-college.edu", "a@college-.edu", "a@.edu", "a@college..edu",
            "A@college.edu",                 // not normalised: callers must lowercase first
            "\"quoted\"@college.edu", "a@[127.0.0.1]", "a@college.edu\n", "a\u0000@college.edu"})
    void rejectsAnythingExotic(String email) {
        assertThat(EmailAddresses.isPlausible(email)).isFalse();
    }

    @Test
    void rejectsAddressesLongerThan254Characters() {
        String tooLong = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(63) + ".com";

        assertThat(tooLong.length()).isGreaterThan(254);
        assertThat(EmailAddresses.isPlausible(tooLong)).isFalse();
    }

    @Test
    void splitsLocalPartAndDomain() {
        assertThat(EmailAddresses.localPart("ada.l@college.edu")).isEqualTo("ada.l");
        assertThat(EmailAddresses.domain("ada.l@college.edu")).isEqualTo("college.edu");
    }
}
