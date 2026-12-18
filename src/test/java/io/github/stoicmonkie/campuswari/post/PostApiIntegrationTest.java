package io.github.stoicmonkie.campuswari.post;

import com.jayway.jsonpath.JsonPath;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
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
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 7 through the real security chain and the test database: creating, reading and deleting
 * posts, the feed, keyset pagination (stability, ties, tampered cursors), and who may do what.
 * Everything a test writes is rolled back (see {@code IntegrationTest}).
 */
@IntegrationTest
class PostApiIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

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

    // =====================================================================================
    // Authentication
    // =====================================================================================

    @Test
    void everyEndpointRequiresAuthentication() throws Exception {
        UUID someId = UUID.randomUUID();
        mvc.perform(post("/api/posts").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/posts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/posts/" + someId)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/posts/" + someId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/anyone/posts")).andExpect(status().isUnauthorized());
    }

    // =====================================================================================
    // Create
    // =====================================================================================

    @Test
    void createReturnsThePostWithTheAuthorFromTheToken() throws Exception {
        User author = verifiedUser();

        String body = createPost(author, "  Hello campus!  ")
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.content").value("Hello campus!"))
                .andExpect(jsonPath("$.author.id").value(author.id().toString()))
                .andExpect(jsonPath("$.author.username").value(author.username()))
                .andExpect(jsonPath("$.likeCount").value(0))
                .andExpect(jsonPath("$.commentCount").value(0))
                .andExpect(jsonPath("$.likedByMe").value(false))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("@example.edu").doesNotContain("email").doesNotContain("passwordHash");
        String id = JsonPath.read(body, "$.id");
        assertThat(count("SELECT count(*) FROM posts WHERE id = CAST(:id AS uuid) AND author_id = :a",
                Map.of("id", id, "a", author.id()))).isEqualTo(1);
    }

    @Test
    void anAccountWithAnUnverifiedEmailCannotPost() throws Exception {
        User unverified = users.insert(uniqueName() + "@example.edu", uniqueName(), "Unverified", "{argon2}x");

        createPost(unverified, "hello")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));
        assertThat(count("SELECT count(*) FROM posts", Map.of())).isZero();
    }

    @Test
    void aClientCannotPostAsSomeoneElseOrSetItsOwnCounters() throws Exception {
        User attacker = verifiedUser();
        User victim = verifiedUser();

        for (String extra : List.of("\"authorId\":\"" + victim.id() + "\"", "\"author_id\":\"" + victim.id() + "\"",
                "\"likeCount\":9999", "\"status\":\"HIDDEN\"", "\"createdAt\":\"2020-01-01T00:00:00Z\"")) {
            mvc.perform(authed(post("/api/posts"), attacker).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"hi\"," + extra + "}"))
                    .andExpect(status().isBadRequest());
        }
        assertThat(count("SELECT count(*) FROM posts", Map.of())).isZero();
    }

    @Test
    void contentIsRequiredAndMustNotBeBlank() throws Exception {
        User author = verifiedUser();

        mvc.perform(authed(post("/api/posts"), author).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(authed(post("/api/posts"), author).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":null}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        for (String blank : List.of("", "   ", "\n\n\t ", "  ")) {
            createPost(author, blank).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
    }

    @Test
    void lengthLimitIs2000CharactersNotBytesOrUtf16Units() throws Exception {
        User author = verifiedUser();

        createPost(author, "a".repeat(2000)).andExpect(status().isCreated());
        createPost(author, "a".repeat(2001)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // 2000 emoji are 4000 UTF-16 units and 8000 UTF-8 bytes, but still 2000 characters.
        createPost(author, "😀".repeat(2000)).andExpect(status().isCreated());
        createPost(author, "😀".repeat(2001)).andExpect(status().isBadRequest());

        // Far beyond any sane post: stopped by the coarse bean-validation guard.
        createPost(author, "a".repeat(8001)).andExpect(status().isBadRequest());
        assertThat(count("SELECT count(*) FROM posts", Map.of())).isEqualTo(2);
    }

    @Test
    void spoofingAndControlCharactersAreRejected() throws Exception {
        User author = verifiedUser();

        for (String bad : List.of("hello\u0000world", "hello\u001Bworld", "txt ‮evil", "a⁦b",
                "zero​width", "bom﻿here")) {
            createPost(author, bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        assertThat(count("SELECT count(*) FROM posts", Map.of())).isZero();
    }

    @Test
    void newlinesAreKeptAndNormalised_markupIsStoredVerbatim() throws Exception {
        User author = verifiedUser();

        createPost(author, "line one\r\nline two\rline three")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("line one\nline two\nline three"));
        createPost(author, "é")   // "e" + combining accent
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("é"));
        // Escaping markup is the client's job (see TextRules); the server must not mangle or run it.
        createPost(author, "<script>alert(1)</script> & \"quotes\"")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value("<script>alert(1)</script> & \"quotes\""));
    }

    @Test
    void indicScriptsAndEmojiJoinersSurvive() throws Exception {
        User author = verifiedUser();
        String text = "ക്‍ഷ 👨‍👩‍👧";   // Malayalam + family emoji

        createPost(author, text).andExpect(status().isCreated()).andExpect(jsonPath("$.content").value(text));
    }

    // =====================================================================================
    // Read one
    // =====================================================================================

    @Test
    void getReturnsAPostWithOnlyPublicAuthorFields() throws Exception {
        User author = verifiedUser();
        UUID postId = insertPost(author, "hello", BASE);
        User reader = verifiedUser();

        String body = mvc.perform(authed(get("/api/posts/" + postId), reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(postId.toString()))
                .andExpect(jsonPath("$.author.username").value(author.username()))
                .andExpect(jsonPath("$.likedByMe").value(false))
                .andReturn().getResponse().getContentAsString();

        Map<String, Object> authorJson = JsonPath.read(body, "$.author");
        // Nulls are omitted from JSON, so avatarUrl may be absent; nothing outside this set may ever appear.
        assertThat(authorJson.keySet()).contains("id", "username", "displayName")
                .isSubsetOf("id", "username", "displayName", "avatarUrl");
        assertThat(body).doesNotContain("email").doesNotContain("role").doesNotContain("passwordHash");
    }

    @Test
    void likedByMeIsPerViewer() throws Exception {
        User author = verifiedUser();
        User fan = verifiedUser();
        User other = verifiedUser();
        UUID postId = insertPost(author, "hello", BASE);
        jdbc.sql("INSERT INTO post_likes (post_id, user_id) VALUES (:p, :u)").param("p", postId).param("u", fan.id()).update();

        mvc.perform(authed(get("/api/posts/" + postId), fan)).andExpect(jsonPath("$.likedByMe").value(true));
        mvc.perform(authed(get("/api/posts/" + postId), other)).andExpect(jsonPath("$.likedByMe").value(false));
        mvc.perform(authed(get("/api/posts"), fan)).andExpect(jsonPath("$.items[0].likedByMe").value(true));
        mvc.perform(authed(get("/api/users/" + author.username() + "/posts"), other))
                .andExpect(jsonPath("$.items[0].likedByMe").value(false));
    }

    @Test
    void missingDeletedHiddenAndSuspendedAuthorPostsAreAllJustNotFound() throws Exception {
        User author = verifiedUser();
        User reader = verifiedUser();
        UUID deleted = insertPost(author, "gone", BASE);
        UUID hidden = insertPost(author, "hidden", BASE.plusSeconds(1));
        UUID fromSuspended = insertPost(verifiedUser(), "from a suspended author", BASE.plusSeconds(2));
        setPostStatus(deleted, "DELETED");
        setPostStatus(hidden, "HIDDEN");
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = (SELECT author_id FROM posts WHERE id = :p)")
                .param("p", fromSuspended).update();

        for (UUID id : List.of(UUID.randomUUID(), deleted, hidden, fromSuspended)) {
            mvc.perform(authed(get("/api/posts/" + id), reader))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
    }

    @Test
    void aMalformedPostIdIsAClientError_neverAServerError() throws Exception {
        User reader = verifiedUser();
        for (String bad : List.of("not-a-uuid", "123", "00000000-0000-0000-0000-00000000000g")) {
            mvc.perform(authed(get("/api/posts/" + bad), reader)).andExpect(status().isBadRequest());
            mvc.perform(authed(delete("/api/posts/" + bad), reader)).andExpect(status().isBadRequest());
        }
    }

    // =====================================================================================
    // Delete (object-level authorisation)
    // =====================================================================================

    @Test
    void anAuthorCanDeleteTheirOwnPost_itDisappearsButTheRowStays() throws Exception {
        User author = verifiedUser();
        UUID postId = insertPost(author, "oops", BASE);

        mvc.perform(authed(delete("/api/posts/" + postId), author)).andExpect(status().isNoContent());

        mvc.perform(authed(get("/api/posts/" + postId), author)).andExpect(status().isNotFound());
        mvc.perform(authed(get("/api/posts"), author)).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(authed(get("/api/users/" + author.username() + "/posts"), author)).andExpect(jsonPath("$.items").isEmpty());
        assertThat(postStatus(postId)).isEqualTo("DELETED");   // soft delete: kept for moderation and reports
        assertThat(count("SELECT count(*) FROM audit_log WHERE event = 'POST_DELETED_BY_MODERATOR'", Map.of())).isZero();
    }

    @Test
    void deletingTwiceOrDeletingNothingIsNotFound() throws Exception {
        User author = verifiedUser();
        UUID postId = insertPost(author, "once", BASE);

        mvc.perform(authed(delete("/api/posts/" + postId), author)).andExpect(status().isNoContent());
        mvc.perform(authed(delete("/api/posts/" + postId), author)).andExpect(status().isNotFound());
        mvc.perform(authed(delete("/api/posts/" + UUID.randomUUID()), author)).andExpect(status().isNotFound());
    }

    @Test
    void anotherStudentCannotDeleteSomeoneElsesPost() throws Exception {
        User author = verifiedUser();
        User stranger = verifiedUser();
        UUID postId = insertPost(author, "mine", BASE);

        mvc.perform(authed(delete("/api/posts/" + postId), stranger))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(postStatus(postId)).isEqualTo("VISIBLE");
    }

    @Test
    void aStudentCannotLearnThatAHiddenPostExists_butItsAuthorCanStillDeleteIt() throws Exception {
        User author = verifiedUser();
        User stranger = verifiedUser();
        UUID postId = insertPost(author, "moderated", BASE);
        setPostStatus(postId, "HIDDEN");

        mvc.perform(authed(delete("/api/posts/" + postId), stranger)).andExpect(status().isNotFound());
        assertThat(postStatus(postId)).isEqualTo("HIDDEN");

        mvc.perform(authed(delete("/api/posts/" + postId), author)).andExpect(status().isNoContent());
        assertThat(postStatus(postId)).isEqualTo("DELETED");
    }

    @Test
    void moderatorsAndAdminsCanDeleteAnyPost_andItIsAudited() throws Exception {
        User author = verifiedUser();
        for (String role : List.of("MODERATOR", "ADMIN")) {
            User staff = verifiedUser();
            setRole(staff, role);
            UUID postId = insertPost(author, "reported", BASE);

            mvc.perform(authed(delete("/api/posts/" + postId), staff)).andExpect(status().isNoContent());

            assertThat(postStatus(postId)).isEqualTo("DELETED");
            String metadata = jdbc.sql("""
                            SELECT CAST(metadata AS text) FROM audit_log
                            WHERE event = 'POST_DELETED_BY_MODERATOR' AND user_id = :u""")
                    .param("u", staff.id()).query(String.class).single();
            assertThat(metadata).contains(postId.toString()).contains(author.id().toString());
        }
    }

    @Test
    void aRoleClaimInTheTokenGivesNoPower_theDatabaseDecides() throws Exception {
        User author = verifiedUser();
        User student = verifiedUser();   // STUDENT in the database
        UUID postId = insertPost(author, "mine", BASE);

        mvc.perform(delete("/api/posts/" + postId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(student.id(), "ADMIN")))
                .andExpect(status().isForbidden());

        assertThat(postStatus(postId)).isEqualTo("VISIBLE");
    }

    // =====================================================================================
    // Feed and pagination
    // =====================================================================================

    @Test
    void feedIsNewestFirstAndOnlyShowsLivePosts() throws Exception {
        User a = verifiedUser();
        User b = verifiedUser();
        User suspended = verifiedUser();
        UUID oldest = insertPost(a, "oldest", BASE);
        UUID middle = insertPost(b, "middle", BASE.plusSeconds(60));
        UUID newest = insertPost(a, "newest", BASE.plusSeconds(120));
        setPostStatus(insertPost(a, "deleted", BASE.plusSeconds(180)), "DELETED");
        setPostStatus(insertPost(a, "hidden", BASE.plusSeconds(181)), "HIDDEN");
        insertPost(suspended, "from a suspended author", BASE.plusSeconds(182));
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = :u").param("u", suspended.id()).update();

        String body = mvc.perform(authed(get("/api/posts"), a)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat((List<String>) JsonPath.read(body, "$.items[*].id"))
                .containsExactly(newest.toString(), middle.toString(), oldest.toString());
        assertThat(nextCursor(body)).isNull();
    }

    @Test
    void emptyFeedIsAnEmptyPage() throws Exception {
        mvc.perform(authed(get("/api/posts"), verifiedUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void walkingPagesVisitsEveryPostExactlyOnce() throws Exception {
        User author = verifiedUser();
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expected.add(0, insertPost(author, "post " + i, BASE.plusSeconds(i * 60L)).toString());   // newest first
        }

        assertThat(walk("/api/posts", author, 3)).containsExactlyElementsOf(expected);
        assertThat(walk("/api/posts", author, 1)).containsExactlyElementsOf(expected);
        assertThat(walk("/api/posts", author, 7)).containsExactlyElementsOf(expected);
        assertThat(walk("/api/users/" + author.username() + "/posts", author, 2)).containsExactlyElementsOf(expected);
    }

    @Test
    void aFullPageExactlyAtTheEndHasNoNextCursor() throws Exception {
        User author = verifiedUser();
        insertPost(author, "one", BASE);
        insertPost(author, "two", BASE.plusSeconds(1));

        String body = mvc.perform(authed(get("/api/posts").param("limit", "2"), author)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat((List<String>) JsonPath.read(body, "$.items[*].id")).hasSize(2);
        assertThat(nextCursor(body)).isNull();
    }

    @Test
    void pagesStayStableWhileNewPostsArriveAndOldOnesDisappear() throws Exception {
        User author = verifiedUser();
        List<UUID> original = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            original.add(0, insertPost(author, "post " + i, BASE.plusSeconds(i * 60L)));   // newest first
        }

        String page1 = mvc.perform(authed(get("/api/posts").param("limit", "2"), author)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((List<String>) JsonPath.read(page1, "$.items[*].id"))
                .containsExactly(original.get(0).toString(), original.get(1).toString());

        // Between the two requests: two brand-new posts arrive, and one not-yet-seen post is deleted.
        UUID newer1 = insertPost(author, "arrived late 1", BASE.plusSeconds(10_000));
        UUID newer2 = insertPost(author, "arrived late 2", BASE.plusSeconds(10_001));
        setPostStatus(original.get(3), "DELETED");

        List<String> rest = new ArrayList<>();
        String cursor = nextCursor(page1);
        while (cursor != null) {
            String body = mvc.perform(authed(get("/api/posts").param("limit", "2").param("cursor", cursor), author))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            rest.addAll(JsonPath.read(body, "$.items[*].id"));
            cursor = nextCursor(body);
        }

        // Nothing repeated, nothing skipped (except the deleted one), and the new posts do not shift the window.
        assertThat(rest).containsExactly(original.get(2).toString(), original.get(4).toString(), original.get(5).toString())
                .doesNotContain(newer1.toString(), newer2.toString());
    }

    @Test
    void postsWithTheSameTimestampAreNeitherSkippedNorRepeated() throws Exception {
        User author = verifiedUser();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            ids.add(insertPost(author, "same instant " + i, BASE).toString());
        }
        // Ties are broken by id, descending. Lower-case hex of equal length sorts like PostgreSQL's uuid.
        List<String> expected = ids.stream().sorted(Comparator.reverseOrder()).toList();

        assertThat(walk("/api/posts", author, 2)).containsExactlyElementsOf(expected);
        assertThat(walk("/api/posts", author, 3)).containsExactlyElementsOf(expected);
    }

    @Test
    void tamperedCursorsAreAClientError_neverAServerErrorOrAnInjection() throws Exception {
        User reader = verifiedUser();
        insertPost(reader, "something", BASE);
        String validId = UUID.randomUUID().toString();

        List<String> bad = List.of(
                "garbage", "!!!", "abc", "a".repeat(500), "' OR 1=1 --", "1; DROP TABLE posts", "%00", "....",
                b64("123:not-a-uuid"), b64("not-a-number:" + validId), b64("-5:" + validId), b64(":" + validId),
                b64("123456789:"), b64(Long.MAX_VALUE + ":" + validId), b64("+1767225600000000:" + validId),
                b64("1767225600000000:" + validId.toUpperCase()), b64("1767225600000000:" + validId + ":extra"),
                b64("00001767225600000000:" + validId), b64("0:" + validId));

        for (String cursor : bad) {
            mvc.perform(authed(get("/api/posts").param("cursor", cursor), reader))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
            mvc.perform(authed(get("/api/users/" + reader.username() + "/posts").param("cursor", cursor), reader))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
        }
    }

    @Test
    void aForgedButWellFormedCursorIsHarmless() throws Exception {
        User reader = verifiedUser();
        UUID older = insertPost(reader, "older", BASE);
        insertPost(reader, "newer", BASE.plusSeconds(3600));
        long micros = BASE.plusSeconds(60).getEpochSecond() * 1_000_000L;

        // The client invented a position. All it can do is move its own window over posts it may read anyway.
        mvc.perform(authed(get("/api/posts").param("cursor", b64(micros + ":" + UUID.randomUUID())), reader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(older.toString()))
                .andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void limitIsValidated_cappedAt50_andDefaultsTo20() throws Exception {
        User author = verifiedUser();
        jdbc.sql("""
                        INSERT INTO posts (author_id, content, created_at)
                        SELECT :a, 'post ' || CAST(g AS text), now() - make_interval(secs => g)
                        FROM generate_series(1, 55) g""")
                .param("a", author.id()).update();

        for (String bad : List.of("0", "-1", "-100", "abc", "1.5", "99999999999")) {
            mvc.perform(authed(get("/api/posts").param("limit", bad), author)).andExpect(status().isBadRequest());
        }
        mvc.perform(authed(get("/api/posts").param("limit", "1000"), author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(50))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());
        mvc.perform(authed(get("/api/posts"), author))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(20));
        mvc.perform(authed(get("/api/posts").param("limit", "1"), author))
                .andExpect(jsonPath("$.items.length()").value(1));
    }

    // =====================================================================================
    // A user's own posts
    // =====================================================================================

    @Test
    void aUsersPostsAreOnlyTheirOwnLivePosts() throws Exception {
        User alice = verifiedUser();
        User bob = verifiedUser();
        UUID a1 = insertPost(alice, "alice 1", BASE);
        UUID a2 = insertPost(alice, "alice 2", BASE.plusSeconds(10));
        insertPost(bob, "bob 1", BASE.plusSeconds(20));
        setPostStatus(insertPost(alice, "alice deleted", BASE.plusSeconds(30)), "DELETED");

        String body = mvc.perform(authed(get("/api/users/" + alice.username() + "/posts"), bob))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat((List<String>) JsonPath.read(body, "$.items[*].id")).containsExactly(a2.toString(), a1.toString());
        assertThat((List<String>) JsonPath.read(body, "$.items[*].author.username")).containsOnly(alice.username());
    }

    @Test
    void aUsersPostsForAnUnknownMalformedOrSuspendedUserAreAllNotFound() throws Exception {
        User reader = verifiedUser();
        User suspended = verifiedUser();
        insertPost(suspended, "hello", BASE);
        jdbc.sql("UPDATE users SET status = 'SUSPENDED' WHERE id = :u").param("u", suspended.id()).update();

        for (String username : List.of("nobody-here", "me", "a", "UPPER_and_$ymbols", suspended.username())) {
            mvc.perform(authed(get("/api/users/" + username + "/posts"), reader))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private User verifiedUser() {
        String username = uniqueName();
        User user = users.insert(username + "@example.edu", username, "Display " + username, "{argon2}not-a-real-hash");
        jdbc.sql("UPDATE users SET email_verified_at = now() WHERE id = :id").param("id", user.id()).update();
        return users.findById(user.id()).orElseThrow();
    }

    private void setRole(User user, String role) {
        jdbc.sql("UPDATE users SET role = :r WHERE id = :id").param("r", role).param("id", user.id()).update();
    }

    private static String uniqueName() {
        return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private UUID insertPost(User author, String content, Instant createdAt) {
        return jdbc.sql("INSERT INTO posts (author_id, content, created_at) VALUES (:a, :c, :t) RETURNING id")
                .param("a", author.id())
                .param("c", content)
                .param("t", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                .query(UUID.class).single();
    }

    private void setPostStatus(UUID postId, String status) {
        jdbc.sql("UPDATE posts SET status = :s WHERE id = :id").param("s", status).param("id", postId).update();
    }

    private String postStatus(UUID postId) {
        return jdbc.sql("SELECT status FROM posts WHERE id = :id").param("id", postId).query(String.class).single();
    }

    private int count(String sql, Map<String, Object> params) {
        var spec = jdbc.sql(sql);
        for (var entry : params.entrySet()) {
            spec = spec.param(entry.getKey(), entry.getValue());
        }
        return spec.query(Integer.class).single();
    }

    private ResultActions createPost(User author, String content) throws Exception {
        return mvc.perform(authed(post("/api/posts"), author).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("content", content))));
    }

    /** Follows nextCursor until it is null; returns every post id in the order received. */
    private List<String> walk(String url, User viewer, int limit) throws Exception {
        List<String> ids = new ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 100; guard++) {
            MockHttpServletRequestBuilder request = get(url).param("limit", Integer.toString(limit));
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(authed(request, viewer)).andExpect(status().isOk())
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
        return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String tokenFor(UUID userId, String roleClaim) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(props.security().jwt().issuer())
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofMinutes(15)))
                .id(UUID.randomUUID().toString())
                .claim("role", roleClaim)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.ES256).build(), claims))
                .getTokenValue();
    }

    private MockHttpServletRequestBuilder authed(MockHttpServletRequestBuilder request, User user) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user.id(), user.role().name()));
    }
}
