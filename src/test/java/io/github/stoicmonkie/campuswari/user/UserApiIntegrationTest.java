package io.github.stoicmonkie.campuswari.user;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End to end through the real security chain, controllers, service and the test database.
 * Everything a test writes is rolled back (see {@link IntegrationTest}).
 */
@IntegrationTest
class UserApiIntegrationTest {

    /** Fields that must never appear in any user-facing response. */
    private static final List<String> NEVER_EXPOSED = List.of(
            "passwordHash", "password_hash", "password", "passwordChangedAt", "failedLoginAttempts",
            "lockedUntil", "lastLoginAt", "emailVerifiedAt", "status", "updatedAt");

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private AppProperties props;
    @Autowired
    private JdbcClient jdbc;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    // ---- GET /api/users/me ----

    @Test
    void meRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void meReturnsTheCallersOwnPrivateProfile() throws Exception {
        User user = newUser();

        String body = mvc.perform(authed(get("/api/users/me"), user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(user.id().toString()))
                .andExpect(jsonPath("$.email").value(user.email()))
                .andExpect(jsonPath("$.username").value(user.username()))
                .andExpect(jsonPath("$.role").value("STUDENT"))
                .andExpect(jsonPath("$.emailVerified").value(false))
                .andReturn().getResponse().getContentAsString();

        assertNoSensitiveFields(body);
    }

    @Test
    void meRejectsATokenForAUserThatDoesNotExist() throws Exception {
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + tokenFor(UUID.randomUUID().toString())))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void meRejectsATokenWhoseSubjectIsNotAUserId() throws Exception {
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor("not-a-uuid")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void meRejectsASuspendedUserEvenWithAValidToken() throws Exception {
        User user = newUser();
        setStatus(user, "SUSPENDED");

        mvc.perform(authed(get("/api/users/me"), user)).andExpect(status().isUnauthorized());
    }

    // ---- PATCH /api/users/me ----

    @Test
    void patchUpdatesDisplayNameAndBio() throws Exception {
        User user = newUser();

        mvc.perform(authed(patch("/api/users/me"), user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Ada Lovelace\",\"bio\":\"Maths and machines\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Ada Lovelace"))
                .andExpect(jsonPath("$.bio").value("Maths and machines"));

        User stored = users.findById(user.id()).orElseThrow();
        assertThat(stored.displayName()).isEqualTo("Ada Lovelace");
        assertThat(stored.bio()).isEqualTo("Maths and machines");
    }

    @Test
    void patchCleansWhitespaceInTheName() throws Exception {
        User user = newUser();

        mvc.perform(authed(patch("/api/users/me"), user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"   Ada    Lovelace  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Ada Lovelace"));
    }

    @Test
    void patchWithOnlyTheNameLeavesTheBioAlone() throws Exception {
        User user = newUser();
        patchJson(user, "{\"bio\":\"keep me\"}").andExpect(status().isOk());

        patchJson(user, "{\"displayName\":\"New Name\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("New Name"))
                .andExpect(jsonPath("$.bio").value("keep me"));
    }

    @Test
    void patchWithAnEmptyBioClearsIt() throws Exception {
        User user = newUser();
        patchJson(user, "{\"bio\":\"something\"}").andExpect(status().isOk());

        patchJson(user, "{\"bio\":\"\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").doesNotExist());   // nulls are omitted from responses

        assertThat(users.findById(user.id()).orElseThrow().bio()).isNull();
    }

    @Test
    void patchCannotChangeAnythingBeyondNameAndBio() throws Exception {
        User user = newUser();

        // Also proves unknown JSON fields are rejected (spring.jackson fail-on-unknown-properties).
        for (String field : List.of("\"role\":\"ADMIN\"", "\"status\":\"ACTIVE\"", "\"email\":\"x@example.edu\"",
                "\"username\":\"hacker\"", "\"passwordHash\":\"x\"", "\"emailVerifiedAt\":\"2020-01-01T00:00:00Z\"")) {
            patchJson(user, "{\"displayName\":\"Eve\"," + field + "}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }

        User stored = users.findById(user.id()).orElseThrow();
        assertThat(stored.role()).isEqualTo(Role.STUDENT);
        assertThat(stored.email()).isEqualTo(user.email());
        assertThat(stored.username()).isEqualTo(user.username());
        assertThat(stored.displayName()).isEqualTo(user.displayName());   // nothing was applied
        assertThat(stored.isEmailVerified()).isFalse();
    }

    @Test
    void patchOnlyAffectsTheCaller() throws Exception {
        User caller = newUser();
        User other = newUser();

        patchJson(caller, "{\"displayName\":\"Changed\"}").andExpect(status().isOk());

        assertThat(users.findById(other.id()).orElseThrow().displayName()).isEqualTo(other.displayName());
    }

    @Test
    void patchRejectsAnEmptyUpdate() throws Exception {
        patchJson(newUser(), "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Nothing to update."));
    }

    @Test
    void patchRejectsBlankAndOverlongAndSpoofedNames() throws Exception {
        User user = newUser();

        patchJson(user, "{\"displayName\":\"    \"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        patchJson(user, "{\"displayName\":\"" + "a".repeat(61) + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        patchJson(user, "{\"displayName\":\"admin\\u202Egnp\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        patchJson(user, "{\"bio\":\"" + "b".repeat(301) + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void patchRejectsPayloadsBeyondTheCoarseSizeGuardWithAFieldList() throws Exception {
        patchJson(newUser(), "{\"displayName\":\"" + "a".repeat(201) + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field=='displayName')]").exists());
    }

    @Test
    void patchRejectsMalformedJson() throws Exception {
        patchJson(newUser(), "{\"displayName\": oops")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    @Test
    void patchRequiresAuthentication() throws Exception {
        mvc.perform(patch("/api/users/me").contentType(MediaType.APPLICATION_JSON).content("{\"bio\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    // ---- GET /api/users/{username} ----

    @Test
    void publicProfileShowsOnlyPublicFields() throws Exception {
        User viewer = newUser();
        User target = newUser();
        patchJson(target, "{\"bio\":\"hello campus\"}").andExpect(status().isOk());

        String body = mvc.perform(authed(get("/api/users/" + target.username()), viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(target.id().toString()))
                .andExpect(jsonPath("$.username").value(target.username()))
                .andExpect(jsonPath("$.displayName").value(target.displayName()))
                .andExpect(jsonPath("$.bio").value("hello campus"))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.role").doesNotExist())
                .andExpect(jsonPath("$.emailVerified").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertNoSensitiveFields(body);
        Map<String, Object> json = JsonPath.read(body, "$");
        assertThat(json.keySet()).isSubsetOf("id", "username", "displayName", "bio", "avatarUrl", "createdAt");
    }

    @Test
    void publicProfileLookupIsCaseInsensitive() throws Exception {
        User viewer = newUser();
        User target = newUser();

        mvc.perform(authed(get("/api/users/" + target.username().toUpperCase()), viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(target.username()));
    }

    @Test
    void publicProfileHidesUnknownSuspendedAndMalformedNamesIdentically() throws Exception {
        User viewer = newUser();
        User suspended = newUser();
        setStatus(suspended, "SUSPENDED");

        for (String name : List.of("nobody_here_x", suspended.username(), "a b", "x", "a-b")) {
            mvc.perform(authed(get("/api/users/{name}", name), viewer))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                    .andExpect(jsonPath("$.detail").value("User not found."));
        }
    }

    @Test
    void publicProfileRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/users/" + newUser().username())).andExpect(status().isUnauthorized());
    }

    @Test
    void slashMeIsTheCallersProfileNotAUsernameLookup() throws Exception {
        User user = newUser();

        mvc.perform(authed(get("/api/users/me"), user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.email()));
    }

    @Test
    void errorResponsesAreProblemJsonWithoutInternals() throws Exception {
        mvc.perform(authed(get("/api/users/nobody_here_x"), newUser()))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.trace").doesNotExist())
                .andExpect(jsonPath("$.exception").doesNotExist());
    }

    // ---- helpers ----

    private User newUser() {
        String username = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return users.insert(username + "@example.edu", username, "Display " + username, "{argon2}not-a-real-hash");
    }

    private void setStatus(User user, String status) {
        jdbc.sql("UPDATE users SET status = :status WHERE id = :id")
                .param("status", status)
                .param("id", user.id())
                .update();
    }

    private String tokenFor(String subject) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.security().jwt().issuer())
                .subject(subject)
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofMinutes(15)))
                .id(UUID.randomUUID().toString())
                .claim("role", "STUDENT")
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.ES256).build(), claims))
                .getTokenValue();
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, User user) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user.id().toString()));
    }

    private ResultActions patchJson(User user, String json) throws Exception {
        return mvc.perform(authed(patch("/api/users/me"), user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private static void assertNoSensitiveFields(String body) {
        Map<String, Object> json = JsonPath.read(body, "$");
        assertThat(json.keySet()).doesNotContainAnyElementsOf(NEVER_EXPOSED);
        assertThat(body).doesNotContain("argon2").doesNotContain("not-a-real-hash");
    }
}
