package io.github.stoicmonkie.campuswari.config;

import com.nimbusds.jose.jwk.ECKey;
import io.github.stoicmonkie.campuswari.support.TestFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Runs the real SecurityConfig against throw-away controllers and freshly generated keys.
 * No database and no files from secrets/ are needed.
 */
@SpringJUnitWebConfig(classes = SecurityConfigTest.TestConfig.class)
class SecurityConfigTest {

    private static final String ALLOWED_ORIGIN = "https://app.example.edu";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private ECKey signingKey;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    // ---- authentication ----

    @Test
    void requestWithoutTokenGets401ProblemJson() throws Exception {
        mvc.perform(get("/api/test/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void unknownPathsAlsoRequireAuthenticationSoRoutesCannotBeProbed() throws Exception {
        mvc.perform(get("/api/does-not-exist")).andExpect(status().isUnauthorized());
    }

    @Test
    void validTokenIsAccepted() throws Exception {
        String subject = UUID.randomUUID().toString();

        mvc.perform(get("/api/test/me").header(HttpHeaders.AUTHORIZATION, bearer(subject, "STUDENT", valid())))
                .andExpect(status().isOk())
                .andExpect(content().string(subject));
    }

    @Test
    void expiredTokenGets401WithInvalidTokenChallenge() throws Exception {
        Instant now = Instant.now();
        String token = token("u", "STUDENT", now.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/test/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\""))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() throws Exception {
        JwtEncoder attacker = new JwtConfig().jwtEncoder(TestFixtures.signingKey());
        Instant now = Instant.now();
        String forged = encode(attacker, "u", "ADMIN", now, now.plusSeconds(600));

        mvc.perform(get("/api/test/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + forged))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void algorithmConfusionAndUnsignedTokensAreRejected() throws Exception {
        byte[] publicKeyBytes = signingKey.toPublicJWK().toECPublicKey().getEncoded();

        mvc.perform(get("/api/test/me").header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + TestFixtures.forgeHs256(publicKeyBytes, TestFixtures.validClaims())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/test/me").header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + TestFixtures.unsigned(TestFixtures.validClaims())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tokenInTheQueryStringIsNotAccepted() throws Exception {
        mvc.perform(get("/api/test/me").queryParam("access_token", bearer("u", "STUDENT", valid()).substring(7)))
                .andExpect(status().isUnauthorized());
    }

    // ---- authorisation ----

    @Test
    void studentCannotReachAdminEndpoint() throws Exception {
        mvc.perform(get("/api/test/admin").header(HttpHeaders.AUTHORIZATION, bearer("u", "STUDENT", valid())))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void adminCanReachAdminEndpoint() throws Exception {
        mvc.perform(get("/api/test/admin").header(HttpHeaders.AUTHORIZATION, bearer("u", "ADMIN", valid())))
                .andExpect(status().isOk());
    }

    // ---- public allow-list ----

    @Test
    void onlyTheListedPostEndpointsArePublic() throws Exception {
        mvc.perform(post("/api/auth/login")).andExpect(status().isOk());                 // listed
        mvc.perform(get("/api/auth/login")).andExpect(status().isUnauthorized());         // wrong method
        mvc.perform(post("/api/auth/logout-all")).andExpect(status().isUnauthorized());   // not listed
    }

    // ---- statelessness and CSRF ----

    @Test
    void postWithBearerTokenNeedsNoCsrfToken() throws Exception {
        mvc.perform(post("/api/test/echo").header(HttpHeaders.AUTHORIZATION, bearer("u", "STUDENT", valid())))
                .andExpect(status().isOk());
    }

    @Test
    void noSessionIsEverCreated() throws Exception {
        MvcResult result = mvc.perform(get("/api/test/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer("u", "STUDENT", valid())))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
    }

    // ---- headers ----

    @Test
    void securityHeadersAreSent() throws Exception {
        MvcResult result = mvc.perform(get("/api/test/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer("u", "STUDENT", valid())))
                .andReturn();

        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(result.getResponse().getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result.getResponse().getHeader("Content-Security-Policy")).contains("frame-ancestors 'none'");
        assertThat(result.getResponse().getHeader("Referrer-Policy")).isEqualTo("no-referrer");
    }

    // ---- CORS ----

    @Test
    void preflightFromAnAllowedOriginSucceeds() throws Exception {
        mvc.perform(options("/api/test/me")
                        .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN));
    }

    @Test
    void preflightFromAnUnknownOriginIsRejected() throws Exception {
        mvc.perform(options("/api/test/me")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());
    }

    // ---- helpers ----

    private static Instant[] valid() {
        Instant now = Instant.now();
        return new Instant[]{now, now.plus(Duration.ofMinutes(15))};
    }

    private String bearer(String subject, String role, Instant[] window) {
        return "Bearer " + token(subject, role, window[0], window[1]);
    }

    private String token(String subject, String role, Instant issuedAt, Instant expiresAt) {
        return encode(encoder, subject, role, issuedAt, expiresAt);
    }

    private static String encode(JwtEncoder jwtEncoder, String subject, String role, Instant issuedAt, Instant expiresAt) {
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(TestFixtures.ISSUER)
                .subject(subject)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim("role", role)
                .build();
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.ES256).build(), claims))
                .getTokenValue();
    }

    // ---- test application context ----

    @Configuration
    @EnableWebMvc
    @Import(SecurityConfig.class)
    static class TestConfig {

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        AppProperties appProperties() {
            return TestFixtures.appProperties(List.of(ALLOWED_ORIGIN));
        }

        @Bean
        ECKey jwtSigningKey() {
            return TestFixtures.signingKey();
        }

        @Bean
        JwtEncoder jwtEncoder(ECKey jwtSigningKey) {
            return new JwtConfig().jwtEncoder(jwtSigningKey);
        }

        @Bean
        JwtDecoder jwtDecoder(ECKey jwtSigningKey, AppProperties props, Clock clock) {
            return new JwtConfig().jwtDecoder(jwtSigningKey, props, clock);
        }

        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    @RestController
    public static class ProbeController {

        @GetMapping("/api/test/me")
        public String me(Authentication authentication) {
            return authentication.getName();
        }

        @PostMapping("/api/test/echo")
        public String echo() {
            return "ok";
        }

        @GetMapping("/api/test/admin")
        @PreAuthorize("hasRole('ADMIN')")
        public String admin() {
            return "admin";
        }

        @PostMapping("/api/auth/login")
        public String login() {
            return "login";
        }

        @GetMapping("/api/auth/login")
        public String loginWrongMethod() {
            return "should not be reachable without a token";
        }

        @PostMapping("/api/auth/logout-all")
        public String logoutAll() {
            return "logout-all";
        }
    }
}
