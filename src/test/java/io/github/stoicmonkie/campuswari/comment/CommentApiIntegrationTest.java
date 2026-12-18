package io.github.stoicmonkie.campuswari.comment;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.github.stoicmonkie.campuswari.support.ApiTestKit.BASE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 8, comments, through the real security chain and the test database: creating, listing
 * (oldest first, keyset paged) and deleting, who may do what, and the rule that
 * {@code posts.comment_count} is exactly the number of visible comments. Everything a test writes is
 * rolled back (see {@code IntegrationTest}); the races are in {@code EngagementConcurrencyIntegrationTest}.
 */
@IntegrationTest
class CommentApiIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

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
    // Authentication
    // =====================================================================================

    @Test
    void everyEndpointRequiresAuthentication() throws Exception {
        UUID someId = UUID.randomUUID();
        mvc.perform(post("/api/posts/" + someId + "/comments").contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"hi\"}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/posts/" + someId + "/comments")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/comments/" + someId)).andExpect(status().isUnauthorized());
    }

    // =====================================================================================
    // Create
    // =====================================================================================

    @Test
    void createReturnsTheCommentWithTheAuthorFromTheToken_andCountsIt() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();

        String body = createComment(commenter, postId, "  Nice one!  ")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("Nice one!"))
                .andExpect(jsonPath("$.postId").value(postId.toString()))
                .andExpect(jsonPath("$.author.id").value(commenter.id().toString()))
                .andExpect(jsonPath("$.author.username").value(commenter.username()))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("@example.edu").doesNotContain("email").doesNotContain("passwordHash");
        assertThat(kit.commentCount(postId)).isEqualTo(1);
        assertThat(kit.visibleCommentRows(postId)).isEqualTo(1);
        mvc.perform(kit.authed(get("/api/posts/" + postId), commenter))
                .andExpect(jsonPath("$.commentCount").value(1));
    }

    @Test
    void anAccountWithAnUnverifiedEmailCannotComment() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);

        createComment(kit.unverifiedUser(), postId, "hello")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        assertThat(kit.visibleCommentRows(postId)).isZero();
        assertThat(kit.commentCount(postId)).isZero();
    }

    @Test
    void aClientCannotCommentAsSomeoneElseOrSetItsOwnFields() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User attacker = kit.verifiedUser();
        User victim = kit.verifiedUser();

        for (String extra : List.of("\"authorId\":\"" + victim.id() + "\"", "\"author_id\":\"" + victim.id() + "\"",
                "\"postId\":\"" + UUID.randomUUID() + "\"", "\"status\":\"HIDDEN\"",
                "\"createdAt\":\"2020-01-01T00:00:00Z\"", "\"id\":\"" + UUID.randomUUID() + "\"")) {
            mvc.perform(kit.authed(post("/api/posts/" + postId + "/comments"), attacker)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"," + extra + "}"))
                    .andExpect(status().isBadRequest());
        }
        assertThat(kit.count("SELECT count(*) FROM comments", Map.of())).isZero();
        assertThat(kit.commentCount(postId)).isZero();
    }

    @Test
    void contentIsRequiredAndMustNotBeBlank() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();

        mvc.perform(kit.authed(post("/api/posts/" + postId + "/comments"), commenter)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(kit.authed(post("/api/posts/" + postId + "/comments"), commenter)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":null}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // Empty, spaces, tabs and newlines, and non-breaking / ideographic spaces that look blank to readers.
        for (String blank : List.of("", "   ", "\n\n\t ", "\u00A0\u00A0", "\u3000")) {
            createComment(commenter, postId, blank).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        assertThat(kit.commentCount(postId)).isZero();
    }

    @Test
    void lengthLimitIs1000CharactersNotBytesOrUtf16Units() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();

        createComment(commenter, postId, "a".repeat(1000)).andExpect(status().isCreated());
        createComment(commenter, postId, "a".repeat(1001)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 1000 emoji are 2000 UTF-16 units and 4000 UTF-8 bytes, but still 1000 characters.
        createComment(commenter, postId, "\uD83D\uDE00".repeat(1000)).andExpect(status().isCreated());
        createComment(commenter, postId, "\uD83D\uDE00".repeat(1001)).andExpect(status().isBadRequest());
        // Far beyond any sane comment: stopped by the coarse bean-validation guard.
        createComment(commenter, postId, "a".repeat(4001)).andExpect(status().isBadRequest());

        assertThat(kit.commentCount(postId)).isEqualTo(2);   // refused comments leave no trace in the counter
        assertThat(kit.visibleCommentRows(postId)).isEqualTo(2);
    }

    @Test
    void spoofingAndControlCharactersAreRejected() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();

        for (String bad : List.of("hello\u0000world", "hello\u001Bworld", "txt \u202Eevil", "a\u2066b",
                "zero\u200Bwidth", "bom\uFEFFhere")) {
            createComment(commenter, postId, bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        assertThat(kit.count("SELECT count(*) FROM comments", Map.of())).isZero();
        assertThat(kit.commentCount(postId)).isZero();
    }

    @Test
    void newlinesAreKeptAndNormalised_markupIsStoredVerbatim() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();

        createComment(commenter, postId, "line one\r\nline two\rline three")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("line one\nline two\nline three"));
        createComment(commenter, postId, "<script>alert(1)</script> & \"quotes\"")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("<script>alert(1)</script> & \"quotes\""));
    }

    @Test
    void commentingOnAMissingDeletedHiddenOrSuspendedAuthorPostIsJustNotFound() throws Exception {
        User commenter = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID deleted = kit.insertPost(author, "gone", BASE);
        UUID hidden = kit.insertPost(author, "hidden", BASE.plusSeconds(1));
        User suspendedAuthor = kit.verifiedUser();
        UUID fromSuspended = kit.insertPost(suspendedAuthor, "x", BASE.plusSeconds(2));
        kit.setPostStatus(deleted, "DELETED");
        kit.setPostStatus(hidden, "HIDDEN");
        kit.suspend(suspendedAuthor);

        for (UUID id : List.of(UUID.randomUUID(), deleted, hidden, fromSuspended)) {
            createComment(commenter, id, "hello").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
        assertThat(kit.count("SELECT count(*) FROM comments", Map.of())).isZero();
        assertThat(kit.commentCount(deleted)).isZero();   // nothing was counted against a post that refused it
    }

    @Test
    void aMalformedPostIdIsAClientError_neverAServerError() throws Exception {
        User commenter = kit.verifiedUser();
        for (String bad : List.of("not-a-uuid", "123", "00000000-0000-0000-0000-00000000000g")) {
            mvc.perform(kit.authed(post("/api/posts/" + bad + "/comments"), commenter)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(kit.authed(get("/api/posts/" + bad + "/comments"), commenter)).andExpect(status().isBadRequest());
        }
        mvc.perform(kit.authed(delete("/api/comments/not-a-uuid"), commenter)).andExpect(status().isBadRequest());
    }

    @Test
    void theCounterAlwaysEqualsTheVisibleComments_acrossCreatesAndDeletes() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(commentId(createComment(i % 2 == 0 ? a : b, postId, "comment " + i)));
        }
        assertThat(kit.commentCount(postId)).isEqualTo(5);

        mvc.perform(kit.authed(delete("/api/comments/" + ids.get(0)), a)).andExpect(status().isNoContent());
        mvc.perform(kit.authed(delete("/api/comments/" + ids.get(1)), b)).andExpect(status().isNoContent());
        mvc.perform(kit.authed(delete("/api/comments/" + ids.get(1)), b)).andExpect(status().isNotFound());   // not counted twice
        createComment(a, postId, "one more").andExpect(status().isCreated());

        assertThat(kit.visibleCommentRows(postId)).isEqualTo(4);
        assertThat(kit.commentCount(postId)).isEqualTo(4);
    }

    // =====================================================================================
    // List
    // =====================================================================================

    @Test
    void listIsOldestFirstAndOnlyShowsLiveComments() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User suspended = kit.verifiedUser();
        UUID second = kit.insertComment(postId, b, "second", BASE.plusSeconds(60));
        UUID first = kit.insertComment(postId, a, "first", BASE.plusSeconds(30));
        UUID third = kit.insertComment(postId, a, "third", BASE.plusSeconds(120));
        UUID deleted = kit.insertComment(postId, a, "deleted", BASE.plusSeconds(150));
        jdbc.sql("UPDATE comments SET status = 'DELETED' WHERE id = :id").param("id", deleted).update();
        kit.hideComment(kit.insertComment(postId, a, "hidden", BASE.plusSeconds(160)));
        kit.insertComment(postId, suspended, "from a suspended author", BASE.plusSeconds(170));
        kit.suspend(suspended);

        String body = mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments"), a))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat((List<String>) JsonPath.read(body, "$.items[*].id"))
                .containsExactly(first.toString(), second.toString(), third.toString());
        assertThat(nextCursor(body)).isNull();
        assertThat(body).doesNotContain("@example.edu").doesNotContain("email");
    }

    @Test
    void anEmptyPostHasAnEmptyPage() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);

        mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments"), kit.verifiedUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void commentsOfOnePostNeverAppearUnderAnother() throws Exception {
        User author = kit.verifiedUser();
        UUID one = kit.insertPost(author, "one", BASE);
        UUID two = kit.insertPost(author, "two", BASE.plusSeconds(1));
        UUID onlyOnOne = kit.insertComment(one, author, "on one", BASE.plusSeconds(10));
        UUID onlyOnTwo = kit.insertComment(two, author, "on two", BASE.plusSeconds(11));

        assertThat(walk("/api/posts/" + one + "/comments", author, 5)).containsExactly(onlyOnOne.toString());
        assertThat(walk("/api/posts/" + two + "/comments", author, 5)).containsExactly(onlyOnTwo.toString());
    }

    @Test
    void listingCommentsOfAMissingDeletedHiddenOrSuspendedAuthorPostIsNotFound() throws Exception {
        User reader = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID deleted = kit.insertPost(author, "gone", BASE);
        kit.insertComment(deleted, author, "orphan", BASE.plusSeconds(5));
        UUID hidden = kit.insertPost(author, "hidden", BASE.plusSeconds(1));
        User suspendedAuthor = kit.verifiedUser();
        UUID fromSuspended = kit.insertPost(suspendedAuthor, "x", BASE.plusSeconds(2));
        kit.setPostStatus(deleted, "DELETED");
        kit.setPostStatus(hidden, "HIDDEN");
        kit.suspend(suspendedAuthor);

        for (UUID id : List.of(UUID.randomUUID(), deleted, hidden, fromSuspended)) {
            mvc.perform(kit.authed(get("/api/posts/" + id + "/comments"), reader))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
    }

    @Test
    void walkingPagesVisitsEveryCommentExactlyOnceInOrder() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expected.add(kit.insertComment(postId, author, "comment " + i, BASE.plusSeconds(10 + i * 60L)).toString());
        }

        for (int limit : List.of(1, 3, 7, 50)) {
            assertThat(walk("/api/posts/" + postId + "/comments", author, limit)).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void aFullPageExactlyAtTheEndHasNoNextCursor() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        kit.insertComment(postId, author, "one", BASE.plusSeconds(1));
        kit.insertComment(postId, author, "two", BASE.plusSeconds(2));

        String body = mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments").param("limit", "2"), author))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat((List<String>) JsonPath.read(body, "$.items[*].id")).hasSize(2);
        assertThat(nextCursor(body)).isNull();
    }

    @Test
    void pagesStayStableWhileCommentsArriveAndAreRemoved_newOnesJoinTheEnd() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        List<UUID> original = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            original.add(kit.insertComment(postId, author, "comment " + i, BASE.plusSeconds(10 + i * 60L)));   // oldest first
        }
        String url = "/api/posts/" + postId + "/comments";

        String page1 = mvc.perform(kit.authed(get(url).param("limit", "2"), author)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((List<String>) JsonPath.read(page1, "$.items[*].id"))
                .containsExactly(original.get(0).toString(), original.get(1).toString());

        // Between the two requests: two brand-new comments arrive, and one not-yet-seen comment is deleted.
        UUID late1 = kit.insertComment(postId, author, "arrived late 1", BASE.plusSeconds(10_000));
        UUID late2 = kit.insertComment(postId, author, "arrived late 2", BASE.plusSeconds(10_001));
        kit.hideComment(original.get(2));

        List<String> rest = new ArrayList<>();
        String cursor = nextCursor(page1);
        while (cursor != null) {
            String body = mvc.perform(kit.authed(get(url).param("limit", "2").param("cursor", cursor), author))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            rest.addAll(JsonPath.read(body, "$.items[*].id"));
            cursor = nextCursor(body);
        }

        // Nothing repeated, nothing skipped (except the removed one); new comments simply follow the rest.
        assertThat(rest).containsExactly(original.get(3).toString(), original.get(4).toString(),
                late1.toString(), late2.toString());
    }

    @Test
    void commentsWithTheSameTimestampAreNeitherSkippedNorRepeated() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            ids.add(kit.insertComment(postId, author, "same instant " + i, BASE.plusSeconds(10)).toString());
        }
        // Ties are broken by id, ascending. Lower-case hex of equal length sorts like PostgreSQL's uuid.
        List<String> expected = ids.stream().sorted(Comparator.naturalOrder()).toList();

        assertThat(walk("/api/posts/" + postId + "/comments", author, 2)).containsExactlyElementsOf(expected);
        assertThat(walk("/api/posts/" + postId + "/comments", author, 3)).containsExactlyElementsOf(expected);
    }

    @Test
    void tamperedCursorsAreAClientError_neverAServerErrorOrAnInjection() throws Exception {
        User reader = kit.verifiedUser();
        UUID postId = kit.insertPost(reader, "a post", BASE);
        kit.insertComment(postId, reader, "something", BASE.plusSeconds(1));
        String validId = UUID.randomUUID().toString();

        List<String> bad = List.of(
                "garbage", "!!!", "abc", "a".repeat(500), "' OR 1=1 --", "1; DROP TABLE comments", "%00", "....",
                b64("123:not-a-uuid"), b64("not-a-number:" + validId), b64("-5:" + validId), b64(":" + validId),
                b64("123456789:"), b64(Long.MAX_VALUE + ":" + validId), b64("+1767225600000000:" + validId),
                b64("1767225600000000:" + validId.toUpperCase()), b64("1767225600000000:" + validId + ":extra"),
                b64("0:" + validId));

        for (String cursor : bad) {
            mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments").param("cursor", cursor), reader))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }
    }

    @Test
    void aForgedButWellFormedCursorIsHarmless() throws Exception {
        User reader = kit.verifiedUser();
        UUID postId = kit.insertPost(reader, "a post", BASE);
        kit.insertComment(postId, reader, "older", BASE.plusSeconds(30));
        UUID newer = kit.insertComment(postId, reader, "newer", BASE.plusSeconds(3600));
        long micros = BASE.plusSeconds(60).getEpochSecond() * 1_000_000L;

        // The client invented a position. All it can do is move its own window over comments it may read anyway.
        mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments")
                        .param("cursor", b64(micros + ":" + UUID.randomUUID())), reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(newer.toString()))
                .andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void limitIsValidated_cappedAt50_andDefaultsTo20() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        jdbc.sql("""
                        INSERT INTO comments (post_id, author_id, content, created_at)
                        SELECT :p, :a, 'comment ' || CAST(g AS text), now() - make_interval(secs => g)
                        FROM generate_series(1, 55) g""")
                .param("p", postId).param("a", author.id()).update();
        String url = "/api/posts/" + postId + "/comments";

        for (String bad : List.of("0", "-1", "-100", "abc", "1.5", "99999999999")) {
            mvc.perform(kit.authed(get(url).param("limit", bad), author)).andExpect(status().isBadRequest());
        }
        mvc.perform(kit.authed(get(url).param("limit", "1000"), author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(50))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());
        mvc.perform(kit.authed(get(url), author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(20));
    }

    // =====================================================================================
    // Delete (object-level authorisation)
    // =====================================================================================

    @Test
    void anAuthorCanDeleteTheirOwnComment_itDisappearsAndIsUncounted_butTheRowStays() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        User commenter = kit.verifiedUser();
        UUID commentId = kit.insertComment(postId, commenter, "oops", BASE.plusSeconds(1));

        mvc.perform(kit.authed(delete("/api/comments/" + commentId), commenter)).andExpect(status().isNoContent());

        mvc.perform(kit.authed(get("/api/posts/" + postId + "/comments"), commenter))
                .andExpect(jsonPath("$.items").isEmpty());
        assertThat(kit.commentStatus(commentId)).isEqualTo("DELETED");   // soft delete: kept for moderation and reports
        assertThat(kit.commentCount(postId)).isZero();
        assertThat(kit.count("SELECT count(*) FROM audit_log WHERE event = 'COMMENT_DELETED_BY_MODERATOR'", Map.of())).isZero();
    }

    @Test
    void deletingTwiceOrDeletingNothingIsNotFound_andTheCounterMovesOnce() throws Exception {
        User commenter = kit.verifiedUser();
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        UUID stays = kit.insertComment(postId, commenter, "stays", BASE.plusSeconds(1));
        UUID goes = kit.insertComment(postId, commenter, "goes", BASE.plusSeconds(2));

        mvc.perform(kit.authed(delete("/api/comments/" + goes), commenter)).andExpect(status().isNoContent());
        mvc.perform(kit.authed(delete("/api/comments/" + goes), commenter)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(delete("/api/comments/" + UUID.randomUUID()), commenter)).andExpect(status().isNotFound());

        assertThat(kit.commentCount(postId)).isEqualTo(1);
        assertThat(kit.commentStatus(stays)).isEqualTo("VISIBLE");
    }

    @Test
    void anotherStudentCannotDeleteSomeoneElsesComment() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();
        User stranger = kit.verifiedUser();
        UUID commentId = kit.insertComment(postId, commenter, "mine", BASE.plusSeconds(1));

        mvc.perform(kit.authed(delete("/api/comments/" + commentId), stranger))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(kit.commentStatus(commentId)).isEqualTo("VISIBLE");
        assertThat(kit.commentCount(postId)).isEqualTo(1);
    }

    @Test
    void theAuthorOfThePostHasNoPowerOverCommentsOnIt() throws Exception {
        User postAuthor = kit.verifiedUser();
        UUID postId = kit.insertPost(postAuthor, "my post", BASE);
        UUID commentId = kit.insertComment(postId, kit.verifiedUser(), "someone else's words", BASE.plusSeconds(1));

        mvc.perform(kit.authed(delete("/api/comments/" + commentId), postAuthor)).andExpect(status().isForbidden());

        assertThat(kit.commentStatus(commentId)).isEqualTo("VISIBLE");
    }

    @Test
    void aStudentCannotLearnThatAHiddenCommentExists_butItsAuthorCanStillDeleteIt_withoutUncountingTwice() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User commenter = kit.verifiedUser();
        User stranger = kit.verifiedUser();
        UUID commentId = kit.insertComment(postId, commenter, "moderated", BASE.plusSeconds(1));
        kit.hideComment(commentId);   // moderation already took it off the counter
        assertThat(kit.commentCount(postId)).isZero();

        mvc.perform(kit.authed(delete("/api/comments/" + commentId), stranger)).andExpect(status().isNotFound());
        assertThat(kit.commentStatus(commentId)).isEqualTo("HIDDEN");

        mvc.perform(kit.authed(delete("/api/comments/" + commentId), commenter)).andExpect(status().isNoContent());
        assertThat(kit.commentStatus(commentId)).isEqualTo("DELETED");
        assertThat(kit.commentCount(postId)).isZero();   // still 0, not -1
    }

    @Test
    void moderatorsAndAdminsCanDeleteAnyComment_andItIsAudited() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "a post", BASE);
        for (String role : List.of("MODERATOR", "ADMIN")) {
            User staff = kit.verifiedUser();
            kit.setRole(staff, role);
            UUID commentId = kit.insertComment(postId, author, "reported", BASE.plusSeconds(1));

            mvc.perform(kit.authed(delete("/api/comments/" + commentId), staff)).andExpect(status().isNoContent());

            assertThat(kit.commentStatus(commentId)).isEqualTo("DELETED");
            String metadata = jdbc.sql("""
                            SELECT CAST(metadata AS text) FROM audit_log
                            WHERE event = 'COMMENT_DELETED_BY_MODERATOR' AND user_id = :u""")
                    .param("u", staff.id()).query(String.class).single();
            assertThat(metadata).contains(commentId.toString()).contains(postId.toString()).contains(author.id().toString());
        }
        assertThat(kit.commentCount(postId)).isZero();
    }

    @Test
    void aRoleClaimInTheTokenGivesNoPower_theDatabaseDecides() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        User student = kit.verifiedUser();   // STUDENT in the database
        UUID commentId = kit.insertComment(postId, kit.verifiedUser(), "not yours", BASE.plusSeconds(1));

        mvc.perform(delete("/api/comments/" + commentId)
                        .header("Authorization", "Bearer " + kit.tokenFor(student.id(), "ADMIN")))
                .andExpect(status().isForbidden());

        assertThat(kit.commentStatus(commentId)).isEqualTo("VISIBLE");
    }

    @Test
    void aCommentCanStillBeDeletedByItsAuthorAfterThePostWasDeleted() throws Exception {
        User commenter = kit.verifiedUser();
        UUID postId = kit.insertPost(kit.verifiedUser(), "a post", BASE);
        UUID commentId = kit.insertComment(postId, commenter, "mine", BASE.plusSeconds(1));
        kit.setPostStatus(postId, "DELETED");

        mvc.perform(kit.authed(delete("/api/comments/" + commentId), commenter)).andExpect(status().isNoContent());

        assertThat(kit.commentStatus(commentId)).isEqualTo("DELETED");
        assertThat(kit.commentCount(postId)).isZero();
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private ResultActions createComment(User user, UUID postId, String content) throws Exception {
        return mvc.perform(kit.authed(post("/api/posts/" + postId + "/comments"), user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", content))));
    }

    private static String commentId(ResultActions created) throws Exception {
        return JsonPath.read(created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    /** Follows nextCursor until it is null; returns every comment id in the order received. */
    private List<String> walk(String url, User viewer, int limit) throws Exception {
        List<String> ids = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 100; guard++) {
            MockHttpServletRequestBuilder request = get(url).param("limit", Integer.toString(limit));
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(kit.authed(request, viewer)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            ids.addAll(JsonPath.read(body, "$.items[*].id"));
            cursor = nextCursor(body);
            if (cursor == null) {
                return ids;
            }
        }
        throw new AssertionError("pagination did not terminate");
    }

    private static String nextCursor(String body) {
        Map<String, Object> json = JsonPath.read(body, "$");
        return (String) json.get("nextCursor");   // null whether the key is absent or explicitly null
    }

    private static String b64(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
