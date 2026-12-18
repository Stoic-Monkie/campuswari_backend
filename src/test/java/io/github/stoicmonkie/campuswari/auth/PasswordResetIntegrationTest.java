package io.github.stoicmonkie.campuswari.auth;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.support.RecordingEmailSender;
import io.github.stoicmonkie.campuswari.user.UserRepository;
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
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Forgot and reset password. */
@IntegrationTest
class PasswordResetIntegrationTest {

    private static final String OLD_PASSWORD = "correct horse battery staple";
    private static final String NEW_PASSWORD = "a completely different passphrase";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private UserRepository users;
    @Autowired
    private AppProperties props;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private RecordingEmailSender mailbox;

    private MockMvc mvc;
    private String domain;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        domain = props.auth().allowedEmailDomains().get(0);
        mailbox.clear();
    }

    // ---- asking for a link ----

    @Test
    void forgotPasswordEmailsAResetLinkThatIsStoredHashed() throws Exception {
        String email = verifiedAccount();
        mailbox.clear();

        forgot(email).andExpect(status().isAccepted()).andExpect(jsonPath("$.message").value(AuthController.RESET_REQUESTED));

        assertThat(mailbox.sentTo(email)).hasSize(1);
        assertThat(mailbox.sentTo(email).get(0).body()).contains("/reset-password?token=");
        String token = mailbox.latestTokenFor(email);
        assertThat(jdbc.sql("SELECT count(*) FROM one_time_tokens WHERE token_hash = :h AND purpose = 'PASSWORD_RESET'")
                .param("h", SecureTokens.hash(token)).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void forgotPasswordNeverRevealsWhetherTheAddressHasAnAccount() throws Exception {
        String known = verifiedAccount();
        String suspended = verifiedAccount();
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE email = :e").param("e", suspended).update();
        mailbox.clear();

        Set<String> bodies = new HashSet<>();
        for (String email : new String[]{known, suspended, newEmail(), "not-an-email", "x@gmail.com"}) {
            MvcResult r = forgot(email).andReturn();
            bodies.add(r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        assertThat(bodies).hasSize(1);
        assertThat(bodies.iterator().next()).startsWith("202 ");
        assertThat(mailbox.sentTo(known)).hasSize(1);
        assertThat(mailbox.sentTo(suspended)).isEmpty();
    }

    @Test
    void requestsWithinTheCooldownAreSkippedAndANewLinkVoidsTheOldOne() throws Exception {
        String email = verifiedAccount();
        mailbox.clear();

        forgot(email).andExpect(status().isAccepted());
        String first = mailbox.latestTokenFor(email);
        forgot(email).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(email)).hasSize(1);   // second request was inside the cooldown

        backdateTokens();
        forgot(email).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(email)).hasSize(2);

        reset(first, NEW_PASSWORD).andExpect(status().isBadRequest());                 // old link is dead
        reset(mailbox.latestTokenFor(email), NEW_PASSWORD).andExpect(status().isOk()); // newest works
    }

    // ---- resetting ----

    @Test
    void resetSetsTheNewPasswordAndNotifiesTheOwner() throws Exception {
        String email = verifiedAccount();
        mailbox.clear();
        forgot(email);
        String token = mailbox.latestTokenFor(email);

        reset(token, NEW_PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.message").value(AuthController.PASSWORD_CHANGED));

        login(email, NEW_PASSWORD).andExpect(status().isOk());
        login(email, OLD_PASSWORD).andExpect(status().isUnauthorized());
        assertThat(users.findByEmail(email).orElseThrow().passwordHash()).startsWith("{argon2}$argon2id$");

        var notice = mailbox.sentTo(email).get(mailbox.sentTo(email).size() - 1);
        assertThat(notice.subject()).contains("changed");
        assertThat(notice.body()).doesNotContain(NEW_PASSWORD).doesNotContain(OLD_PASSWORD).doesNotContain(token);
    }

    @Test
    void aResetLinkWorksOnlyOnce() throws Exception {
        String email = verifiedAccount();
        forgot(email);
        String token = mailbox.latestTokenFor(email);

        reset(token, NEW_PASSWORD).andExpect(status().isOk());
        reset(token, "yet another long passphrase").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        login(email, NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void resettingEndsEverySessionAndClearsLockout() throws Exception {
        String email = verifiedAccount();
        MvcResult session = login(email, OLD_PASSWORD).andExpect(status().isOk()).andReturn();
        String body = session.getResponse().getContentAsString();
        String accessToken = JsonPath.read(body, "$.accessToken");
        String refreshToken = JsonPath.read(body, "$.refreshToken");
        jdbc.sql("UPDATE users SET failed_login_attempts = 5, locked_until = now() + interval '1 hour' WHERE email = :e")
                .param("e", email).update();
        forgot(email);
        String token = mailbox.latestTokenFor(email);

        Thread.sleep(1100);   // access tokens carry whole-second timestamps; see AccountStateJwtDecoder
        reset(token, NEW_PASSWORD).andExpect(status().isOk());

        mvc.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isUnauthorized());
        var user = users.findByEmail(email).orElseThrow();
        assertThat(user.failedLoginAttempts()).isZero();
        assertThat(user.lockedUntil()).isNull();
        login(email, NEW_PASSWORD).andExpect(status().isOk());   // the lock no longer applies
    }

    @Test
    void aWeakPasswordIsRefusedWithoutBurningTheLink() throws Exception {
        String email = verifiedAccount();
        forgot(email);
        String token = mailbox.latestTokenFor(email);
        String username = users.findByEmail(email).orElseThrow().username();

        for (String weak : new String[]{"password123", "short1!", username + "-secret-phrase"}) {
            String body = reset(token, weak).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain(weak);
        }

        login(email, OLD_PASSWORD).andExpect(status().isOk());   // nothing changed
        reset(token, NEW_PASSWORD).andExpect(status().isOk());    // and the same link still works
    }

    @Test
    void everyBadLinkGetsTheSameAnswer() throws Exception {
        String email = verifiedAccount();
        forgot(email);
        String expired = mailbox.latestTokenFor(email);
        jdbc.sql("UPDATE one_time_tokens SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day'")
                .update();

        // An email-verification token must not reset a password.
        String verifyToken = SecureTokens.generate();
        jdbc.sql("""
                        INSERT INTO one_time_tokens (user_id, purpose, token_hash, expires_at)
                        VALUES (:u, 'EMAIL_VERIFY', :h, now() + interval '1 hour')""")
                .param("u", users.findByEmail(email).orElseThrow().id())
                .param("h", SecureTokens.hash(verifyToken)).update();

        Set<String> bodies = new HashSet<>();
        for (String bad : new String[]{expired, verifyToken, SecureTokens.generate(), "garbage", "a".repeat(150)}) {
            MvcResult r = reset(bad, NEW_PASSWORD).andReturn();
            bodies.add(r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        assertThat(bodies).hasSize(1);
        assertThat(bodies.iterator().next()).startsWith("400 ").contains("INVALID_TOKEN");
        login(email, OLD_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aResetTokenCannotVerifyAnEmail() throws Exception {
        String email = newEmail();
        register(email);   // unverified; the verification email is not used
        jdbc.sql("DELETE FROM one_time_tokens").update();
        forgot(email);
        String resetToken = mailbox.latestTokenFor(email);

        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + resetToken + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(users.findByEmail(email).orElseThrow().isEmailVerified()).isFalse();
    }

    @Test
    void resettingAlsoVerifiesAnUnverifiedAccount() throws Exception {
        String email = newEmail();
        register(email);   // never verified: the "missed the email" case
        login(email, OLD_PASSWORD).andExpect(status().isForbidden());
        jdbc.sql("DELETE FROM one_time_tokens").update();   // as if the first email were long gone

        forgot(email);
        reset(mailbox.latestTokenFor(email), NEW_PASSWORD).andExpect(status().isOk());

        assertThat(users.findByEmail(email).orElseThrow().isEmailVerified()).isTrue();
        login(email, NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aSuspendedUserCannotUseAnOutstandingLink() throws Exception {
        String email = verifiedAccount();
        forgot(email);
        String token = mailbox.latestTokenFor(email);
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE email = :e").param("e", email).update();

        reset(token, NEW_PASSWORD).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void bothEndpointsRequireTheirFields() throws Exception {
        mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + SecureTokens.generate() + "\",\"password\":\"x\",\"admin\":true}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("BAD_REQUEST"));
    }

    // ---- helpers ----

    private String newEmail() {
        return "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "@" + domain;
    }

    private void register(String email) throws Exception {
        String username = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"username\":\"" + username
                                + "\",\"displayName\":\"Test Student\",\"password\":\"" + OLD_PASSWORD + "\"}"))
                .andExpect(status().isAccepted());
    }

    private String verifiedAccount() throws Exception {
        String email = newEmail();
        register(email);
        jdbc.sql("UPDATE users SET email_verified_at = now() WHERE email = :e").param("e", email).update();
        return email;
    }

    private void backdateTokens() {
        jdbc.sql("UPDATE one_time_tokens SET created_at = now() - interval '2 minutes'").update();
    }

    private ResultActions forgot(String email) throws Exception {
        return mvc.perform(post("/api/auth/forgot-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}"));
    }

    private ResultActions reset(String token, String password) throws Exception {
        return mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
    }
}
