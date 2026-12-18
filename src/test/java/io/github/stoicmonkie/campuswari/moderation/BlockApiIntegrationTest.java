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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 9a through the real security chain and the test database: blocking and unblocking, and the
 * rule that a block hides both people from each other in the feed, profiles, single posts, comments,
 * likes and deletes, while everyone else is unaffected. Everything a test writes is rolled back.
 *
 * <p>Note: inside one rolled-back transaction {@code now()} is the same for every insert, so rows
 * created in a test share a {@code created_at}. The block list paging test relies on the tie-breaker.
 */
@IntegrationTest
class BlockApiIntegrationTest {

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
    // Authentication and the block endpoints themselves
    // =====================================================================================

    @Test
    void everyBlockEndpointRequiresAuthentication() throws Exception {
        UUID someId = UUID.randomUUID();
        mvc.perform(put("/api/users/" + someId + "/block")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/users/" + someId + "/block")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/users/me/blocks")).andExpect(status().isUnauthorized());
    }

    @Test
    void blockingIsIdempotentAndStoresOneRow() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();

        block(a, b);
        block(a, b);

        assertThat(blockRows(a, b)).isEqualTo(1);
    }

    @Test
    void unblockingIsIdempotentAndWorksEvenIfNothingWasBlocked() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();

        unblock(a, b);          // never blocked
        unblock(a, UUID.randomUUID());   // an id that does not exist: same answer, nothing learned
        block(a, b);
        unblock(a, b);
        unblock(a, b);

        assertThat(blockRows(a, b)).isZero();
    }

    @Test
    void youCannotBlockYourself() throws Exception {
        User a = kit.verifiedUser();

        mvc.perform(kit.authed(put("/api/users/" + a.id() + "/block"), a))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(kit.count("SELECT count(*) FROM user_blocks", Map.of())).isZero();
    }

    @Test
    void blockingAnUnknownOrSuspendedUserIsNotFoundAndAMalformedIdIsABadRequest() throws Exception {
        User a = kit.verifiedUser();
        User suspended = kit.verifiedUser();
        kit.suspend(suspended);

        mvc.perform(kit.authed(put("/api/users/" + UUID.randomUUID() + "/block"), a)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(put("/api/users/" + suspended.id() + "/block"), a)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(put("/api/users/not-a-uuid/block"), a)).andExpect(status().isBadRequest());
        assertThat(kit.count("SELECT count(*) FROM user_blocks", Map.of())).isZero();
    }

    @Test
    void aBlockedPersonCanBlockBackAndEachListShowsOnlyOwnBlocks() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        block(a, b);

        block(b, a);   // allowed: the target is a normal visible account to the API

        assertThat(blockRows(a, b)).isEqualTo(1);
        assertThat(blockRows(b, a)).isEqualTo(1);
        assertThat(ids(a, "/api/users/me/blocks")).containsExactly(b.id().toString());
        assertThat(ids(b, "/api/users/me/blocks")).containsExactly(a.id().toString());
    }

    @Test
    void theBlockListShowsOnlyWhoTheCallerBlockedAndNothingPrivate() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();
        User d = kit.verifiedUser();
        block(a, b);
        block(a, c);
        block(d, a);   // d blocked a: a must not be able to see that

        String body = mvc.perform(kit.authed(get("/api/users/me/blocks"), a))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].username").exists())
                .andExpect(jsonPath("$.items[0].blockedAt").exists())
                .andReturn().getResponse().getContentAsString();

        List<String> listed = JsonPath.read(body, "$.items[*].id");
        assertThat(listed).containsExactlyInAnyOrder(b.id().toString(), c.id().toString());
        assertThat(body).doesNotContain(d.id().toString()).doesNotContain("email").doesNotContain("role")
                .doesNotContain("status").doesNotContain("passwordHash");
    }

    @Test
    void theBlockListPagesWithoutSkippingOrRepeatingEvenWhenTimestampsTie() throws Exception {
        User a = kit.verifiedUser();
        List<User> targets = List.of(kit.verifiedUser(), kit.verifiedUser(), kit.verifiedUser());
        for (User t : targets) {
            block(a, t);   // all three share one created_at inside this transaction
        }

        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            MockHttpServletRequestBuilder request = get("/api/users/me/blocks").param("limit", "2");
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(kit.authed(request, a)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            List<String> page = JsonPath.read(body, "$.items[*].id");
            seen.addAll(page);
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(pages).isEqualTo(2);
        assertThat(seen).containsExactlyInAnyOrderElementsOf(targets.stream().map(t -> t.id().toString()).toList());
    }

    // =====================================================================================
    // The feed and profiles
    // =====================================================================================

    @Test
    void aBlockHidesBothPeopleFromEachOthersFeedAndNobodyElseIsAffected() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();
        UUID pa = kit.insertPost(a, "from a", BASE);
        UUID pb = kit.insertPost(b, "from b", BASE.plusSeconds(1));
        UUID pc = kit.insertPost(c, "from c", BASE.plusSeconds(2));

        block(a, b);

        assertThat(ids(a, "/api/posts?limit=50")).containsExactly(s(pc), s(pa));
        assertThat(ids(b, "/api/posts?limit=50")).containsExactly(s(pc), s(pb));
        assertThat(ids(c, "/api/posts?limit=50")).containsExactly(s(pc), s(pb), s(pa));
    }

    @Test
    void unblockingBringsEverythingBack() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        UUID pa = kit.insertPost(a, "from a", BASE);
        UUID pb = kit.insertPost(b, "from b", BASE.plusSeconds(1));

        block(a, b);
        assertThat(ids(a, "/api/posts?limit=50")).containsExactly(s(pa));
        unblock(a, b);

        assertThat(ids(a, "/api/posts?limit=50")).containsExactly(s(pb), s(pa));
        assertThat(ids(b, "/api/posts?limit=50")).containsExactly(s(pb), s(pa));
    }

    @Test
    void feedPagingStaysCorrectWhenABlockedAuthorIsInterleaved() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();   // blocked by a
        User c = kit.verifiedUser();
        List<String> fromC = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            User author = i % 2 == 0 ? b : c;
            UUID id = kit.insertPost(author, "post " + i, BASE.plusSeconds(i));
            if (author == c) {
                fromC.add(0, s(id));   // newest first
            }
        }
        block(a, b);

        List<String> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            MockHttpServletRequestBuilder request = get("/api/posts").param("limit", "2");
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            String body = mvc.perform(kit.authed(request, a)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            List<String> page = JsonPath.read(body, "$.items[*].id");
            seen.addAll(page);
            cursor = JsonPath.read(body, "$.nextCursor");
            pages++;
        } while (cursor != null && pages < 10);

        assertThat(seen).containsExactlyElementsOf(fromC);
        assertThat(pages).isEqualTo(2);
    }

    @Test
    void profilesAndUserPostListsAreNotFoundBothWaysButFineForOthers() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();
        kit.insertPost(b, "from b", BASE);
        kit.insertPost(a, "from a", BASE);
        block(a, b);

        mvc.perform(kit.authed(get("/api/users/" + b.username()), a)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/users/" + a.username()), b)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/users/" + b.username() + "/posts"), a)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/users/" + a.username() + "/posts"), b)).andExpect(status().isNotFound());

        mvc.perform(kit.authed(get("/api/users/" + b.username()), c)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/users/" + a.username() + "/posts"), c)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/users/" + a.username()), a)).andExpect(status().isOk());   // yourself
    }

    @Test
    void theNotFoundForABlockedProfileLooksLikeTheNotFoundForAnUnknownOne() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        block(a, b);

        String blocked = mvc.perform(kit.authed(get("/api/users/" + b.username()), a))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        String unknown = mvc.perform(kit.authed(get("/api/users/" + ApiTestKit.uniqueName()), a))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(blocked, "$.code")).isEqualTo(JsonPath.read(unknown, "$.code"));
        assertThat((String) JsonPath.read(blocked, "$.detail")).isEqualTo(JsonPath.read(unknown, "$.detail"));
    }

    // =====================================================================================
    // Single posts, likes, comments
    // =====================================================================================

    @Test
    void aSinglePostIsNotFoundBothWays() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();
        UUID pa = kit.insertPost(a, "from a", BASE);
        UUID pb = kit.insertPost(b, "from b", BASE);
        block(a, b);

        mvc.perform(kit.authed(get("/api/posts/" + pb), a)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/posts/" + pa), b)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(get("/api/posts/" + pa), c)).andExpect(status().isOk());
        mvc.perform(kit.authed(get("/api/posts/" + pb), c)).andExpect(status().isOk());
    }

    @Test
    void likingAndCommentingAcrossABlockIsNotFoundAndChangesNoCounter() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        UUID pa = kit.insertPost(a, "from a", BASE);
        UUID pb = kit.insertPost(b, "from b", BASE);
        block(a, b);

        for (var attempt : List.of(new User[]{a, b}, new User[]{b, a})) {   // {actor, post owner}
            User actor = attempt[0];
            UUID target = attempt[1] == b ? pb : pa;
            mvc.perform(kit.authed(put("/api/posts/" + target + "/like"), actor)).andExpect(status().isNotFound());
            mvc.perform(kit.authed(delete("/api/posts/" + target + "/like"), actor)).andExpect(status().isNotFound());
            mvc.perform(kit.authed(post("/api/posts/" + target + "/comments"), actor)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                    .andExpect(status().isNotFound());
            mvc.perform(kit.authed(get("/api/posts/" + target + "/comments"), actor)).andExpect(status().isNotFound());
        }

        for (UUID p : List.of(pa, pb)) {
            assertThat(kit.likeCount(p)).isZero();
            assertThat(kit.likeRows(p)).isZero();
            assertThat(kit.commentCount(p)).isZero();
            assertThat(kit.visibleCommentRows(p)).isZero();
        }
    }

    @Test
    void aThirdPartyCanStillLikeAndCommentOnBothPosts() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();
        UUID pb = kit.insertPost(b, "from b", BASE);
        block(a, b);

        mvc.perform(kit.authed(put("/api/posts/" + pb + "/like"), c)).andExpect(status().isOk());
        mvc.perform(kit.authed(post("/api/posts/" + pb + "/comments"), c)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}"))
                .andExpect(status().isCreated());

        assertThat(kit.likeCount(pb)).isEqualTo(1);
        assertThat(kit.commentCount(pb)).isEqualTo(1);
    }

    @Test
    void theCommentListHidesCommentsByAnyoneBlockedEitherWayButNeverTouchesTheCounter() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();
        UUID post = kit.insertPost(c, "from c", BASE);
        UUID ca = kit.insertComment(post, a, "by a", BASE.plusSeconds(1));
        UUID cb = kit.insertComment(post, b, "by b", BASE.plusSeconds(2));
        UUID cc = kit.insertComment(post, c, "by c", BASE.plusSeconds(3));
        block(a, b);

        assertThat(ids(a, "/api/posts/" + post + "/comments")).containsExactly(s(ca), s(cc));
        assertThat(ids(b, "/api/posts/" + post + "/comments")).containsExactly(s(cb), s(cc));
        assertThat(ids(c, "/api/posts/" + post + "/comments")).containsExactly(s(ca), s(cb), s(cc));

        // The counter is a property of the post, the same for everyone: blocks do not change it.
        assertThat(kit.commentCount(post)).isEqualTo(3).isEqualTo(kit.visibleCommentRows(post));
    }

    // =====================================================================================
    // Deleting across a block, and staff
    // =====================================================================================

    @Test
    void deletingSomeoneElsesContentAcrossABlockIsNotFoundWhereOtherwiseItWouldBeForbidden() throws Exception {
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();   // blocked by a
        User c = kit.verifiedUser();   // unrelated
        UUID post = kit.insertPost(a, "from a", BASE);
        UUID comment = kit.insertComment(post, a, "by a", BASE.plusSeconds(1));
        block(a, b);

        mvc.perform(kit.authed(delete("/api/posts/" + post), b)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(delete("/api/comments/" + comment), b)).andExpect(status().isNotFound());
        mvc.perform(kit.authed(delete("/api/posts/" + post), c)).andExpect(status().isForbidden());
        mvc.perform(kit.authed(delete("/api/comments/" + comment), c)).andExpect(status().isForbidden());

        assertThat(kit.postStatus(post)).isEqualTo("VISIBLE");
        assertThat(kit.commentStatus(comment)).isEqualTo("VISIBLE");
    }

    @Test
    void aBlockDoesNotStopAModeratorFromDeleting() throws Exception {
        User a = kit.verifiedUser();
        User mod = kit.verifiedUser();
        kit.setRole(mod, "MODERATOR");
        User freshMod = users.findById(mod.id()).orElseThrow();
        UUID post = kit.insertPost(a, "from a", BASE);
        block(a, freshMod);   // the author blocked the moderator

        mvc.perform(kit.authed(delete("/api/posts/" + post), freshMod)).andExpect(status().isNoContent());

        assertThat(kit.postStatus(post)).isEqualTo("DELETED");
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private void block(User blocker, User target) throws Exception {
        mvc.perform(kit.authed(put("/api/users/" + target.id() + "/block"), blocker)).andExpect(status().isNoContent());
    }

    private void unblock(User blocker, User target) throws Exception {
        unblock(blocker, target.id());
    }

    private void unblock(User blocker, UUID targetId) throws Exception {
        mvc.perform(kit.authed(delete("/api/users/" + targetId + "/block"), blocker)).andExpect(status().isNoContent());
    }

    private int blockRows(User blocker, User blocked) {
        return kit.count("SELECT count(*) FROM user_blocks WHERE blocker_id = :a AND blocked_id = :b",
                Map.of("a", blocker.id(), "b", blocked.id()));
    }

    /** The ids in {@code items} of a 200 response, in order. */
    private List<String> ids(User viewer, String url) throws Exception {
        String body = mvc.perform(kit.authed(get(url), viewer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.items[*].id");
    }

    private static String s(UUID id) {
        return id.toString();
    }
}
