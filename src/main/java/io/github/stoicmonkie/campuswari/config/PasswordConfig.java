package io.github.stoicmonkie.campuswari.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Map;

/**
 * Argon2id password hashing (the OWASP-recommended default), with explicit parameters.
 *
 * <p>Stored hashes look like {@code {argon2}$argon2id$v=19$m=19456,t=2,p=1$<salt>$<hash>}. The
 * {@code {argon2}} prefix comes from {@link DelegatingPasswordEncoder}: to change algorithm or
 * parameters later, register a new id, make it the default for new hashes, and keep the old id
 * mapped so existing users can still log in (then re-hash on their next login).
 *
 * <p>Parameters: 19 MiB memory, 2 iterations, 1 lane (OWASP minimum configuration). Memory is what
 * makes GPU cracking expensive, but it is also per concurrent login, so measure on the real server
 * and aim for roughly 100 to 500 ms per hash.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordConfig {

    static final String ENCODER_ID = "argon2";

    private static final int SALT_LENGTH_BYTES = 16;
    private static final int HASH_LENGTH_BYTES = 32;
    private static final int PARALLELISM = 1;
    private static final int MEMORY_KIB = 19_456;
    private static final int ITERATIONS = 2;

    @Bean
    public PasswordEncoder passwordEncoder() {
        Argon2PasswordEncoder argon2 = new Argon2PasswordEncoder(
                SALT_LENGTH_BYTES, HASH_LENGTH_BYTES, PARALLELISM, MEMORY_KIB, ITERATIONS);
        return new DelegatingPasswordEncoder(ENCODER_ID, Map.of(ENCODER_ID, argon2));
    }
}
