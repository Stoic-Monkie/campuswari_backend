package io.github.stoicmonkie.campuswari.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordConfigTest {

    private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();

    @Test
    void producesPrefixedArgon2idHashes() {
        String hash = encoder.encode("correct horse battery staple");

        assertThat(hash).startsWith("{argon2}$argon2id$").doesNotContain("correct horse");
    }

    @Test
    void matchesOnlyTheRightPassword() {
        String hash = encoder.encode("correct horse battery staple");

        assertThat(encoder.matches("correct horse battery staple", hash)).isTrue();
        assertThat(encoder.matches("correct horse battery stapl", hash)).isFalse();
        assertThat(encoder.matches("", hash)).isFalse();
    }

    @Test
    void usesAFreshSaltEveryTime() {
        String first = encoder.encode("same password, different salt");
        String second = encoder.encode("same password, different salt");

        assertThat(first).isNotEqualTo(second);
        assertThat(encoder.matches("same password, different salt", first)).isTrue();
        assertThat(encoder.matches("same password, different salt", second)).isTrue();
    }

    @Test
    void usesTheConfiguredParameters() {
        String hash = encoder.encode("parameters are visible in the hash");

        assertThat(hash).contains("m=19456,t=2,p=1");
    }
}
