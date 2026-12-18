package io.github.stoicmonkie.campuswari.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;

/**
 * JSON rules that are part of the API's security, set in code so they hold in every profile
 * (a YAML key can be missing from a test or production config; a bean cannot).
 *
 * <p><b>Unknown fields are rejected.</b> Spring Boot's default is to silently ignore properties a
 * request body should not contain. For this API that is the wrong default: a client sending
 * {@code {"displayName":"x","role":"ADMIN"}} should get a 400, not a 200 that quietly drops
 * {@code role}. Rejecting makes mass-assignment attempts visible, and means a future DTO field is
 * never accepted by accident.
 *
 * <p>This runs after Boot's own property-based setup, so it wins over
 * {@code spring.jackson.deserialization.*} in YAML.
 */
@Configuration(proxyBeanMethods = false)
public class JsonConfig {

    @Bean
    JsonMapperBuilderCustomizer rejectUnknownProperties() {
        return builder -> builder.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
}
