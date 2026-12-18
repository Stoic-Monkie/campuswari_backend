package io.github.stoicmonkie.campuswari.auth;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Refresh rotation, reuse detection, logout, logout-all, the account-state check and the cookie path. */
@IntegrationTest
class RefreshAndLogoutIntegrationTest {

    private static final String PASSWORD = "correct horse battery staple";
    private static final Pattern COOKIE_VALUE = Pattern.compile("cw_refresh=([^;]*)");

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
    private String trustedOrigin;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        domain = props.auth().allowedEmailDomains().get(0);
        trustedOrigin = props.security().cors().allowedOrigins().get(0);
    }

    // =====================================================================================
    // Refresh rotation
    // =====================================================================================

    @Test
    void refreshSpendsTheOldTokenAndIssuesANewOneInTheSameFamily() throws Exception {
        Session first = newSession();

        MvcResult result = refreshWithBody(first.refreshToken()).andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer")).andReturn();
        String newAccess = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
        String newRefresh = JsonPath.read(result.getResponse().getContentAsString(), "$.refreshToken");

        assertThat(newRefresh).isNotEqualTo(first.refreshToken());
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + newAccess))
                .andExpect(status().isOk());

        assertThat(jdbc.sql("SELECT count(DISTINCT family_id) FROM refresh_tokens WHERE user_id = :u")
                .param("u", first.userId()).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT used_at IS NOT NULL FROM refresh_tokens WHERE token_hash = :h")
                .param("h", SecureTokens.hash(first.refreshToken())).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT used_at IS NULL FROM refresh_tokens WHERE token_hash = :h")
                .param("h", SecureTokens.hash(newRefresh)).query(Boolean.class).single()).isTrue();

        // The chain keeps working.
        refreshWithBody(newRefresh).andExpect(status().isOk());
    }

    @Test
    void replayingASpentTokenRevokesTheWholeFamily() throws Exception {
        Session session = newSession();
        String second = refreshBody(session.refreshToken());     // legitimate rotation
        String third = refreshBody(second);                       // and again

        // Someone replays the very first (long spent) token...
        refreshWithBody(session.refreshToken()).andExpect(status().isUnauthorized());

        // ...which kills the newest token too: both parties must log in again.
        refreshWithBody(third).andExpect(status().isUnauthorized());
        assertThat(jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE user_id = :u AND revoked_at IS NULL")
                .param("u", session.userId()).query(Integer.class).single()).isZero();
    }

    @Test
    void reuseInOneFamilyLeavesOtherDevicesAlone() throws Exception {
        Account account = registerAccount();
        Session phone = login(account);
        Session laptop = login(account);
        refreshBody(phone.refreshToken());

        refreshWithBody(phone.refreshToken()).andExpect(status().isUnauthorized());   // replay on the phone family

        refreshWithBody(laptop.refreshToken()).andExpect(status().isOk());
    }

    @Test
    void everyKindOfRefreshFailureLooksIdentical() throws Exception {
        Session expired = newSession();
        jdbc.sql("UPDATE refresh_tokens SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day' WHERE user_id = :u")
                .param("u", expired.userId()).update();
        Session revoked = newSession();
        jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE user_id = :u").param("u", revoked.userId()).update();
        Session suspended = newSession();
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = :u").param("u", suspended.userId()).update();

        Set<String> responses = new HashSet<>();
        for (MvcResult r : List.of(
                refreshWithBody(SecureTokens.generate()).andReturn(),         // well-formed but unknown
                refreshWithBody("garbage").andReturn(),                       // malformed
                refreshWithBody(null).andReturn(),                            // no token in the body
                refreshWithBody(expired.refreshToken()).andReturn(),
                refreshWithBody(revoked.refreshToken()).andReturn(),
                refreshWithBody(suspended.refreshToken()).andReturn())) {
            responses.add(r.getResponse().getStatus() + " " + r.getResponse().getContentAsString());
        }
        assertThat(responses).hasSize(1);
        assertThat(responses.iterator().next()).startsWith("401 ").contains(AuthController.INVALID_REFRESH);

        // A suspended user's family is revoked, not merely refused.
        assertThat(jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE user_id = :u AND revoked_at IS NULL")
                .param("u", suspended.userId()).query(Integer.class).single()).isZero();
    }

    @Test
    void refreshWithoutAnyBodyOrCookieIsA401NotA500() throws Exception {
        mvc.perform(post("/api/auth/refresh")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    // =====================================================================================
    // Logout
    // =====================================================================================

    @Test
    void logoutRevokesThatLoginOnly() throws Exception {
        Account account = registerAccount();
        Session phone = login(account);
        Session laptop = login(account);

        logoutWithBody(phone.refreshToken()).andExpect(status().isNoContent());

        refreshWithBody(phone.refreshToken()).andExpect(status().isUnauthorized());
        refreshWithBody(laptop.refreshToken()).andExpect(status().isOk());
    }

    @Test
    void logoutNeverRevealsWhetherATokenExists() throws Exception {
        logoutWithBody(SecureTokens.generate()).andExpect(status().isNoContent());
        logoutWithBody("garbage").andExpect(status().isNoContent());
        logoutWithBody(null).andExpect(status().isNoContent());
        mvc.perform(post("/api/auth/logout")).andExpect(status().isNoContent());
    }

    @Test
    void logoutAllRequiresAToken() throws Exception {
        mvc.perform(post("/api/auth/logout-all")).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutAllEndsEverySessionIncludingAccessTokens() throws Exception {
        Account account = registerAccount();
        Session phone = login(account);
        Session laptop = login(account);
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isOk());

        Thread.sleep(1100);   // access tokens carry whole-second timestamps; see AccountStateJwtDecoder
        mvc.perform(post("/api/auth/logout-all").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isNoContent());

        refreshWithBody(phone.refreshToken()).andExpect(status().isUnauthorized());
        refreshWithBody(laptop.refreshToken()).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + laptop.accessToken()))
                .andExpect(status().isUnauthorized());

        // Signing in again afterwards works as normal.
        Session fresh = login(account);
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + fresh.accessToken()))
                .andExpect(status().isOk());
    }

    // =====================================================================================
    // Access tokens are checked against the account on every request
    // =====================================================================================

    @Test
    void anAccessTokenIssuedBeforeTheLastCredentialChangeIsRejected() throws Exception {
        Session session = newSession();
        jdbc.sql("UPDATE users SET password_changed_at = now() + interval '1 hour' WHERE id = :u")
                .param("u", session.userId()).update();

        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aSuspendedUsersAccessTokenStopsWorkingImmediately() throws Exception {
        Session session = newSession();
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isOk());

        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = :u").param("u", session.userId()).update();

        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isUnauthorized());
    }

    // =====================================================================================
    // Web clients: the httpOnly cookie and its CSRF defence
    // =====================================================================================

    @Test
    void cookieLoginSetsALockedDownCookieAndKeepsTheTokenOutOfTheBody() throws Exception {
        Account account = registerAccount();

        MvcResult result = mvc.perform(withOrigin(post("/api/auth/login"), trustedOrigin)
                        .contentType(MediaType.APPLICATION_JSON).content(loginJson(account, "COOKIE")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").exists())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("cw_refresh=")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Secure")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Strict")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/auth")))
                .andReturn();

        String cookieToken = cookieValue(result);
        assertThat(SecureTokens.looksLikeToken(cookieToken)).isTrue();
        assertThat(jdbc.sql("SELECT count(*) FROM refresh_tokens WHERE token_hash = :h")
                .param("h", SecureTokens.hash(cookieToken)).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void cookieLoginFromAnUntrustedOriginIsRefusedBeforeTheyPasswordIsChecked() throws Exception {
        Account account = registerAccount();

        mvc.perform(withOrigin(post("/api/auth/login"), "https://evil.example")
                        .contentType(MediaType.APPLICATION_JSON).content(loginJson(account, "COOKIE")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login")   // no Origin header at all
                        .contentType(MediaType.APPLICATION_JSON).content(loginJson(account, "COOKIE")))
                .andExpect(status().isForbidden());

        assertThat(users.findByEmail(account.email()).orElseThrow().lastLoginAt()).isNull();
    }

    @Test
    void anUnknownDeliveryOptionIsRejected() throws Exception {
        Account account = registerAccount();

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(account, "CARRIER_PIGEON")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cookieRefreshRotatesTheCookie() throws Exception {
        String token = cookieLogin(registerAccount());

        MvcResult result = mvc.perform(withOrigin(post("/api/auth/refresh"), trustedOrigin)
                        .cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
                .andReturn();

        assertThat(cookieValue(result)).isNotEqualTo(token);
        assertThat(SecureTokens.looksLikeToken(cookieValue(result))).isTrue();
    }

    @Test
    void cookieRefreshWithoutATrustedOriginIsForbiddenAndDoesNotSpendTheToken() throws Exception {
        String token = cookieLogin(registerAccount());

        mvc.perform(post("/api/auth/refresh").cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isForbidden());
        mvc.perform(withOrigin(post("/api/auth/refresh"), "https://evil.example")
                        .cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isForbidden());

        // Still valid for the real site.
        mvc.perform(withOrigin(post("/api/auth/refresh"), trustedOrigin).cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isOk());
    }

    @Test
    void aFailedCookieRefreshClearsTheCookie() throws Exception {
        mvc.perform(withOrigin(post("/api/auth/refresh"), trustedOrigin)
                        .cookie(new Cookie("cw_refresh", SecureTokens.generate())))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
    }

    @Test
    void theCookieWinsOverABodyToken() throws Exception {
        Account account = registerAccount();
        String cookieToken = cookieLogin(account);
        Session other = login(account);

        mvc.perform(withOrigin(post("/api/auth/refresh"), trustedOrigin)
                        .cookie(new Cookie("cw_refresh", cookieToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + other.refreshToken() + "\"}"))
                .andExpect(status().isOk());

        // The body token was never touched.
        assertThat(jdbc.sql("SELECT used_at IS NULL FROM refresh_tokens WHERE token_hash = :h")
                .param("h", SecureTokens.hash(other.refreshToken())).query(Boolean.class).single()).isTrue();
    }

    @Test
    void cookieLogoutRevokesAndClearsTheCookie() throws Exception {
        String token = cookieLogin(registerAccount());

        mvc.perform(withOrigin(post("/api/auth/logout"), trustedOrigin).cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

        mvc.perform(withOrigin(post("/api/auth/refresh"), trustedOrigin).cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void cookieLogoutFromAnUntrustedOriginDoesNothing() throws Exception {
        String token = cookieLogin(registerAccount());

        mvc.perform(withOrigin(post("/api/auth/logout"), "https://evil.example").cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isForbidden());

        mvc.perform(withOrigin(post("/api/auth/refresh"), trustedOrigin).cookie(new Cookie("cw_refresh", token)))
                .andExpect(status().isOk());
    }

    @Test
    void corsAllowsCredentialsOnlyForTheConfiguredOrigin() throws Exception {
        mvc.perform(withOrigin(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .options("/api/auth/refresh"), trustedOrigin)
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", trustedOrigin))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));

        mvc.perform(withOrigin(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .options("/api/auth/refresh"), "https://evil.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private record Account(String email, String username) {
    }

    private record Session(UUID userId, String accessToken, String refreshToken) {
    }

    private Account registerAccount() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Account account = new Account("s" + suffix + "@" + domain, "u" + suffix);
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + account.email() + "\",\"username\":\"" + account.username()
                                + "\",\"displayName\":\"Test Student\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isAccepted());
        jdbc.sql("UPDATE users SET email_verified_at = now() WHERE email = :e").param("e", account.email()).update();
        return account;
    }

    private Session newSession() throws Exception {
        return login(registerAccount());
    }

    private Session login(Account account) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(account, "BODY")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new Session(users.findByEmail(account.email()).orElseThrow().id(),
                JsonPath.read(body, "$.accessToken"), JsonPath.read(body, "$.refreshToken"));
    }

    private String cookieLogin(Account account) throws Exception {
        MvcResult result = mvc.perform(withOrigin(post("/api/auth/login"), trustedOrigin)
                        .contentType(MediaType.APPLICATION_JSON).content(loginJson(account, "COOKIE")))
                .andExpect(status().isOk()).andReturn();
        return cookieValue(result);
    }

    private static String loginJson(Account account, String delivery) {
        return "{\"email\":\"" + account.email() + "\",\"password\":\"" + PASSWORD + "\",\"delivery\":\"" + delivery + "\"}";
    }

    private static MockHttpServletRequestBuilder withOrigin(MockHttpServletRequestBuilder request, String origin) {
        return request.header(HttpHeaders.ORIGIN, origin);
    }

    private static String cookieValue(MvcResult result) {
        Matcher m = COOKIE_VALUE.matcher(String.valueOf(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)));
        assertThat(m.find()).as("Set-Cookie carries cw_refresh").isTrue();
        return m.group(1);
    }

    private ResultActions refreshWithBody(String refreshToken) throws Exception {
        MockHttpServletRequestBuilder request = post("/api/auth/refresh");
        if (refreshToken != null) {
            request.contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refreshToken + "\"}");
        } else {
            request.contentType(MediaType.APPLICATION_JSON).content("{}");
        }
        return mvc.perform(request);
    }

    private String refreshBody(String refreshToken) throws Exception {
        String body = refreshWithBody(refreshToken).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.refreshToken");
    }

    private ResultActions logoutWithBody(String refreshToken) throws Exception {
        String json = refreshToken == null ? "{}" : "{\"refreshToken\":\"" + refreshToken + "\"}";
        return mvc.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON).content(json));
    }
}
