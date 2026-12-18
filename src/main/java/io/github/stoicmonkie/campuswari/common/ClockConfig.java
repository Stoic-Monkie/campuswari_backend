package io.github.stoicmonkie.campuswari.common;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * One shared UTC clock. Inject {@link Clock} instead of calling {@code Instant.now()} so that
 * token expiry, lockout windows and similar logic can be tested with a fixed clock.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
