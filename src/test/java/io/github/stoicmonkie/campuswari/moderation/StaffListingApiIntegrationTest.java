package io.github.stoicmonkie.campuswari.moderation;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 14: the three read-only staff listings (hidden posts, hidden comments, accounts by status) and the four
 * target fields on the report queue. Runs through the real security chain and the test database; everything a
 * test writes is rolled back.
 */
@IntegrationTest
class StaffListingApiIntegrationTest {

    private static final Instant BASE = ApiTestKit.BASE;
    private static final List<String> LISTINGS = List.of("/api/admin/posts", "/api/admin/comments", "/api/admin/users");
    /** Reads a path and gives null both for a JSON null and for a missing field (the API may do either). */
    private static final Configuration LENIENT = Configuration.defaultConfiguration().addOptions(Option.DEFAULT_PATH_LEAF_TO_NULL);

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
    // Who may use the listings
    // =====================================================================================

    @Test
    void everyListingRequiresAuthentication() throws Exception {
        for (String path : LISTINGS) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void aStudentGetsForbiddenOnAllThreeListings() throws Exception {
        User student = kit.verifiedUser();

        for (String path : LISTINGS) {
            mvc.perform(kit.authed(get(path), student))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
    }

    @Test
    void aSuspendedModeratorIsOutAtOnceOnTheListings() throws Exception {
        User mod = staff("MODERATOR");
        kit.suspend(mod);

        for (String path : List.of("/api/admin/posts", "/api/admin/comments")) {
            mvc.perform(kit.authed(get(path), mod)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void aTokenThatOnlyClaimsAStaffRoleIsNotEnough() throws Exception {
        User student = kit.verifiedUser();

        String claimsAdmin = kit.tokenFor(student.id(), "ADMIN");
        for (String path : LISTINGS) {
            mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + claimsAdmin)).andExpect(status().isForbidden());
        }
    }

    @Test
    void aModeratorMayListPostsAndCommentsButNotAccounts() throws Exception {
        User mod = staff("MODERATOR");

        mvc.perform(kit.authed(get("/api/admin/posts"), mod)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/admin/comments"), mod)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/admin/users"), mod)).andExpect(status().isForbidden());
    }

    // =====================================================================================
    // Hidden posts
    // =====================================================================================

    @Test
    void aPostHiddenFromItsMenuIsListedLeavesTheFeedAndComesBackOnUnhide() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User reader = kit.verifiedUser();
        UUID hidden = kit.insertPost(author, "to be hidden", BASE);
        UUID visible = kit.insertPost(author, "stays visible", BASE.plusSeconds(1));
        mvc.perform(kit.authed(get("/api/admin/posts"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        act(mod, "/api/admin/posts/" + hidden + "/hide").andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/admin/posts"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(hidden.toString()))
                .andExpect(jsonPath("$.items[0].status").value("HIDDEN"))
                .andExpect(jsonPath("$.items[0].content").value("to be hidden"))
                .andExpect(jsonPath("$.items[0].author.id").value(author.id().toString()))
                .andExpect(jsonPath("$.items[0].author.username").value(author.username()))
                .andExpect(jsonPath("$.items[0].author.displayName").value(author.displayName()))
                .andExpect(jsonPath("$.items[0].authorStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.items[0].likeCount").value(0))
                .andExpect(jsonPath("$.items[0].commentCount").value(0))
                .andExpect(jsonPath("$.items[0].createdAt").exists());
        String feed = mvc.perform(kit.authed(get("/api/posts"), reader)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(feed).doesNotContain(hidden.toString()).contains(visible.toString());

        act(mod, "/api/admin/posts/" + hidden + "/unhide").andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/admin/posts"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void onlyHiddenPostsAreListed() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        UUID visible = kit.insertPost(author, "visible", BASE);
        UUID deleted = kit.insertPost(author, "deleted", BASE.plusSeconds(1));
        UUID hidden = kit.insertPost(author, "hidden", BASE.plusSeconds(2));
        kit.setPostStatus(deleted, "DELETED");
        kit.setPostStatus(hidden, "HIDDEN");

        String body = mvc.perform(kit.authed(get("/api/admin/posts"), mod)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(ids(body)).containsExactly(hidden.toString());
        assertThat(body).doesNotContain(visible.toString()).doesNotContain(deleted.toString());
    }

    @Test
    void aHiddenPostOfASuspendedAuthorIsStillListedWithTheAuthorsStatus() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        UUID hidden = kit.insertPost(author, "hidden", BASE);
        kit.setPostStatus(hidden, "HIDDEN");
        kit.suspend(author);

        mvc.perform(kit.authed(get("/api/admin/posts"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(hidden.toString()))
                .andExpect(jsonPath("$.items[0].authorStatus").value("SUSPENDED"));
    }

    @Test
    void hiddenPostsPageNewestFirstWithoutSkippingOrRepeating() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        List<String> newestFirst = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            UUID id = kit.insertPost(author, "post " + i, BASE.plusSeconds(i));
            kit.setPostStatus(id, "HIDDEN");
            newestFirst.add(0, id.toString());
        }

        Paged paged = pageThrough(mod, "/api/admin/posts", 2);

        assertThat(paged.ids()).containsExactlyElementsOf(newestFirst);
        assertThat(paged.pages()).isEqualTo(3);
    }

    @Test
    void postsListingRejectsBadInputCleanly() throws Exception {
        User mod = staff("MODERATOR");

        mvc.perform(kit.authed(get("/api/admin/posts").param("cursor", "garbage"), mod))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        mvc.perform(kit.authed(get("/api/admin/posts").param("status", "VISIBLE"), mod))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(kit.authed(get("/api/admin/posts").param("limit", "0"), mod))
                .andExpect(status().isBadRequest());
        mvc.perform(kit.authed(get("/api/admin/posts").param("status", "hidden"), mod)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/admin/posts").param("status", "").param("limit", "500"), mod)).andExpect(status().isOk());
    }

    // =====================================================================================
    // Hidden comments
    // =====================================================================================

    @Test
    void aHiddenCommentIsListedWithItsPostAndLeavesWhenUnhidden() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User commenter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID hidden = kit.insertComment(postId, commenter, "rude words", BASE.plusSeconds(1));
        UUID visible = kit.insertComment(postId, commenter, "fine words", BASE.plusSeconds(2));

        act(mod, "/api/admin/comments/" + hidden + "/hide").andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/admin/comments"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(hidden.toString()))
                .andExpect(jsonPath("$.items[0].postId").value(postId.toString()))
                .andExpect(jsonPath("$.items[0].status").value("HIDDEN"))
                .andExpect(jsonPath("$.items[0].content").value("rude words"))
                .andExpect(jsonPath("$.items[0].author.id").value(commenter.id().toString()))
                .andExpect(jsonPath("$.items[0].author.username").value(commenter.username()))
                .andExpect(jsonPath("$.items[0].authorStatus").value("ACTIVE"));
        String shown = mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments"), author)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(ids(shown)).containsExactly(visible.toString());

        act(mod, "/api/admin/comments/" + hidden + "/unhide").andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/admin/comments"), mod)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void onlyHiddenCommentsAreListed() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID visible = kit.insertComment(postId, author, "visible", BASE.plusSeconds(1));
        UUID deleted = kit.insertComment(postId, author, "deleted", BASE.plusSeconds(2));
        UUID hidden = kit.insertComment(postId, author, "hidden", BASE.plusSeconds(3));
        setCommentStatus(deleted, "DELETED");
        setCommentStatus(hidden, "HIDDEN");

        String body = mvc.perform(kit.authed(get("/api/admin/comments"), mod)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(ids(body)).containsExactly(hidden.toString());
        assertThat(body).doesNotContain(visible.toString()).doesNotContain(deleted.toString());
    }

    @Test
    void hiddenCommentsPageAndRejectBadInput() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        List<String> newestFirst = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            UUID id = kit.insertComment(postId, author, "comment " + i, BASE.plusSeconds(i + 1));
            setCommentStatus(id, "HIDDEN");
            newestFirst.add(0, id.toString());
        }

        Paged paged = pageThrough(mod, "/api/admin/comments", 2);

        assertThat(paged.ids()).containsExactlyElementsOf(newestFirst);
        assertThat(paged.pages()).isEqualTo(2);
        mvc.perform(kit.authed(get("/api/admin/comments").param("cursor", "garbage"), mod))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        mvc.perform(kit.authed(get("/api/admin/comments").param("status", "VISIBLE"), mod))
                .andExpect(status().isBadRequest());
    }

    // =====================================================================================
    // Accounts (admin only)
    // =====================================================================================

    @Test
    void aSuspendedAccountAppearsUnderSuspendedAndLeavesOnReinstate() throws Exception {
        User admin = staff("ADMIN");
        User student = kit.verifiedUser();
        mvc.perform(kit.authed(get("/api/admin/users"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        act(admin, "/api/admin/users/" + student.id() + "/suspend").andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/admin/users"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(student.id().toString()))
                .andExpect(jsonPath("$.items[0].username").value(student.username()))
                .andExpect(jsonPath("$.items[0].displayName").value(student.displayName()))
                .andExpect(jsonPath("$.items[0].role").value("STUDENT"))
                .andExpect(jsonPath("$.items[0].status").value("SUSPENDED"))
                .andExpect(jsonPath("$.items[0].createdAt").exists());

        act(admin, "/api/admin/users/" + student.id() + "/reinstate").andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/admin/users"), admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void theActiveFilterListsActiveAccountsAndAnUnknownStatusIsRejected() throws Exception {
        User admin = staff("ADMIN");
        User active = kit.verifiedUser();
        User suspended = kit.verifiedUser();
        kit.suspend(suspended);

        String body = mvc.perform(kit.authed(get("/api/admin/users").param("status", "active"), admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(ids(body)).contains(active.id().toString(), admin.id().toString()).doesNotContain(suspended.id().toString());
        mvc.perform(kit.authed(get("/api/admin/users").param("status", "DELETED"), admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(kit.authed(get("/api/admin/users").param("status", "WHATEVER"), admin))
                .andExpect(status().isBadRequest());
        mvc.perform(kit.authed(get("/api/admin/users").param("cursor", "garbage"), admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    @Test
    void accountsPageNewestAccountFirstWithoutSkippingOrRepeating() throws Exception {
        User admin = staff("ADMIN");
        List<String> newestFirst = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            User user = kit.verifiedUser();
            kit.suspend(user);
            setCreatedAt(user, BASE.plusSeconds(i));
            newestFirst.add(0, user.id().toString());
        }

        Paged paged = pageThrough(admin, "/api/admin/users", 2);

        assertThat(paged.ids()).containsExactlyElementsOf(newestFirst);
        assertThat(paged.pages()).isEqualTo(3);
    }

    @Test
    void usernameSearchIsAPrefixMatchThatIgnoresCase() throws Exception {
        User admin = staff("ADMIN");
        User one = suspendedNamed("qzalpha_one");
        User two = suspendedNamed("qzalpha_two");
        User beta = suspendedNamed("qzbeta");
        User other = suspendedNamed("other" + ApiTestKit.uniqueName());

        assertThat(search(admin, "qzalpha")).containsExactlyInAnyOrder(one.id().toString(), two.id().toString());
        assertThat(search(admin, "QZAlpha")).containsExactlyInAnyOrder(one.id().toString(), two.id().toString());
        assertThat(search(admin, "  qzb ")).containsExactly(beta.id().toString());
        assertThat(search(admin, "qz")).containsExactlyInAnyOrder(one.id().toString(), two.id().toString(), beta.id().toString());
        assertThat(search(admin, "zalpha")).isEmpty();            // a prefix, not "contains"
        assertThat(search(admin, "qzalpha_one")).containsExactly(one.id().toString());
        assertThat(search(admin, "xx")).doesNotContain(other.id().toString());
    }

    @Test
    void searchTextCannotActAsAPattern() throws Exception {
        User admin = staff("ADMIN");
        suspendedNamed("qzalpha_one");
        suspendedNamed("qzalpha_two");

        assertThat(search(admin, "%%")).isEmpty();                // "%" is a character, not "anything"
        assertThat(search(admin, "qz%")).isEmpty();               // not "qz, then anything"
        assertThat(search(admin, "qz_lpha")).isEmpty();           // "_" is not "any one character"
        assertThat(search(admin, "qzalpha_")).hasSize(2);         // but a real underscore matches itself
        assertThat(search(admin, "qz!")).isEmpty();               // the escape character is literal too
        assertThat(search(admin, "q'z")).isEmpty();               // quotes are data
    }

    @Test
    void aTooShortOrTooLongSearchIsRejectedAndABlankOneIsIgnored() throws Exception {
        User admin = staff("ADMIN");
        User suspended = kit.verifiedUser();
        kit.suspend(suspended);

        mvc.perform(kit.authed(get("/api/admin/users").param("q", "a"), admin))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(kit.authed(get("/api/admin/users").param("q", "a".repeat(31)), admin))
                .andExpect(status().isBadRequest());
        mvc.perform(kit.authed(get("/api/admin/users").param("q", "a".repeat(30)), admin))
                .andExpect(status().isOk());
        String blank = mvc.perform(kit.authed(get("/api/admin/users").param("q", "  "), admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(ids(blank)).containsExactly(suspended.id().toString());
    }

    @Test
    void searchCombinesWithPaging() throws Exception {
        User admin = staff("ADMIN");
        List<String> newestFirst = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            User user = suspendedNamed("qzpage" + i);
            setCreatedAt(user, BASE.plusSeconds(i));
            newestFirst.add(0, user.id().toString());
        }
        suspendedNamed("qzzzz");

        Paged paged = pageThrough(admin, "/api/admin/users", 2, "q", "qzpage");

        assertThat(paged.ids()).containsExactlyElementsOf(newestFirst);
        assertThat(paged.pages()).isEqualTo(2);
    }

    // =====================================================================================
    // Nothing private leaves
    // =====================================================================================

    @Test
    void noListingContainsAnEmailOrCredentialData() throws Exception {
        User admin = staff("ADMIN");
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID commentId = kit.insertComment(postId, author, "comment", BASE.plusSeconds(1));
        kit.setPostStatus(postId, "HIDDEN");
        setCommentStatus(commentId, "HIDDEN");
        kit.suspend(author);

        for (String path : LISTINGS) {
            String body = mvc.perform(kit.authed(get(path), admin)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(ids(body)).isNotEmpty();
            assertThat(body).doesNotContain("@example.edu").doesNotContain(author.email())
                    .doesNotContainIgnoringCase("email").doesNotContainIgnoringCase("password")
                    .doesNotContainIgnoringCase("token");
        }
    }

    // =====================================================================================
    // Report queue: where the target is and who wrote it
    // =====================================================================================

    @Test
    void aPostReportNamesThePostAndItsAuthor() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "the reported post", BASE);
        insertReport(reporter, "POST", postId, BASE.plusSeconds(10));

        String body = queue(mod);

        assertThat(field(body, "$.items[0].targetPostId")).isEqualTo(postId.toString());
        assertThat(field(body, "$.items[0].targetAuthorId")).isEqualTo(author.id().toString());
        assertThat(field(body, "$.items[0].targetAuthorUsername")).isEqualTo(author.username());
        assertThat(field(body, "$.items[0].targetAuthorStatus")).isEqualTo("ACTIVE");
        // the existing fields are unchanged
        assertThat(field(body, "$.items[0].targetPreview")).isEqualTo("the reported post");
        assertThat(field(body, "$.items[0].targetStatus")).isEqualTo("VISIBLE");
        assertThat(field(body, "$.items[0].reporterUsername")).isEqualTo(reporter.username());
    }

    @Test
    void aCommentReportNamesTheCommentsPostAndItsAuthor() throws Exception {
        User mod = staff("MODERATOR");
        User postAuthor = kit.verifiedUser();
        User commenter = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(postAuthor, "post", BASE);
        UUID commentId = kit.insertComment(postId, commenter, "the reported comment", BASE.plusSeconds(1));
        insertReport(reporter, "COMMENT", commentId, BASE.plusSeconds(10));

        String body = queue(mod);

        assertThat(field(body, "$.items[0].targetId")).isEqualTo(commentId.toString());
        assertThat(field(body, "$.items[0].targetPostId")).isEqualTo(postId.toString());
        assertThat(field(body, "$.items[0].targetAuthorId")).isEqualTo(commenter.id().toString());   // not the post's author
        assertThat(field(body, "$.items[0].targetAuthorUsername")).isEqualTo(commenter.username());
        assertThat(field(body, "$.items[0].targetAuthorStatus")).isEqualTo("ACTIVE");
    }

    @Test
    void aUserReportHasNoPostAndNamesThePersonReported() throws Exception {
        User mod = staff("MODERATOR");
        User target = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        insertReport(reporter, "USER", target.id(), BASE.plusSeconds(10));

        String body = queue(mod);

        assertThat(field(body, "$.items[0].targetPostId")).isNull();
        assertThat(field(body, "$.items[0].targetAuthorId")).isEqualTo(target.id().toString());
        assertThat(field(body, "$.items[0].targetAuthorUsername")).isEqualTo(target.username());
        assertThat(field(body, "$.items[0].targetAuthorStatus")).isEqualTo("ACTIVE");
    }

    @Test
    void whenTheTargetIsGoneAllFourFieldsAreNull() throws Exception {
        User mod = staff("MODERATOR");
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        User person = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        UUID commentId = kit.insertComment(postId, author, "comment", BASE.plusSeconds(1));
        insertReport(reporter, "POST", postId, BASE.plusSeconds(10));
        insertReport(reporter, "COMMENT", commentId, BASE.plusSeconds(11));
        insertReport(reporter, "USER", person.id(), BASE.plusSeconds(12));
        // The rows are removed outright (reports point at targets without a foreign key).
        jdbc.sql("DELETE FROM posts WHERE id = :id").param("id", postId).update();   // takes its comment with it
        jdbc.sql("DELETE FROM users WHERE id = :id").param("id", person.id()).update();

        String body = queue(mod);

        for (int i = 0; i < 3; i++) {
            assertThat(field(body, "$.items[" + i + "].targetStatus")).isNull();
            assertThat(field(body, "$.items[" + i + "].targetPostId")).isNull();
            assertThat(field(body, "$.items[" + i + "].targetAuthorId")).isNull();
            assertThat(field(body, "$.items[" + i + "].targetAuthorUsername")).isNull();
            assertThat(field(body, "$.items[" + i + "].targetAuthorStatus")).isNull();
        }
    }

    @Test
    void theTargetAuthorsStatusFollowsASuspension() throws Exception {
        User admin = staff("ADMIN");
        User author = kit.verifiedUser();
        User reporter = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "post", BASE);
        insertReport(reporter, "POST", postId, BASE.plusSeconds(10));
        assertThat(field(queue(admin), "$.items[0].targetAuthorStatus")).isEqualTo("ACTIVE");

        act(admin, "/api/admin/users/" + author.id() + "/suspend").andExpect(status().isNoContent());

        String body = queue(admin);
        assertThat(field(body, "$.items[0].targetAuthorStatus")).isEqualTo("SUSPENDED");
        assertThat(field(body, "$.items[0].targetAuthorId")).isEqualTo(author.id().toString());   // still named

        act(admin, "/api/admin/users/" + author.id() + "/reinstate").andExpect(status().isNoContent());
        assertThat(field(queue(admin), "$.items[0].targetAuthorStatus")).isEqualTo("ACTIVE");
    }

    @Test
    void theQueueStillPagesOldestFirstWithTheExtraJoin() throws Exception {
        User mod = staff("MODERATOR");
        User reporter = kit.verifiedUser();
        User author = kit.verifiedUser();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            UUID postId = kit.insertPost(author, "post " + i, BASE);
            expected.add(insertReport(reporter, "POST", postId, BASE.plusSeconds(i)).toString());
        }

        Paged paged = pageThrough(mod, "/api/admin/reports", 2);

        assertThat(paged.ids()).containsExactlyElementsOf(expected);   // one row per report: the join never multiplies
        assertThat(paged.pages()).isEqualTo(2);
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

    private String queue(User caller) throws Exception {
        return mvc.perform(kit.authed(get("/api/admin/reports"), caller)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static List<String> ids(String body) {
        return JsonPath.read(body, "$.items[*].id");
    }

    private static Object field(String body, String path) {
        return JsonPath.using(LENIENT).parse(body).read(path);
    }

    private record Paged(List<String> ids, int pages) {
    }

    private Paged pageThrough(User caller, String path, int limit, String... extraParams) throws Exception {
        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            MockHttpServletRequestBuilder request = get(path).param("limit", String.valueOf(limit));
            for (int i = 0; i < extraParams.length; i += 2) {
                request.param(extraParams[i], extraParams[i + 1]);
            }
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(kit.authed(request, caller)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            seen.addAll(ids(body));
            cursor = (String) field(body, "$.nextCursor");
            pages++;
        } while (cursor != null && pages < 10);
        return new Paged(seen, pages);
    }

    private List<String> search(User admin, String q) throws Exception {
        String body = mvc.perform(kit.authed(get("/api/admin/users").param("q", q), admin)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return ids(body);
    }

    /** A suspended user with a known username (the database allows lowercase letters, digits and underscores). */
    private User suspendedNamed(String username) {
        User user = kit.verifiedUser();
        jdbc.sql("UPDATE users SET username = :n, status = 'SUSPENDED' WHERE id = :id")
                .param("n", username).param("id", user.id()).update();
        return users.findById(user.id()).orElseThrow();
    }

    private void setCreatedAt(User user, Instant createdAt) {
        jdbc.sql("UPDATE users SET created_at = :t WHERE id = :id")
                .param("t", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC)).param("id", user.id()).update();
    }

    /** Written straight to the table, so a test can set a state without the counter changes the API would make. */
    private void setCommentStatus(UUID commentId, String status) {
        jdbc.sql("UPDATE comments SET status = :s WHERE id = :id").param("s", status).param("id", commentId).update();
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
}
