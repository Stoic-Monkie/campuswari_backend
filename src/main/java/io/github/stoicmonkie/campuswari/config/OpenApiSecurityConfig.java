package io.github.stoicmonkie.campuswari.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Lets the API description be read without a token, only with the {@code openapi} profile and only for GET.
 * It describes the API; it contains no data. Never active together with {@code prod} ({@link ProductionSafetyCheck}).
 */
@Configuration(proxyBeanMethods = false)
@Profile("openapi")
class OpenApiSecurityConfig {

    @Bean
    @Order(0)
    SecurityFilterChain openApiDocsFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/v3/api-docs", "/v3/api-docs/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET).permitAll()
                        .anyRequest().denyAll())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }
}
