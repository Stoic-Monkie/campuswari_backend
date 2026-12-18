package io.github.stoicmonkie.campuswari.auth;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.Role;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import io.github.stoicmonkie.campuswari.user.UserStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Registration and login through the real security chain and the test database. Every password
 * here goes through real Argon2id, so these tests are slower than most (a fraction of a second each).
 */
@IntegrationTest
class AuthApiIntegrationTest {

    private static final String PASSWORD = "correct horse battery staple";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private AppProperties props;
    @Autowired
    private JdbcClient jdbc;

    private MockMvc mvc;
    private String domain;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        domain = props.auth().allowedEmailDomains().get(0);
    }

    // =====================================================================================
    // Registration
    // =====================================================================================

    @Test
    void registrationCreatesAnUnverifiedStudentWithAHashedPassword() throws Exception {
        String email = newEmail();
        String username = newUsername();

        // Mixed case and stray spaces: must be normalised before storing.
        register("  " + email.toUpperCase() + " ", username, "Ada Lovelace", PASSWORD)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.message").value(AuthController.REGISTERED));

        User user = users.findByEmail(email).orElseThrow();
        assertThat(user.username()).isEqualTo(username);
        assertThat(user.displayName()).isEqualTo("Ada Lovelace");
        assertThat(user.role()).isEqualTo(Role.STUDENT);
        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.isEmailVerified()).isFalse();
        assertThat(user.passwordHash()).startsWith("{argon2}$argon2id$").doesNotContain(PASSWORD);
    }

    @Test
    void registeringAnExistingEmailLooksIdenticalAndChangesNothing() throws Exception {
        String email = newEmail();
        MvcResult first = register(email, newUsername(), "First Owner", PASSWORD).andReturn();
        verifyEmail(email);   // a verified owner cannot be displaced; an unverified one can (see EmailVerificationIntegrationTest)

        String otherUsername = newUsername();
        MvcResult second = register(email, otherUsername, "Attacker", "a-completely-different-passphrase").andReturn();

        // Indistinguishable to the caller...
        assertThat(second.getResponse().getStatus()).isEqualTo(first.getResponse().getStatus()).isEqualTo(202);
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());

        // ...and nothing was created or overwritten.
        assertThat(users.findByUsername(otherUsername)).isEmpty();
        assertThat(users.findByEmail(email).orElseThrow().displayName()).isEqualTo("First Owner");
        login(email, PASSWORD).andExpect(status().isOk());
        login(email, "a-completely-different-passphrase").andExpect(status().isUnauthorized());
    }

    @Test
    void registrationIsLimitedToCollegeEmailAddresses() throws Exception {
        register("someone@gmail.com", newUsername(), "Someone", PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("Registration is limited to college email addresses."));
    }

    @Test
    void registrationRejectsMalformedEmails() throws Exception {
        for (String bad : List.of("plainaddress", "@" + domain, "a b@" + domain, "a@@" + domain, "a..b@" + domain)) {
            register(bad, newUsername(), "Someone", PASSWORD)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Enter a valid email address."));
        }
    }

    @Test
    void registrationRejectsWeakPasswordsWithoutEchoingThem() throws Exception {
        String username = newUsername();

        for (String weak : List.of("password123", "short1!", username + "-secret-phrase", "aaaaaaaaaaaaaa")) {
            String body = register(newEmail(), username, "Someone", weak)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain(weak);
        }
        assertThat(users.findByUsername(username)).isEmpty();
    }

    @Test
    void reservedAndTakenUsernamesGetTheSameAnswer() throws Exception {
        String taken = newUsername();
        register(newEmail(), taken, "Owner", PASSWORD).andExpect(status().isAccepted());

        for (String name : List.of("admin", "moderator", taken)) {
            register(newEmail(), name, "Someone", PASSWORD)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("That username is not available."));
        }
    }

    @Test
    void registrationRejectsMalformedUsernamesAndNames() throws Exception {
        register(newEmail(), "ab", "Someone", PASSWORD).andExpect(status().isBadRequest());
        register(newEmail(), "has space", "Someone", PASSWORD).andExpect(status().isBadRequest());
        register(newEmail(), newUsername(), "   ", PASSWORD).andExpect(status().isBadRequest());
        register(newEmail(), newUsername(), "evil\\u202Ename", PASSWORD).andExpect(status().isBadRequest());
    }

    @Test
    void registrationRejectsUnknownAndMissingFields() throws Exception {
        String withExtra = registerJson(newEmail(), newUsername(), "Someone", PASSWORD)
                .replaceFirst("}$", ",\"role\":\"ADMIN\"}");
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(withExtra))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        String body = mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + newEmail() + "\",\"username\":\"" + newUsername() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field=='password')]").exists())
                .andExpect(jsonPath("$.errors[?(@.field=='displayName')]").exists())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("stack").doesNotContain("Exception");
    }

    // =====================================================================================
    // Login
    // =====================================================================================

    @Test
    void loginReturnsTokensThatWork() throws Exception {
        Account account = registerAccount();

        String body = login(account.email(), PASSWORD, "JUnit-Agent/1.0")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value((int) props.security().jwt().accessTokenTtl().toSeconds()))
                .andReturn().getResponse().getContentAsString();
        String accessToken = JsonPath.read(body, "$.accessToken");
        String refreshToken = JsonPath.read(body, "$.refreshToken");

        assertThat(refreshToken).hasSize(43);

        // The access token really opens the API.
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(account.email()))
                .andExpect(jsonPath("$.emailVerified").value(true));

        // Only the hash of the refresh token is stored, together with where the login came from.
        UUID userId = users.findByEmail(account.email()).orElseThrow().id();
        byte[] storedHash = jdbc.sql("SELECT token_hash FROM refresh_tokens WHERE user_id = :id")
                .param("id", userId).query(byte[].class).single();
        assertThat(storedHash).isEqualTo(SecureTokens.hash(refreshToken)).hasSize(32);
        assertThat(jdbc.sql("SELECT user_agent FROM refresh_tokens WHERE user_id = :id")
                .param("id", userId).query(String.class).single()).isEqualTo("JUnit-Agent/1.0");
        assertThat(jdbc.sql("SELECT host(ip_address) FROM refresh_tokens WHERE user_id = :id")
                .param("id", userId).query(String.class).single()).isEqualTo("127.0.0.1");
    }

    @Test
    void emailIsMatchedCaseInsensitively() throws Exception {
        Account account = registerAccount();

        login(account.email().toUpperCase(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void everyLoginStartsItsOwnRefreshTokenFamily() throws Exception {
        Account account = registerAccount();
        login(account.email(), PASSWORD).andExpect(status().isOk());
        login(account.email(), PASSWORD).andExpect(status().isOk());

        UUID userId = users.findByEmail(account.email()).orElseThrow().id();
        List<UUID> families = jdbc.sql("SELECT family_id FROM refresh_tokens WHERE user_id = :id")
                .param("id", userId).query(UUID.class).list();
        assertThat(families).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void everyKindOfLoginFailureLooksIdentical() throws Exception {
        Account wrongPassword = registerAccount();
        Account suspended = registerAccount();
        Account locked = registerAccount();
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE email = :e").param("e", suspended.email()).update();
        jdbc.sql("UPDATE users SET locked_until = now() + interval '1 hour' WHERE email = :e")
                .param("e", locked.email()).update();

        Set<String> responses = new HashSet<>();
        for (MvcResult result : List.of(
                login(newEmail(), PASSWORD).andReturn(),                         // unknown email
                login(wrongPassword.email(), "not-the-password").andReturn(),    // wrong password
                login(suspended.email(), PASSWORD).andReturn(),                  // suspended, right password
                login(locked.email(), PASSWORD).andReturn(),                     // locked, right password
                login(wrongPassword.email(), "x".repeat(1000)).andReturn())) {   // absurdly long password
            responses.add(result.getResponse().getStatus() + " " + result.getResponse().getContentAsString());
        }

        assertThat(responses).hasSize(1);
        assertThat(responses.iterator().next()).startsWith("401 ").contains("Invalid email or password.");
    }

    @Test
    void accountLocksAfterTooManyFailuresEvenForTheRightPassword() throws Exception {
        Account account = registerAccount();
        int max = props.security().login().maxFailedAttempts();

        for (int i = 0; i < max; i++) {
            login(account.email(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        }

        User locked = users.findByEmail(account.email()).orElseThrow();
        assertThat(locked.failedLoginAttempts()).isEqualTo(max);
        assertThat(locked.lockedUntil()).isNotNull();

        login(account.email(), PASSWORD).andExpect(status().isUnauthorized());
        assertThat(refreshTokenCount(locked.id())).isZero();
    }

    @Test
    void anExpiredLockRestartsTheCountAndALaterSuccessClearsIt() throws Exception {
        Account account = registerAccount();
        int max = props.security().login().maxFailedAttempts();
        for (int i = 0; i < max; i++) {
            login(account.email(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        }
        jdbc.sql("UPDATE users SET locked_until = now() - interval '1 minute' WHERE email = :e")
                .param("e", account.email()).update();

        // First failure after the lock expired starts a fresh count, and does not re-lock.
        login(account.email(), "wrong-again").andExpect(status().isUnauthorized());
        User afterOneFailure = users.findByEmail(account.email()).orElseThrow();
        assertThat(afterOneFailure.failedLoginAttempts()).isEqualTo(1);
        assertThat(afterOneFailure.lockedUntil()).isNull();

        login(account.email(), PASSWORD).andExpect(status().isOk());
        User afterSuccess = users.findByEmail(account.email()).orElseThrow();
        assertThat(afterSuccess.failedLoginAttempts()).isZero();
        assertThat(afterSuccess.lockedUntil()).isNull();
        assertThat(afterSuccess.lastLoginAt()).isNotNull();
    }

    @Test
    void aSuccessfulLoginClearsEarlierFailures() throws Exception {
        Account account = registerAccount();
        login(account.email(), "wrong-1").andExpect(status().isUnauthorized());
        login(account.email(), "wrong-2").andExpect(status().isUnauthorized());
        assertThat(users.findByEmail(account.email()).orElseThrow().failedLoginAttempts()).isEqualTo(2);

        login(account.email(), PASSWORD).andExpect(status().isOk());

        assertThat(users.findByEmail(account.email()).orElseThrow().failedLoginAttempts()).isZero();
    }

    @Test
    void loginRequiresBothFieldsAndRejectsUnknownOnes() throws Exception {
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@" + domain + "\",\"password\":\"x\",\"admin\":true}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private record Account(String email, String username) {
    }

    private Account registerAccount() throws Exception {
        Account account = new Account(newEmail(), newUsername());
        register(account.email(), account.username(), "Test Student", PASSWORD).andExpect(status().isAccepted());
        verifyEmail(account.email());
        return account;
    }

    /** Stands in for clicking the emailed link (that flow has its own tests). */
    private void verifyEmail(String email) {
        jdbc.sql("UPDATE users SET email_verified_at = now() WHERE email = :e").param("e", email).update();
    }

    private String newEmail() {
        return "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "@" + domain;
    }

    private static String newUsername() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static String registerJson(String email, String username, String displayName, String password) {
        return "{\"email\":\"" + email + "\",\"username\":\"" + username + "\",\"displayName\":\"" + displayName
                + "\",\"password\":\"" + password + "\"}";
    }

    private ResultActions register(String email, String username, String displayName, String password) throws Exception {
        return mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(registerJson(email, username, displayName, password)));
    }

    private ResultActions login(String email, String password) throws Exception {
        return login(email, password, null);
    }

    private ResultActions login(String email, String password, String userAgent) throws Exception {
        var request = post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        if (userAgent != null) {
            request.header(HttpHeaders.USER_AGENT, userAgent);
        }
        return mvc.perform(request);
    }

    private int refreshTokenCount(UUID userId) {
        return jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE user_id = :id")
                .param("id", userId).query(Integer.class).single();
    }
}
