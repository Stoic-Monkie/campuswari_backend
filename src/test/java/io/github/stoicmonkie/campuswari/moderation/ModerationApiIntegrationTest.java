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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 9b, the staff side: who may use the admin routes, reading and resolving reports, hiding and
 * unhiding content with exact counters, suspending and reinstating accounts, and the audit trail. Runs
 * through the real security chain and the test database; everything a test writes is rolled back.
 */
@IntegrationTest
class ModerationApiIntegrationTest {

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
    // Who may use the admin routes
    // =====================================================================================

    @Test
    void everyAdminRouteRequiresAuthentication() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(get("/api/admin/reports")).andExpect(status().isUnauthorized());
        for (String path : List.of("/reports/" + id + "/resolve", "/posts/" + id + "/hide", "/posts/" + id + "/unhide",
                "/comments/" + id + "/hide", "/comments/" + id + "/unhide", "/users/" + id + "/suspend",
                "/users/" + id + "/reinstate")) {
            mvc.perform(post("/api/admin" + path).contentType(MediaType.APPLICATION_JSON).content("{\"resolution\":\"ACTIONED\"}"))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void aStudentGetsForbiddenOnEveryAdminRouteAndNothingChanges() throws Exception {
        User student = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID commentId = kit.insertComment(postId, author, "comment", BASE.plusSeconds(1));
        UUID reportId = insertReport(student, "POST", postId, BASE);

        mvc.perform(kit.authed(get("/api/admin/reports"), student)).andExpect(status().isForbidden());
        for (String path : List.of("/reports/" + reportId + "/resolve", "/posts/" + postId + "/hide",
                "/posts/" + postId + "/unhide", "/comments/" + commentId + "/hide", "/comments/" + commentId + "/unhide",
                "/users/" + author.id() + "/suspend", "/users/" + author.id() + "/reinstate")) {
            mvc.perform(kit.authed(post("/api/admin" + path), student).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"resolution\":\"ACTIONED\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        assertThat(kit.postStatus(postId)).isEqualTo("VISIBLE");
        assertThat(kit.commentStatus(commentId)).isEqualTo("VISIBLE");
        assertThat(reportStatus(reportId)).isEqualTo("OPEN");
        assertThat(userStatus(author)).isEqualTo("ACTIVE");
    }

    @Test
    void aTokenThatOnlyClaimsAStaffRoleIsNotEnough() throws Exception {
        User student = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);

        // The signed token says ADMIN, the database says STUDENT: the database wins.
        String claimsAdmin = kit.tokenFor(student.id(), "ADMIN");
        mvc.perform(post("/api/admin/posts/" + postId + "/hide").header(HttpHeaders.AUTHORIZATION, "Bearer " + claimsAdmin))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/" + author.id() + "/suspend").header(HttpHeaders.AUTHORIZATION, "Bearer " + claimsAdmin))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/reports").header(HttpHeaders.AUTHORIZATION, "Bearer " + kit.tokenFor(student.id(), "MODERATOR")))
                .andExpect(status().isForbidden());

        assertThat(kit.postStatus(postId)).isEqualTo("VISIBLE");
        assertThat(userStatus(author)).isEqualTo("ACTIVE");
    }

    @Test
    void aSuspendedModeratorIsOutAtOnce() throws Exception {
        User mod = staff("MODERATOR");
        kit.suspend(mod);

        mvc.perform(kit.authed(get("/api/admin/reports"), mod)).andExpect(status().isUnauthorized());
    }

    // =====================================================================================
    // Reports: reading and resolving
    // =====================================================================================

    @Test
    void staffReadTheOpenQueueOldestFirstWithAPreviewOfWhatWasReported() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "the reported post", BASE);
        UUID older = insertReport(reporter, "POST", postId, BASE.plusSeconds(10));
        UUID newer = insertReport(reporter, "USER", author.id(), BASE.plusSeconds(20));

        String body = mvc.perform(kit.authed(get("/api/admin/reports"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].targetPreview").value("the reported post"))
                .andExpect(jsonPath("$.items[0].targetStatus").value("VISIBLE"))
                .andExpect(jsonPath("$.items[0].reporterUsername").value(reporter.username()))
                .andExpect(jsonPath("$.items[1].targetPreview").value(author.username()))
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(body, "$.items[*].id");
        assertThat(ids).containsExactly(older.toString(), newer.toString());
        assertThat(body).doesNotContain("passwordHash").doesNotContain("@example.edu");

        // Staff still see content that has since been hidden, and its state.
        kit.setPostStatus(postId, "HIDDEN");
        mvc.perform(kit.authed(get("/api/admin/reports"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].targetStatus").value("HIDDEN"))
                .andExpect(jsonPath("$.items[0].targetPreview").value("the reported post"));
    }

    @Test
    void theQueuePagesWithoutSkippingOrRepeating() throws Exception {
        User mod = staff("MODERATOR");
        User reporter = kit.verifiedUser();
        User author = kit.verifiedUser();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            UUID postId = kit.insertPost(author, "post " + i, BASE);
            expected.add(insertReport(reporter, "POST", postId, BASE.plusSeconds(i)).toString());
        }

        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            MockHttpServletRequestBuilder request = get("/api/admin/reports").param("limit", "2");
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(kit.authed(request, mod)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            List<String> page = JsonPath.read(body, "$.items[*].id");
            seen.addAll(page);
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(seen).containsExactlyElementsOf(expected);
        assertThat(pages).isEqualTo(2);
    }

    @Test
    void theStatusFilterWorksAndAnInvalidOneIsRejected() throws Exception {
        User mod = staff("MODERATOR");
        User reporter = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID reportId = insertReport(reporter, "POST", postId, BASE);

        mvc.perform(kit.authed(get("/api/admin/reports").param("status", "ACTIONED"), mod))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(kit.authed(post("/api/admin/reports/" + reportId + "/resolve"), mod)
                .contentType(MediaType.APPLICATION_JSON).content("{\"resolution\":\"actioned\"}")).andExpect(status().isNoContent());
        mvc.perform(kit.authed(get("/api/admin/reports").param("status", "actioned"), mod))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(kit.authed(get("/api/admin/reports"), mod))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(kit.authed(get("/api/admin/reports").param("status", "WHATEVER"), mod))
                .andExpect(status().isBadRequest());
        mvc.perform(kit.authed(get("/api/admin/reports").param("cursor", "garbage"), mod))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    @Test
    void resolvingARecordsWhoAndWhenAuditsItAndCannotBeDoneTwice() throws Exception {
        User mod = staff("MODERATOR");
        User reporter = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID reportId = insertReport(reporter, "POST", kit.insertPost(author, "post", BASE), BASE);

        resolve(mod, reportId, "DISMISSED").andExpect(status().isNoContent());

        assertThat(reportStatus(reportId)).isEqualTo("DISMISSED");
        assertThat(kit.count("SELECT count(*) FROM reports WHERE id = :id AND resolved_by = :u AND resolved_at IS NOT NULL",
                Map.of("id", reportId, "u", mod.id()))).isEqualTo(1);
        assertThat(audit("REPORT_RESOLVED", mod)).isEqualTo(1);

        // Closed means closed: a second resolution, even a different one, is a conflict and changes nothing.
        resolve(mod, reportId, "ACTIONED").andExpect(status().isConflict());
        assertThat(reportStatus(reportId)).isEqualTo("DISMISSED");
        assertThat(audit("REPORT_RESOLVED", mod)).isEqualTo(1);
    }

    @Test
    void resolvingWithBadInputOrAnUnknownReportFailsCleanly() throws Exception {
        User mod = staff("MODERATOR");
        User reporter = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID reportId = insertReport(reporter, "POST", kit.insertPost(author, "post", BASE), BASE);

        resolve(mod, reportId, "MAYBE").andExpect(status().isBadRequest());
        resolve(mod, reportId, "OPEN").andExpect(status().isBadRequest());
        mvc.perform(kit.authed(post("/api/admin/reports/" + reportId + "/resolve"), mod)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(kit.authed(post("/api/admin/reports/" + reportId + "/resolve"), mod)
                .contentType(MediaType.APPLICATION_JSON).content("{\"resolution\":\"ACTIONED\",\"status\":\"OPEN\"}"))
                .andExpect(status().isBadRequest());
        resolve(mod, UUID.randomUUID(), "ACTIONED").andExpect(status().isNotFound());

        assertThat(reportStatus(reportId)).isEqualTo("OPEN");
        assertThat(audit("REPORT_RESOLVED", mod)).isZero();
    }

    // =====================================================================================
    // Hiding and unhiding content
    // =====================================================================================

    @Test
    void hidingAPostRemovesItEverywhereAndUnhidingRestoresIt() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User reader = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "to be hidden", BASE);

        act(mod, "/api/admin/posts/" + postId + "/hide").andExpect(status().isNoContent());

        assertThat(kit.postStatus(postId)).isEqualTo("HIDDEN");
        mvc.perform(kit.authed(get("/api/posts/" + postId), reader)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/posts/" + postId), author)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/posts"), reader)).andExpect(jsonPath("$.items.length()").value(0));
        assertThat(audit("POST_HIDDEN", mod)).isEqualTo(1);

        // Repeating is a quiet no-op: same answer, no second audit row.
        act(mod, "/api/admin/posts/" + postId + "/hide").andExpect(status().isNoContent());
        assertThat(audit("POST_HIDDEN", mod)).isEqualTo(1);

        act(mod, "/api/admin/posts/" + postId + "/unhide").andExpect(status().isNoContent());
        assertThat(kit.postStatus(postId)).isEqualTo("VISIBLE");
        mvc.perform(kit.authed(get("/api/posts/" + postId), reader)).andExpect(status().isOk());
        assertThat(audit("POST_UNHIDDEN", mod)).isEqualTo(1);
        act(mod, "/api/admin/posts/" + postId + "/unhide").andExpect(status().isNoContent());
        assertThat(audit("POST_UNHIDDEN", mod)).isEqualTo(1);
    }

    @Test
    void anAdminCanHideToo() throws Exception {
        User admin = staff("ADMIN");
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);

        act(admin, "/api/admin/posts/" + postId + "/hide").andExpect(status().isNoContent());

        assertThat(kit.postStatus(postId)).isEqualTo("HIDDEN");
    }

    @Test
    void aDeletedOrUnknownPostCannotBeHiddenOrUnhidden() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        UUID deleted = kit.insertPost(author, "gone", BASE);
        kit.setPostStatus(deleted, "DELETED");

        act(mod, "/api/admin/posts/" + deleted + "/hide").andExpect(status().isNotFound());
        act(mod, "/api/admin/posts/" + deleted + "/unhide").andExpect(status().isNotFound());
        act(mod, "/api/admin/posts/" + UUID.randomUUID() + "/hide").andExpect(status().isNotFound());
        act(mod, "/api/admin/posts/not-a-uuid/hide").andExpect(status().isBadRequest());

        assertThat(kit.postStatus(deleted)).isEqualTo("DELETED");   // not resurrected by unhide
        assertThat(audit("POST_HIDDEN", mod)).isZero();
    }

    @Test
    void hidingAndUnhidingACommentKeepsTheCounterExact() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User commenter = kit.verifiedUser();
        User reader = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID c1 = kit.insertComment(postId, commenter, "first", BASE.plusSeconds(1));
        UUID c2 = kit.insertComment(postId, commenter, "second", BASE.plusSeconds(2));
        assertCounterMatches(postId, 2);

        act(mod, "/api/admin/comments/" + c1 + "/hide").andExpect(status().isNoContent());
        assertCounterMatches(postId, 1);
        List<String> shown = JsonPath.read(mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments"), reader))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.items[*].id");
        assertThat(shown).containsExactly(c2.toString());

        act(mod, "/api/admin/comments/" + c1 + "/hide").andExpect(status().isNoContent());   // repeat: no double decrement
        assertCounterMatches(postId, 1);
        assertThat(audit("COMMENT_HIDDEN", mod)).isEqualTo(1);

        act(mod, "/api/admin/comments/" + c1 + "/unhide").andExpect(status().isNoContent());
        assertCounterMatches(postId, 2);
        act(mod, "/api/admin/comments/" + c1 + "/unhide").andExpect(status().isNoContent());  // repeat: no double increment
        assertCounterMatches(postId, 2);
        assertThat(audit("COMMENT_UNHIDDEN", mod)).isEqualTo(1);
    }

    @Test
    void aHiddenCommentStaysOffTheCounterWhenItsAuthorDeletesIt() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User commenter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID comment = kit.insertComment(postId, commenter, "comment", BASE.plusSeconds(1));

        act(mod, "/api/admin/comments/" + comment + "/hide").andExpect(status().isNoContent());
        mvc.perform(kit.authed(delete("/api/comments/" + comment), commenter)).andExpect(status().isNoContent());

        assertCounterMatches(postId, 0);   // not -1: Patch 8 and 9 agree on who takes it off the counter
        // And a deleted comment cannot be brought back by unhiding.
        act(mod, "/api/admin/comments/" + comment + "/unhide").andExpect(status().isNotFound());
        act(mod, "/api/admin/comments/" + comment + "/hide").andExpect(status().isNotFound());
        assertThat(kit.commentStatus(comment)).isEqualTo("DELETED");
        assertCounterMatches(postId, 0);
    }

    @Test
    void auditRowsNameTheStaffMemberAndHoldIdsOnly() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "private words in the post", BASE);

        act(mod, "/api/admin/posts/" + postId + "/hide").andExpect(status().isNoContent());

        String metadata = jdbc.sql("SELECT metadata::text FROM audit_log WHERE event = 'POST_HIDDEN' AND user_id = :u")
                .param("u", mod.id()).query(String.class).single();
        assertThat(metadata).contains(postId.toString()).contains(author.id().toString())
                .doesNotContain("private words");
    }

    // =====================================================================================
    // Suspending and reinstating accounts
    // =====================================================================================

    @Test
    void suspendingLocksTheAccountOutAtOnceAndHidesTheirContent() throws Exception {
        User admin = staff("ADMIN");
        User student = kit.verifiedUser();
        User reader = kit.verifiedUser();
        UUID postId = kit.insertPost(student, "from the suspended one", BASE);
        insertRefreshToken(student);
        String tokenBefore = kit.tokenFor(student.id(), "STUDENT");
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenBefore)).andExpect(status().isOk());

        act(admin, "/api/admin/users/" + student.id() + "/suspend").andExpect(status().isNoContent());

        assertThat(userStatus(student)).isEqualTo("SUSPENDED");
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenBefore))
                .andExpect(status().isUnauthorized());
        assertThat(kit.count("SELECT count(*) FROM refresh_tokens WHERE user_id = :u AND revoked_at IS NULL",
                Map.of("u", student.id()))).isZero();
        assertThat(kit.count("SELECT count(*) FROM refresh_tokens WHERE user_id = :u AND revoked_at IS NOT NULL",
                Map.of("u", student.id()))).isEqualTo(1);
        mvc.perform(kit.authed(get("/api/posts"), reader)).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(kit.authed(get("/api/posts/" + postId), reader)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/users/" + student.username()), reader)).andExpect(status().isNotFound());
        assertThat(kit.postStatus(postId)).isEqualTo("VISIBLE");   // kept, not deleted
        assertThat(audit("USER_SUSPENDED", admin)).isEqualTo(1);

        act(admin, "/api/admin/users/" + student.id() + "/suspend").andExpect(status().isNoContent());   // repeat
        assertThat(audit("USER_SUSPENDED", admin)).isEqualTo(1);
    }

    @Test
    void onlyAnAdminCanSuspendAndNeverAnAdminOrSelf() throws Exception {
        User admin = staff("ADMIN");
        User otherAdmin = staff("ADMIN");
        User mod = staff("MODERATOR");
        User student = kit.verifiedUser();

        act(mod, "/api/admin/users/" + student.id() + "/suspend").andExpect(status().isForbidden());
        act(mod, "/api/admin/users/" + student.id() + "/reinstate").andExpect(status().isForbidden());
        act(admin, "/api/admin/users/" + admin.id() + "/suspend")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        act(admin, "/api/admin/users/" + otherAdmin.id() + "/suspend").andExpect(status().isForbidden());
        act(admin, "/api/admin/users/" + UUID.randomUUID() + "/suspend").andExpect(status().isNotFound());

        assertThat(userStatus(student)).isEqualTo("ACTIVE");
        assertThat(userStatus(admin)).isEqualTo("ACTIVE");
        assertThat(userStatus(otherAdmin)).isEqualTo("ACTIVE");
        assertThat(audit("USER_SUSPENDED", admin)).isZero();

        // A moderator, though, can be suspended by an admin.
        act(admin, "/api/admin/users/" + mod.id() + "/suspend").andExpect(status().isNoContent());
        assertThat(userStatus(mod)).isEqualTo("SUSPENDED");
    }

    @Test
    void reinstatingRestoresTheAccountButNotItsOldTokens() throws Exception {
        User admin = staff("ADMIN");
        User student = kit.verifiedUser();
        User reader = kit.verifiedUser();
        UUID postId = kit.insertPost(student, "post", BASE);
        String oldToken = kit.tokenFor(student.id(), "STUDENT");

        // Token times have whole-second precision; make sure the suspension falls in a later second.
        Thread.sleep(1100);
        act(admin, "/api/admin/users/" + student.id() + "/suspend").andExpect(status().isNoContent());
        act(admin, "/api/admin/users/" + student.id() + "/reinstate").andExpect(status().isNoContent());

        assertThat(userStatus(student)).isEqualTo("ACTIVE");
        assertThat(audit("USER_REINSTATED", admin)).isEqualTo(1);
        mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
        mvc.perform(kit.authed(get("/api/users/me"), student)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/posts/" + postId), reader)).andExpect(status().isOk());

        act(admin, "/api/admin/users/" + student.id() + "/reinstate").andExpect(status().isNoContent());   // repeat
        assertThat(audit("USER_REINSTATED", admin)).isEqualTo(1);
        act(admin, "/api/admin/users/" + UUID.randomUUID() + "/reinstate").andExpect(status().isNotFound());
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    /** A verified user with the given role in the database, loaded so the token claim matches. */
    private User staff(String role) {
        User user = kit.verifiedUser();
        kit.setRole(user, role);
        return users.findById(user.id()).orElseThrow();
    }

    private ResultActions act(User caller, String path) throws Exception {
        return mvc.perform(kit.authed(post(path), caller));
    }

    private ResultActions resolve(User caller, UUID reportId, String resolution) throws Exception {
        return mvc.perform(kit.authed(post("/api/admin/reports/" + reportId + "/resolve"), caller)
                .contentType(MediaType.APPLICATION_JSON).content("{\"resolution\":\"" + resolution + "\"}"));
    }

    /** Written straight to the table so a test controls the timestamp. */
    private UUID insertReport(User reporter, String type, UUID targetId, Instant createdAt) {
        return jdbc.sql("""
                        INSERT INTO reports (reporter_id, target_type, target_id, reason, details, created_at)
                        VALUES (:r, :t, :target, 'SPAM', 'some details', :at) RETURNING id""")
                .param("r", reporter.id())
                .param("t", type)
                .param("target", targetId)
                .param("at", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .query(UUID.class).single();
    }

    private void insertRefreshToken(User user) {
        jdbc.sql("""
                        INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                        VALUES (:u, gen_random_uuid(), sha256(convert_to(:seed, 'UTF8')), now() + interval '1 day')""")
                .param("u", user.id())
                .param("seed", UUID.randomUUID().toString())
                .update();
    }

    private String reportStatus(UUID reportId) {
        return jdbc.sql("SELECT status FROM reports WHERE id = :id").param("id", reportId).query(String.class).single();
    }

    private String userStatus(User user) {
        return jdbc.sql("SELECT status FROM users WHERE id = :id").param("id", user.id()).query(String.class).single();
    }

    private int audit(String event, User actor) {
        return kit.count("SELECT count(*) FROM audit_log WHERE event = :e AND user_id = :u",
                Map.of("e", event, "u", actor.id()));
    }

    /** The rule from Patch 8: the counter equals the number of VISIBLE comments, and here, the expected number. */
    private void assertCounterMatches(UUID postId, int expected) {
        assertThat(kit.commentCount(postId)).isEqualTo(expected).isEqualTo(kit.visibleCommentRows(postId));
    }
}
