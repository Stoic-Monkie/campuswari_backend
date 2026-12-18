package io.github.stoicmonkie.campuswari.abuse;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.support.RecordingEmailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 6 through the real security chain and the test database: per-address and per-account rate
 * limits, which address counts as "the client", the audit trail, and the owner notice.
 *
 * <p>The test configuration switches rate limiting off for every other test class; this one switches it
 * on, with small limits so they can be reached. The limiter lives in the application context and is not
 * rolled back between tests, so each test uses fresh addresses and fresh emails.
 */
@IntegrationTest
@TestPropertySource(properties = {
        "app.abuse.enabled=true",
        "app.abuse.trusted-proxies=10.9.9.9",
        "app.abuse.limits.login-ip.capacity=3",
        "app.abuse.limits.login-ip.period=1h",
        "app.abuse.limits.login-account.capacity=2",
        "app.abuse.limits.login-account.period=1h",
        "app.abuse.limits.email-account.capacity=2",
        "app.abuse.limits.email-account.period=1h",
        "app.abuse.limits.post-create-user.capacity=2",
        "app.abuse.limits.post-create-user.period=1h",
        "app.abuse.limits.comment-create-user.capacity=2",
        "app.abuse.limits.comment-create-user.period=1h",
        "app.abuse.limits.like-user.capacity=3",
        "app.abuse.limits.like-user.period=1h",
        "app.abuse.limits.register-account.capacity=10",
        "app.abuse.limits.register-account.period=1h"
})
class AbuseProtectionIntegrationTest {

    private static final String PASSWORD = "correct horse battery staple";
    private static final String WRONG = "wrong-password-1";
    private static final AtomicInteger NEXT_ADDRESS = new AtomicInteger(1);

    @Autowired
    private WebApplicationContext context;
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

    // =====================================================================================
    // Per-address limits
    // =====================================================================================

    @Test
    void loginsFromOneAddressAreRefusedAfterTheBurstWithRetryAfter() throws Exception {
        String ip = freshIp();
        for (int i = 0; i < 3; i++) {
            login(newEmail(), WRONG, ip).andExpect(status().isUnauthorized());
        }
        int failuresBefore = auditCount("LOGIN_FAILURE");

        MvcResult refused = login(newEmail(), WRONG, ip)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.status").value(429))
                .andReturn();

        assertThat(Long.parseLong(refused.getResponse().getHeader("Retry-After"))).isPositive();
        // Refused before any password work or database lookup: no new failure was recorded.
        assertThat(auditCount("LOGIN_FAILURE")).isEqualTo(failuresBefore);
        // Another address is unaffected.
        login(newEmail(), WRONG, freshIp()).andExpect(status().isUnauthorized());
    }

    @Test
    void firstRefusalOfAnEpisodeIsAuditedOnce_notEveryRefusedRequest() throws Exception {
        String ip = freshIp();
        for (int i = 0; i < 3; i++) {
            login(newEmail(), WRONG, ip).andExpect(status().isUnauthorized());
        }
        login(newEmail(), WRONG, ip).andExpect(status().isTooManyRequests());
        login(newEmail(), WRONG, ip).andExpect(status().isTooManyRequests());
        login(newEmail(), WRONG, ip).andExpect(status().isTooManyRequests());

        AuditRow row = lastAudit("RATE_LIMITED");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE event = 'RATE_LIMITED' AND host(ip_address) = :ip")
                .param("ip", ip).query(Integer.class).single()).isEqualTo(1);
        assertThat(row.userId()).isNull();
        assertThat(row.metadata()).contains("login-ip");
    }

    @Test
    void aClientCannotEscapeItsLimitByTypingXForwardedFor() throws Exception {
        String ip = freshIp();   // not a trusted proxy
        for (int i = 0; i < 3; i++) {
            login(newEmail(), WRONG, ip, "X-Forwarded-For", "203.0.113." + (i + 1)).andExpect(status().isUnauthorized());
        }
        login(newEmail(), WRONG, ip, "X-Forwarded-For", "203.0.113.200").andExpect(status().isTooManyRequests());
    }

    @Test
    void behindATrustedProxyTheRealClientIsCounted_andLeftSideSpoofsAreIgnored() throws Exception {
        String proxy = "10.9.9.9";
        String client = freshIp();
        for (int i = 0; i < 3; i++) {
            // The client typed a fake address on the left; the proxy appended the real one on the right.
            login(newEmail(), WRONG, proxy, "X-Forwarded-For", "192.0.2." + (i + 1) + ", " + client)
                    .andExpect(status().isUnauthorized());
        }
        login(newEmail(), WRONG, proxy, "X-Forwarded-For", "192.0.2.99, " + client).andExpect(status().isTooManyRequests());
        // A different real client behind the same proxy is not affected.
        login(newEmail(), WRONG, proxy, "X-Forwarded-For", freshIp()).andExpect(status().isUnauthorized());
    }

    @Test
    void theResolvedAddressIsWhatTheAuditTrailAndRefreshTokensRecord() throws Exception {
        Account account = registerVerified();
        String client = freshIp();

        login(account.email(), PASSWORD, "10.9.9.9", "X-Forwarded-For", client).andExpect(status().isOk());

        assertThat(lastAudit("LOGIN_SUCCESS").ip()).isEqualTo(client);
        assertThat(jdbc.sql("SELECT host(ip_address) FROM refresh_tokens WHERE user_id = :id")
                .param("id", account.id()).query(String.class).single()).isEqualTo(client);
    }

    // =====================================================================================
    // Per-account limits
    // =====================================================================================

    @Test
    void theAccountLimitHoldsAcrossAddresses_andLooksTheSameForRealAndInventedAccounts() throws Exception {
        Account real = registerVerified();
        String invented = newEmail();

        for (String email : List.of(real.email(), invented)) {
            login(email, WRONG, freshIp()).andExpect(status().isUnauthorized());
            login(email, WRONG, freshIp()).andExpect(status().isUnauthorized());
            login(email, WRONG, freshIp())
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        }
    }

    @Test
    void emailSendingEndpointsAreLimitedPerAccount_identicallyForKnownAndUnknownAddresses() throws Exception {
        Account known = registerVerified();
        String unknown = newEmail();

        for (String email : List.of(known.email(), unknown)) {
            forgot(email, freshIp()).andExpect(status().isAccepted());
            forgot(email, freshIp()).andExpect(status().isAccepted());
            forgot(email, freshIp()).andExpect(status().isTooManyRequests());
        }
    }

    @Test
    void creatingPostsIsLimitedPerAccount_otherAccountsAreUnaffected() throws Exception {
        String busy = accessTokenOfNewAccount();
        String quiet = accessTokenOfNewAccount();

        for (int i = 0; i < 2; i++) {
            send("/api/posts", freshIp(), "{\"content\":\"post " + i + "\"}", "Authorization", "Bearer " + busy)
                    .andExpect(status().isCreated());
        }
        send("/api/posts", freshIp(), "{\"content\":\"one too many\"}", "Authorization", "Bearer " + busy)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        // Switching address does not help: the limit follows the account.
        send("/api/posts", freshIp(), "{\"content\":\"from another address\"}", "Authorization", "Bearer " + busy)
                .andExpect(status().isTooManyRequests());

        send("/api/posts", freshIp(), "{\"content\":\"my first\"}", "Authorization", "Bearer " + quiet)
                .andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT count(*) FROM posts").query(Integer.class).single()).isEqualTo(3);
        assertThat(lastAudit("RATE_LIMITED").metadata()).contains("post-create-user");
    }

    @Test
    void commentingIsLimitedPerAccount_otherAccountsAreUnaffected() throws Exception {
        String busy = accessTokenOfNewAccount();
        String quiet = accessTokenOfNewAccount();
        String path = "/api/posts/" + somePost() + "/comments";

        for (int i = 0; i < 2; i++) {
            send(path, freshIp(), "{\"content\":\"comment " + i + "\"}", "Authorization", "Bearer " + busy)
                    .andExpect(status().isCreated());
        }
        send(path, freshIp(), "{\"content\":\"one too many\"}", "Authorization", "Bearer " + busy)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        send(path, freshIp(), "{\"content\":\"my first\"}", "Authorization", "Bearer " + quiet)
                .andExpect(status().isCreated());
        assertThat(jdbc.sql("SELECT count(*) FROM comments").query(Integer.class).single()).isEqualTo(3);
        assertThat(lastAudit("RATE_LIMITED").metadata()).contains("comment-create-user");
    }

    @Test
    void likingAndUnlikingShareOneLimitPerAccount() throws Exception {
        String busy = accessTokenOfNewAccount();
        String quiet = accessTokenOfNewAccount();
        String path = "/api/posts/" + somePost() + "/like";

        call(put(path), busy).andExpect(status().isOk());
        call(delete(path), busy).andExpect(status().isOk());
        call(put(path), busy).andExpect(status().isOk());
        // Three toggles used the whole allowance, whichever direction they went.
        call(delete(path), busy).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        call(put(path), busy).andExpect(status().isTooManyRequests());

        call(put(path), quiet).andExpect(status().isOk());
        assertThat(lastAudit("RATE_LIMITED").metadata()).contains("like-user");
    }

    @Test
    void getRequestsAndOtherApiPathsAreNotRateLimitedByTheAuthFilter() throws Exception {
        String ip = freshIp();
        for (int i = 0; i < 10; i++) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/users/me")
                            .with(r -> {
                                r.setRemoteAddr(ip);
                                return r;
                            }))
                    .andExpect(status().isUnauthorized());   // never 429
        }
    }

    // =====================================================================================
    // Audit trail
    // =====================================================================================

    @Test
    void successfulLoginIsAudited() throws Exception {
        Account account = registerVerified();
        String ip = freshIp();

        login(account.email(), PASSWORD, ip, "User-Agent", "AuditTest/1.0").andExpect(status().isOk());

        AuditRow row = lastAudit("LOGIN_SUCCESS");
        assertThat(row.userId()).isEqualTo(account.id());
        assertThat(row.ip()).isEqualTo(ip);
        assertThat(row.userAgent()).isEqualTo("AuditTest/1.0");
    }

    @Test
    void wrongPasswordIsAudited_withoutTheEmailOrThePassword() throws Exception {
        Account account = registerVerified();

        login(account.email(), WRONG, freshIp()).andExpect(status().isUnauthorized());

        AuditRow row = lastAudit("LOGIN_FAILURE");
        assertThat(row.userId()).isEqualTo(account.id());
        assertThat(row.metadata()).contains("wrong_password").contains("\"attempts\"");
        assertThat(row.metadata()).doesNotContain(account.email()).doesNotContain(WRONG);
    }

    @Test
    void loginForAnUnknownAccountIsAudited_withNoUserAndNoEmail() throws Exception {
        String email = newEmail();

        login(email, WRONG, freshIp()).andExpect(status().isUnauthorized());

        AuditRow row = lastAudit("LOGIN_FAILURE");
        assertThat(row.userId()).isNull();
        assertThat(row.metadata()).contains("unknown_account");
        assertThat(row.metadata()).doesNotContain(email).doesNotContain(email.substring(0, email.indexOf('@')));
    }

    @Test
    void lockoutIsAudited() throws Exception {
        Account account = registerVerified();
        jdbc.sql("UPDATE users SET failed_login_attempts = 4 WHERE id = :id").param("id", account.id()).update();

        login(account.email(), WRONG, freshIp()).andExpect(status().isUnauthorized());

        AuditRow row = lastAudit("ACCOUNT_LOCKED");
        assertThat(row.userId()).isEqualTo(account.id());
        assertThat(row.metadata()).contains("\"attempts\"");
    }

    @Test
    void correctPasswordOnAnUnverifiedAccountIsAuditedAsBlocked() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD, freshIp()).andExpect(status().isAccepted());

        login(email, PASSWORD, freshIp()).andExpect(status().isForbidden());

        assertThat(lastAudit("LOGIN_BLOCKED").metadata()).contains("email_unverified");
    }

    @Test
    void reusingASpentRefreshTokenIsAudited_andTheFamilyStaysRevoked() throws Exception {
        Account account = registerVerified();
        String first = JsonPath.read(login(account.email(), PASSWORD, freshIp()).andReturn().getResponse()
                .getContentAsString(), "$.refreshToken");

        String second = JsonPath.read(refresh(first, freshIp()).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(), "$.refreshToken");
        refresh(first, freshIp()).andExpect(status().isUnauthorized());   // replay of the spent token

        AuditRow row = lastAudit("REFRESH_TOKEN_REUSE");
        assertThat(row.userId()).isEqualTo(account.id());
        assertThat(row.metadata()).contains("familyId");
        assertThat(row.metadata()).doesNotContain(first).doesNotContain(second);
        refresh(second, freshIp()).andExpect(status().isUnauthorized());   // the whole family is gone
    }

    @Test
    void logoutAllIsAudited() throws Exception {
        Account account = registerVerified();
        String access = JsonPath.read(login(account.email(), PASSWORD, freshIp()).andReturn().getResponse()
                .getContentAsString(), "$.accessToken");

        send("/api/auth/logout-all", freshIp(), "", "Authorization", "Bearer " + access)
                .andExpect(status().isNoContent());

        assertThat(lastAudit("LOGOUT_ALL").userId()).isEqualTo(account.id());
    }

    @Test
    void emailVerificationIsAudited() throws Exception {
        String email = newEmail();
        register(email, newUsername(), PASSWORD, freshIp()).andExpect(status().isAccepted());

        send("/api/auth/verify-email", freshIp(), "{\"token\":\"" + mailbox.latestTokenFor(email) + "\"}")
                .andExpect(status().isOk());

        AuditRow row = lastAudit("EMAIL_VERIFIED");
        assertThat(row.userId()).isNotNull();
        assertThat(row.metadata()).isEqualTo("{}");
    }

    @Test
    void passwordResetRequestAndCompletionAreAudited_withoutTokensOrPasswords() throws Exception {
        Account account = registerVerified();
        mailbox.clear();

        forgot(account.email(), freshIp()).andExpect(status().isAccepted());
        assertThat(lastAudit("PASSWORD_RESET_REQUESTED").userId()).isEqualTo(account.id());

        String token = mailbox.latestTokenFor(account.email());
        String newPassword = "a different long passphrase 77";
        send("/api/auth/reset-password", freshIp(),
                "{\"token\":\"" + token + "\",\"password\":\"" + newPassword + "\"}").andExpect(status().isOk());

        AuditRow row = lastAudit("PASSWORD_RESET");
        assertThat(row.userId()).isEqualTo(account.id());
        assertThat(row.metadata()).doesNotContain(token).doesNotContain(newPassword);
    }

    // =====================================================================================
    // "Someone tried to register" notice
    // =====================================================================================

    @Test
    void theOwnerOfAVerifiedAccountGetsOneNoticePerDay_andTheCallerSeesNothingDifferent() throws Exception {
        Account owner = registerVerified();
        mailbox.clear();
        String attackerPassword = "attacker-passphrase-123";
        String attackerUsername = newUsername();

        MvcResult attempt = register(owner.email(), attackerUsername, attackerPassword, freshIp()).andReturn();
        MvcResult brandNew = register(newEmail(), newUsername(), PASSWORD, freshIp()).andReturn();

        // Indistinguishable to the caller...
        assertThat(attempt.getResponse().getStatus()).isEqualTo(202).isEqualTo(brandNew.getResponse().getStatus());
        assertThat(attempt.getResponse().getContentAsString()).isEqualTo(brandNew.getResponse().getContentAsString());

        // ...but the owner is told, with nothing actionable for an attacker and nothing about them.
        var notices = mailbox.sentTo(owner.email());
        assertThat(notices).hasSize(1);
        assertThat(notices.get(0).subject()).contains("Someone tried to register");
        assertThat(notices.get(0).body()).doesNotContain("token=").doesNotContain(attackerPassword)
                .doesNotContain(attackerUsername);
        assertThat(auditCount("REGISTRATION_ON_EXISTING_ACCOUNT")).isEqualTo(1);

        // Capped: a second attempt the same day sends nothing more.
        register(owner.email(), newUsername(), attackerPassword, freshIp()).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(owner.email())).hasSize(1);
        assertThat(auditCount("REGISTRATION_ON_EXISTING_ACCOUNT")).isEqualTo(1);

        // A day later the owner may be told again.
        jdbc.sql("UPDATE audit_log SET created_at = now() - interval '25 hours' WHERE event = 'REGISTRATION_ON_EXISTING_ACCOUNT'")
                .update();
        register(owner.email(), newUsername(), attackerPassword, freshIp()).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(owner.email())).hasSize(2);

        // The account itself is untouched.
        login(owner.email(), PASSWORD, freshIp()).andExpect(status().isOk());
    }

    @Test
    void unverifiedAndSuspendedAccountsGetNoNotice() throws Exception {
        // Unverified: the existing behaviour (a fresh verification link) is unchanged.
        String pending = newEmail();
        register(pending, newUsername(), PASSWORD, freshIp()).andExpect(status().isAccepted());
        jdbc.sql("UPDATE one_time_tokens SET created_at = now() - interval '2 minutes'").update();
        mailbox.clear();
        register(pending, newUsername(), PASSWORD, freshIp()).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(pending)).hasSize(1);
        assertThat(mailbox.sentTo(pending).get(0).subject()).contains("Verify");

        // Suspended: nothing at all.
        Account suspended = registerVerified();
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = :id").param("id", suspended.id()).update();
        mailbox.clear();
        register(suspended.email(), newUsername(), PASSWORD, freshIp()).andExpect(status().isAccepted());
        assertThat(mailbox.sentTo(suspended.email())).isEmpty();

        assertThat(auditCount("REGISTRATION_ON_EXISTING_ACCOUNT")).isZero();
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private String accessTokenOfNewAccount() throws Exception {
        Account account = registerVerified();
        return JsonPath.read(login(account.email(), PASSWORD, freshIp()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.accessToken");
    }

    /** A live post by a fresh verified account, written straight to the database. */
    private UUID somePost() throws Exception {
        Account author = registerVerified();
        return jdbc.sql("INSERT INTO posts (author_id, content) VALUES (:a, 'a post') RETURNING id")
                .param("a", author.id()).query(UUID.class).single();
    }

    /** Sends a bodiless request (PUT or DELETE) with a bearer token, from a fresh client address. */
    private ResultActions call(MockHttpServletRequestBuilder request, String accessToken) throws Exception {
        String ip = freshIp();
        return mvc.perform(request.header("Authorization", "Bearer " + accessToken).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }));
    }

    private record Account(UUID id, String email, String username) {
    }

    private record AuditRow(UUID userId, String ip, String userAgent, String metadata) {
    }

    private Account registerVerified() throws Exception {
        String email = newEmail();
        String username = newUsername();
        register(email, username, PASSWORD, freshIp()).andExpect(status().isAccepted());
        jdbc.sql("UPDATE users SET email_verified_at = now() WHERE email = :e").param("e", email).update();
        UUID id = jdbc.sql("SELECT id FROM users WHERE email = :e").param("e", email).query(UUID.class).single();
        return new Account(id, email, username);
    }

    /** A distinct client address per call, from the 198.18.0.0/15 benchmarking range. */
    private static String freshIp() {
        int n = NEXT_ADDRESS.getAndIncrement();
        return "198.18." + (n / 250 % 250) + "." + (n % 250 + 1);
    }

    private String newEmail() {
        return "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + "@" + domain;
    }

    private static String newUsername() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /** POSTs JSON as if from {@code remoteAddr}; extra arguments are header name/value pairs. */
    private ResultActions send(String path, String remoteAddr, String json, String... headers) throws Exception {
        MockHttpServletRequestBuilder request = post(path).contentType(MediaType.APPLICATION_JSON).content(json)
                .with(r -> {
                    r.setRemoteAddr(remoteAddr);
                    return r;
                });
        for (int i = 0; i < headers.length; i += 2) {
            request = request.header(headers[i], headers[i + 1]);
        }
        return mvc.perform(request);
    }

    private ResultActions login(String email, String password, String remoteAddr, String... headers) throws Exception {
        return send("/api/auth/login", remoteAddr,
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", headers);
    }

    private ResultActions register(String email, String username, String password, String remoteAddr) throws Exception {
        return send("/api/auth/register", remoteAddr, "{\"email\":\"" + email + "\",\"username\":\"" + username
                + "\",\"displayName\":\"Test Student\",\"password\":\"" + password + "\"}");
    }

    private ResultActions forgot(String email, String remoteAddr) throws Exception {
        return send("/api/auth/forgot-password", remoteAddr, "{\"email\":\"" + email + "\"}");
    }

    private ResultActions refresh(String refreshToken, String remoteAddr) throws Exception {
        return send("/api/auth/refresh", remoteAddr, "{\"refreshToken\":\"" + refreshToken + "\"}");
    }

    private int auditCount(String event) {
        return jdbc.sql("SELECT count(*) FROM audit_log WHERE event = :e").param("e", event)
                .query(Integer.class).single();
    }

    private AuditRow lastAudit(String event) {
        return jdbc.sql("""
                        SELECT user_id, host(ip_address) AS ip, user_agent, CAST(metadata AS text) AS metadata
                        FROM audit_log WHERE event = :e ORDER BY id DESC LIMIT 1""")
                .param("e", event)
                .query((rs, n) -> new AuditRow(rs.getObject("user_id", UUID.class), rs.getString("ip"),
                        rs.getString("user_agent"), rs.getString("metadata")))
                .optional()
                .orElseThrow(() -> new AssertionError("no audit row for " + event));
    }
}
