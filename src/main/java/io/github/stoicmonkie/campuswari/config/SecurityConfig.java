package io.github.stoicmonkie.campuswari.config;

import io.github.stoicmonkie.campuswari.abuse.ClientIpResolver;
import io.github.stoicmonkie.campuswari.abuse.RateLimitFilter;
import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.time.Duration;
import java.util.List;

/**
 * Stateless, deny-by-default security.
 *
 * <ul>
 *   <li><b>Deny by default:</b> every request needs a valid bearer token unless it matches the
 *       explicit {@link #PUBLIC_POST_ENDPOINTS} allow-list. Unknown paths get 401, not 404, so
 *       unauthenticated callers cannot probe which routes exist.</li>
 *   <li><b>No sessions, no cookies for auth:</b> the token travels in the {@code Authorization}
 *       header only. Because browsers never attach that header on their own, cross-site request
 *       forgery does not apply, which is why CSRF protection is disabled. <i>Revisit this if the
 *       refresh token is ever delivered as a cookie (Patch 4).</i></li>
 *   <li><b>CORS:</b> exact origins from configuration, no wildcard, no credentials.</li>
 *   <li><b>Roles</b> come from the {@code role} claim ({@code STUDENT} becomes {@code ROLE_STUDENT});
 *       use {@code @PreAuthorize} for method-level rules.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * The only endpoints reachable without a token. Logout is listed because it authenticates with
     * the refresh token (cookie or body); {@code /api/auth/logout-all} is deliberately NOT listed.
     */
    static final String[] PUBLIC_POST_ENDPOINTS = {
            "/api/auth/register",
            "/api/auth/login",
            "/api/auth/refresh",
            "/api/auth/logout",
            "/api/auth/verify-email",
            "/api/auth/resend-verification",
            "/api/auth/forgot-password",
            "/api/auth/reset-password"
    };

    /** Actuator: only health is reachable; everything else is denied even if exposed by mistake. */
    @Bean
    @Order(1)
    SecurityFilterChain actuatorFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/actuator/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .anyRequest().denyAll())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain apiFilterChain(HttpSecurity http,
                                       JwtDecoder jwtDecoder,
                                       CorsConfigurationSource corsConfigurationSource,
                                       ObjectProvider<ClientIpResolver> clientIpResolver,
                                       ObjectProvider<RateLimits> rateLimits) throws Exception {
        ProblemJsonSecurityHandlers problems = new ProblemJsonSecurityHandlers();

        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth
                        // Container error pages (/error) must not be masked by a 401.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST_ENDPOINTS).permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt
                                .decoder(jwtDecoder)
                                .jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems))
                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31_536_000))   // only sent over HTTPS
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
                        .contentSecurityPolicy(csp -> csp
                                .policyDirectives("default-src 'none'; frame-ancestors 'none'")));
        // Defaults kept on: X-Content-Type-Options: nosniff, Cache-Control: no-store.

        // Per-address rate limiting (Patch 6). Right after CORS so browsers can read the 429, and
        // before authentication so a flood is refused before any token or password work. The beans
        // are optional so a slice test of this class can run without the abuse package.
        ClientIpResolver resolver = clientIpResolver.getIfAvailable();
        RateLimits limits = rateLimits.getIfAvailable();
        if (resolver != null && limits != null) {
            http.addFilterAfter(new RateLimitFilter(resolver, limits), CorsFilter.class);
        }

        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(AppProperties props) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(props.security().cors().allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
        cors.setExposedHeaders(List.of("Retry-After"));
        // Needed so the web client's fetch(..., {credentials: "include"}) may use the refresh cookie.
        // Safe only because origins are exact (never "*"); see RefreshCookies for the CSRF defence.
        cors.setAllowCredentials(true);
        cors.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }

    /** {@code sub} becomes the principal name; the {@code role} claim becomes {@code ROLE_<role>}. */
    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }
}
