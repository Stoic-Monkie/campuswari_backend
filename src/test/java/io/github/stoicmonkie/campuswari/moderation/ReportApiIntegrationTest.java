package io.github.stoicmonkie.campuswari.moderation;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 9b, the student side: filing reports through the real security chain and the test database.
 * Everything a test writes is rolled back.
 */
@IntegrationTest
class ReportApiIntegrationTest {

    private static final Instant BASE = ApiTestKit.BASE;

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
    private ApiTestKit kit;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        kit = new ApiTestKit(jdbc, users, encoder, props);
    }

    // =====================================================================================
    // Authentication and the happy paths
    // =====================================================================================

    @Test
    void reportingRequiresAuthentication() throws Exception {
        mvc.perform(post("/api/reports").contentType(MediaType.APPLICATION_JSON)
                        .content(body("POST", UUID.randomUUID(), "SPAM", null)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reportingAPostCreatesOneOpenReportAndRepeatingReturnsTheOriginal() throws Exception {
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        User other = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "rude post", BASE);

        String first = report(reporter, body("POST", postId, "HARASSMENT", "  he was rude  "))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andReturn().getResponse().getContentAsString();
        String second = report(reporter, body("post", postId, "SPAM", "changed my mind"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(second, "$.id")).isEqualTo(JsonPath.read(first, "$.id"));
        assertThat(rows(reporter.id())).isEqualTo(1);
        // The repeat did not overwrite the original reason or details, and the details were trimmed.
        assertThat(kit.count("SELECT count(*) FROM reports WHERE reporter_id = :r AND reason = 'HARASSMENT' AND details = 'he was rude'",
                Map.of("r", reporter.id()))).isEqualTo(1);
        // The response names nobody and nothing about the target.
        assertThat(first).doesNotContain(author.id().toString()).doesNotContain("rude post");

        // A different reporter has their own report of the same post.
        report(other, body("POST", postId, "SPAM", null)).andExpect(status().isCreated());
        assertThat(kit.count("SELECT count(*) FROM reports WHERE target_id = :t", Map.of("t", postId))).isEqualTo(2);
    }

    @Test
    void reportingACommentAndAUserWorks() throws Exception {
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID commentId = kit.insertComment(postId, author, "comment", BASE.plusSeconds(1));

        report(reporter, body("COMMENT", commentId, "SPAM", null)).andExpect(status().isCreated());
        report(reporter, body("USER", author.id(), "IMPERSONATION", null)).andExpect(status().isCreated());

        assertThat(rows(reporter.id())).isEqualTo(2);
    }

    @Test
    void blankDetailsAreStoredAsNothing() throws Exception {
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);

        report(reporter, body("POST", postId, "SPAM", "   ")).andExpect(status().isCreated());

        assertThat(kit.count("SELECT count(*) FROM reports WHERE reporter_id = :r AND details IS NULL",
                Map.of("r", reporter.id()))).isEqualTo(1);
    }

    // =====================================================================================
    // Who may file, and what they may point at
    // =====================================================================================

    @Test
    void anUnverifiedAccountCannotReport() throws Exception {
        User author = kit.verifiedUser();
        User unverified = kit.unverifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);

        report(unverified, body("POST", postId, "SPAM", null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        assertThat(rows(unverified.id())).isZero();
    }

    @Test
    void contentTheReporterCannotSeeIsNotFoundSoReportingCannotProbeForIt() throws Exception {
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        User blockedAuthor = kit.verifiedUser();
        User suspendedAuthor = kit.verifiedUser();

        UUID hiddenPost = kit.insertPost(author, "hidden", BASE);
        kit.setPostStatus(hiddenPost, "HIDDEN");
        UUID deletedPost = kit.insertPost(author, "deleted", BASE);
        kit.setPostStatus(deletedPost, "DELETED");
        UUID suspendedPost = kit.insertPost(suspendedAuthor, "by suspended", BASE);
        kit.suspend(suspendedAuthor);
        UUID blockedPost = kit.insertPost(blockedAuthor, "by blocked", BASE);
        block(reporter, blockedAuthor);

        UUID livePost = kit.insertPost(author, "live", BASE);
        UUID hiddenComment = kit.insertComment(livePost, author, "hidden comment", BASE.plusSeconds(1));
        kit.hideComment(hiddenComment);
        UUID blockedComment = kit.insertComment(livePost, blockedAuthor, "by blocked", BASE.plusSeconds(2));
        UUID commentOnHiddenPost = kit.insertComment(hiddenPost, author, "on hidden post", BASE.plusSeconds(3));

        for (UUID postTarget : List.of(hiddenPost, deletedPost, suspendedPost, blockedPost, UUID.randomUUID())) {
            report(reporter, body("POST", postTarget, "SPAM", null)).andExpect(status().isNotFound());
        }
        for (UUID commentTarget : List.of(hiddenComment, blockedComment, commentOnHiddenPost, UUID.randomUUID())) {
            report(reporter, body("COMMENT", commentTarget, "SPAM", null)).andExpect(status().isNotFound());
        }
        assertThat(rows(reporter.id())).isZero();
    }

    @Test
    void reportingAUserHasTheSameRules() throws Exception {
        User reporter = kit.verifiedUser();
        User suspended = kit.verifiedUser();
        kit.suspend(suspended);
        User blocked = kit.verifiedUser();
        block(blocked, reporter);   // the other person blocked the reporter

        report(reporter, body("USER", reporter.id(), "SPAM", null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        report(reporter, body("USER", UUID.randomUUID(), "SPAM", null)).andExpect(status().isNotFound());
        report(reporter, body("USER", suspended.id(), "SPAM", null)).andExpect(status().isNotFound());
        report(reporter, body("USER", blocked.id(), "SPAM", null)).andExpect(status().isNotFound());
        assertThat(rows(reporter.id())).isZero();
    }

    // =====================================================================================
    // Bad input
    // =====================================================================================

    @Test
    void badInputIsRejectedWithoutEchoingItOrWritingAnything() throws Exception {
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);

        String unknownType = report(reporter, body("ALBUM", postId, "SPAM", null))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        String unknownReason = report(reporter, body("POST", postId, "BORING", null))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(unknownType).doesNotContain("ALBUM");
        assertThat(unknownReason).doesNotContain("BORING");

        report(reporter, body("POST", postId, "SPAM", "x".repeat(501))).andExpect(status().isBadRequest());
        report(reporter, "{}").andExpect(status().isBadRequest());
        report(reporter, "{\"targetType\":\"POST\",\"reason\":\"SPAM\"}").andExpect(status().isBadRequest());
        report(reporter, "{\"targetType\":\"POST\",\"targetId\":\"not-a-uuid\",\"reason\":\"SPAM\"}")
                .andExpect(status().isBadRequest());
        report(reporter, body("POST", postId, "SPAM", "bad\u0000control")).andExpect(status().isBadRequest());

        assertThat(rows(reporter.id())).isZero();
    }

    @Test
    void aReporterCannotSetStatusReporterOrResolutionFields() throws Exception {
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        User victim = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);

        for (String extra : List.of("\"status\":\"ACTIONED\"", "\"reporterId\":\"" + victim.id() + "\"",
                "\"resolvedBy\":\"" + victim.id() + "\"", "\"id\":\"" + UUID.randomUUID() + "\"")) {
            report(reporter, "{\"targetType\":\"POST\",\"targetId\":\"" + postId + "\",\"reason\":\"SPAM\"," + extra + "}")
                    .andExpect(status().isBadRequest());
        }
        assertThat(kit.count("SELECT count(*) FROM reports", Map.of())).isZero();
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private ResultActions report(User who, String json) throws Exception {
        return mvc.perform(kit.authed(post("/api/reports"), who).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static String body(String type, UUID targetId, String reason, String details) {
        String detailsPart = details == null ? "" : ",\"details\":\"" + details + "\"";
        return "{\"targetType\":\"" + type + "\",\"targetId\":\"" + targetId + "\",\"reason\":\"" + reason + "\"" + detailsPart + "}";
    }

    private int rows(UUID reporterId) {
        return kit.count("SELECT count(*) FROM reports WHERE reporter_id = :r", Map.of("r", reporterId));
    }

    private void block(User blocker, User blocked) {
        jdbc.sql("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (:a, :b)")
                .param("a", blocker.id()).param("b", blocked.id()).update();
    }
}
