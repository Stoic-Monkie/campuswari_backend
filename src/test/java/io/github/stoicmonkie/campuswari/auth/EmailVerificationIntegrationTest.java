package io.github.stoicmonkie.campuswari.auth;

import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.support.RecordingEmailSender;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The email-ownership flow, including the "I missed the email" dead end this patch exists to remove. */
@IntegrationTest
class EmailVerificationIntegrationTest {

    private static final String PASSWORD = "correct horse battery staple";
    private static final String OTHER_PASSWORD = "a completely different passphrase";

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

    // ---- registration sends the link; login waits for it ----

    @Test
    void registrationEmailsOneLinkToTheNormalisedAddress() throws Exception {
        String email = newEmail();

        register("  " + email.toUpperCase() + " ", newUsername(), PASSWORD).andExpect(status().isAccepted());

        assertThat(mailbox.sentTo(email)).hasSize(1);
        var mail = mailbox.sentTo(email).get(0);
        assertThat(mail.subject()).contains("Verify");
        assertThat(mail.body()).contains("/verify-email?token=").doesNotContain(PASSWORD);

        // Stored hashed, with the configured lifetime.
        String token = mailbox.latestTokenFor(email);
        assertThat(jdbc.sql("SELECT count(*) FROM one_time_tokens WHERE token_hash = :h AND purpose = 'EMAIL_VERIFY'")
                .param("h", SecureTokens.hash(token)).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void anUnverifiedAccountCannotSignInEvenWithTheRightPassword() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());

        login(email, PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        assertThat(refreshTokenCount(email)).isZero();

        // A wrong password still gets the ordinary generic error: nothing leaks to a guesser.
        login(email, "not-the-password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void theEmailedLinkVerifiesTheAccountAndUnlocksLogin() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());

        verify(mailbox.latestTokenFor(email)).andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value(AuthController.VERIFIED));

        assertThat(users.findByEmail(email).orElseThrow().isEmailVerified()).isTrue();
        login(email, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aLinkWorksOnlyOnce() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());
        String token = mailbox.latestTokenFor(email);

        verify(token).andExpect(status().isOk());
        verify(token).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void everyBadLinkGetsTheSameAnswer() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());
        String expired = mailbox.latestTokenFor(email);
        jdbc.sql("UPDATE one_time_tokens SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day'")
                .update();

        // A password-reset token must not verify an email either.
        String resetToken = SecureTokens.generate();
        jdbc.sql("""
                        INSERT INTO one_time_tokens (user_id, purpose, token_hash, expires_at)
                        VALUES (:u, 'PASSWORD_RESET', :h, now() + interval '1 hour')""")
                .param("u", users.findByEmail(email).orElseThrow().id())
                .param("h", SecureTokens.hash(resetToken)).update();

        Set<String> bodies = new HashSet<>();
        for (String bad : new String[]{expired, resetToken, SecureTokens.generate(), "garbage", "a".repeat(150)}) {
            MvcResult r = verify(bad).andReturn();
            bodies.add(r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        assertThat(bodies).hasSize(1);
        assertThat(bodies.iterator().next()).startsWith("400 ").contains("INVALID_TOKEN");
        assertThat(users.findByEmail(email).orElseThrow().isEmailVerified()).isFalse();
    }

    @Test
    void verifyRequiresAToken() throws Exception {
        mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---- the limbo: missed the email, cannot resend, cannot register again ----

    @Test
    void registeringAgainWithAPendingEmailReplacesItAndSendsANewLink() throws Exception {
        String email = newEmail();
        String firstUsername = newUsername();
        register(email, firstUsername, PASSWORD).andExpect(status().isAccepted());
        String oldToken = mailbox.latestTokenFor(email);
        backdateTokens();   // the first email was a while ago, so the resend cooldown has passed

        String secondUsername = newUsername();
        register(email, secondUsername, OTHER_PASSWORD).andExpect(status().isAccepted());

        assertThat(mailbox.sentTo(email)).hasSize(2);
        User user = users.findByEmail(email).orElseThrow();
        assertThat(user.username()).isEqualTo(secondUsername);

        // The old link is dead, the new one works, and only the NEW password signs in.
        verify(oldToken).andExpect(status().isBadRequest());
        verify(mailbox.latestTokenFor(email)).andExpect(status().isOk());
        login(email, OTHER_PASSWORD).andExpect(status().isOk());
        login(email, PASSWORD).andExpect(status().isUnauthorized());
        assertThat(users.findByUsername(firstUsername)).isEmpty();
    }

    @Test
    void aPendingRegistrationMayKeepItsOwnUsername() throws Exception {
        String email = newEmail();
        String username = newUsername();
        register(email, username, PASSWORD).andExpect(status().isAccepted());
        backdateTokens();

        register(email, username, OTHER_PASSWORD).andExpect(status().isAccepted());

        assertThat(users.findByEmail(email).orElseThrow().username()).isEqualTo(username);
        assertThat(mailbox.sentTo(email)).hasSize(2);
    }

    @Test
    void aPendingRegistrationCannotTakeSomeoneElsesUsername() throws Exception {
        String takenUsername = newUsername();
        register(newEmail(), takenUsername, PASSWORD).andExpect(status().isAccepted());
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());
        backdateTokens();

        register(email, takenUsername, OTHER_PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(AuthService.USERNAME_UNAVAILABLE));
        login(email, PASSWORD).andExpect(status().isForbidden());   // unchanged: still the original, still pending
    }

    @Test
    void aVerifiedAccountCannotBeDisplacedAndOnlyGetsAnInformationalNotice() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());
        verify(mailbox.latestTokenFor(email)).andExpect(status().isOk());
        mailbox.clear();

        register(email, newUsername(), OTHER_PASSWORD).andExpect(status().isAccepted());

        // Since Patch 6 the owner hears about the attempt: one notice, with no link and no token.
        // (AbuseProtectionIntegrationTest covers the daily cap and everything else about it.)
        assertThat(mailbox.sentTo(email)).hasSize(1);
        assertThat(mailbox.sentTo(email).get(0).subject()).contains("Someone tried to register");
        assertThat(mailbox.sentTo(email).get(0).body()).doesNotContain("token=");
        login(email, PASSWORD).andExpect(status().isOk());
        login(email, OTHER_PASSWORD).andExpect(status().isUnauthorized());
    }

    @Test
    void registrationLooksTheSameWhateverTheStateOfTheEmail() throws Exception {
        String pending = newEmail();
        register(pending, newUsername(), PASSWORD).andExpect(status().isAccepted());
        String verified = newEmail();
        register(verified, newUsername(), PASSWORD).andExpect(status().isAccepted());
        verify(mailbox.latestTokenFor(verified)).andExpect(status().isOk());
        backdateTokens();

        Set<String> bodies = new HashSet<>();
        for (String email : new String[]{newEmail(), pending, verified}) {
            MvcResult r = register(email, newUsername(), OTHER_PASSWORD).andReturn();
            bodies.add(r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        assertThat(bodies).hasSize(1);
    }

    // ---- resend ----

    @Test
    void resendIssuesANewLinkAndVoidsTheOldOne() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());
        String oldToken = mailbox.latestTokenFor(email);
        backdateTokens();

        resend(email).andExpect(status().isAccepted()).andExpect(jsonPath("$.message").value(AuthController.RESENT));

        assertThat(mailbox.sentTo(email)).hasSize(2);
        verify(oldToken).andExpect(status().isBadRequest());
        verify(mailbox.latestTokenFor(email)).andExpect(status().isOk());
    }

    @Test
    void resendsWithinTheCooldownAreSilentlySkipped() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());

        resend(email).andExpect(status().isAccepted());
        resend(email).andExpect(status().isAccepted());

        assertThat(mailbox.sentTo(email)).hasSize(1);   // only the registration email; the link in it still works
        verify(mailbox.latestTokenFor(email)).andExpect(status().isOk());
    }

    @Test
    void resendNeverRevealsWhetherTheAddressHasAnAccount() throws Exception {
        String pending = newEmail();
        register(pending, newUsername(), PASSWORD).andExpect(status().isAccepted());
        String verified = newEmail();
        register(verified, newUsername(), PASSWORD).andExpect(status().isAccepted());
        verify(mailbox.latestTokenFor(verified)).andExpect(status().isOk());
        backdateTokens();
        mailbox.clear();

        Set<String> bodies = new HashSet<>();
        for (String email : new String[]{pending, verified, newEmail(), "not-an-email", "x@gmail.com"}) {
            MvcResult r = resend(email).andReturn();
            bodies.add(r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        assertThat(bodies).hasSize(1);
        assertThat(bodies.iterator().next()).startsWith("202 ");
        assertThat(mailbox.sentTo(pending)).hasSize(1);
        assertThat(mailbox.sentTo(verified)).isEmpty();
    }

    @Test
    void anEmailOutageDoesNotBreakRegistrationAndALaterResendRecovers() throws Exception {
        String email = newEmail();
        mailbox.failFromNowOn();

        register(email, newUsername(), PASSWORD).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(email)).isEmpty();

        mailbox.clear();   // outage over
        backdateTokens();
        resend(email).andExpect(status().isAccepted());
        verify(mailbox.latestTokenFor(email)).andExpect(status().isOk());
    }

    // ---- helpers ----

    private String newEmail() {
        return "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "@" + domain;
    }

    private static String newUsername() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /** Pretends the last email went out two minutes ago, so the resend cooldown no longer applies. */
    private void backdateTokens() {
        jdbc.sql("UPDATE one_time_tokens SET created_at = now() - interval '2 minutes'").update();
    }

    private int refreshTokenCount(String email) {
        return jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE user_id = (SELECT id FROM users WHERE email = :e)")
                .param("e", email).query(Integer.class).single();
    }

    private ResultActions register(String email, String username, String password) throws Exception {
        return mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"username\":\"" + username
                        + "\",\"displayName\":\"Test Student\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions login(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions verify(String token) throws Exception {
        return mvc.perform(post("/api/auth/verify-email").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"" + token + "\"}"));
    }

    private ResultActions resend(String email) throws Exception {
        return mvc.perform(post("/api/auth/resend-verification").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}"));
    }
}
