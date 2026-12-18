package io.github.stoicmonkie.campuswari.post;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Patch 8, likes, through the real security chain and the test database. The rule under test:
 * {@code posts.like_count} equals the number of like rows, and only a change that really happened
 * moves it. Everything a test writes is rolled back (see {@code IntegrationTest}); the races are in
 * {@code EngagementConcurrencyIntegrationTest}.
 */
@IntegrationTest
class LikeApiIntegrationTest {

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

    @Test
    void bothEndpointsRequireAuthentication() throws Exception {
        UUID someId = UUID.randomUUID();
        mvc.perform(put("/api/posts/" + someId + "/like")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/posts/" + someId + "/like")).andExpect(status().isUnauthorized());
    }

    @Test
    void likingReturnsTheNewState_andOtherReadersSeeTheCountButNotTheLike() throws Exception {
        User author = kit.verifiedUser();
        User fan = kit.verifiedUser();
        User other = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "hello", ApiTestKit.BASE);

        like(fan, postId).andExpect(status().isOk())
                .andExpect(jsonPath("$.likedByMe").value(true))
                .andExpect(jsonPath("$.likeCount").value(1));

        mvc.perform(kit.authed(get("/api/posts/" + postId), fan))
                .andExpect(jsonPath("$.likedByMe").value(true))
                .andExpect(jsonPath("$.likeCount").value(1));
        mvc.perform(kit.authed(get("/api/posts/" + postId), other))
                .andExpect(jsonPath("$.likedByMe").value(false))
                .andExpect(jsonPath("$.likeCount").value(1));
    }

    @Test
    void theResponseNamesNobody() throws Exception {
        User fan = kit.verifiedUser();
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);

        String body = like(fan, postId).andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(fan.id().toString()).doesNotContain(fan.username()).doesNotContain("email");
    }

    @Test
    void likingTwiceCountsOnce() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);
        User fan = kit.verifiedUser();

        for (int i = 0; i < 3; i++) {
            like(fan, postId).andExpect(status().isOk()).andExpect(jsonPath("$.likeCount").value(1));
        }

        assertThat(kit.likeRows(postId)).isEqualTo(1);
        assertThat(kit.likeCount(postId)).isEqualTo(1);
    }

    @Test
    void unlikingRemovesTheLike_andUnlikingAgainChangesNothing() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);
        User fan = kit.verifiedUser();
        like(fan, postId);

        unlike(fan, postId).andExpect(status().isOk())
                .andExpect(jsonPath("$.likedByMe").value(false))
                .andExpect(jsonPath("$.likeCount").value(0));
        unlike(fan, postId).andExpect(status().isOk()).andExpect(jsonPath("$.likeCount").value(0));

        assertThat(kit.likeRows(postId)).isZero();
        assertThat(kit.likeCount(postId)).isZero();   // never -1 (the table would refuse it anyway)
    }

    @Test
    void unlikingWithoutEverLikingLeavesOtherPeoplesLikesAlone() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);
        User fan = kit.verifiedUser();
        User stranger = kit.verifiedUser();
        like(fan, postId);

        unlike(stranger, postId).andExpect(status().isOk()).andExpect(jsonPath("$.likeCount").value(1));

        assertThat(kit.likeRows(postId)).isEqualTo(1);
        assertThat(kit.likeCount(postId)).isEqualTo(1);
    }

    @Test
    void severalUsersLike_theCounterMatchesTheRows() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);
        User a = kit.verifiedUser();
        User b = kit.verifiedUser();
        User c = kit.verifiedUser();

        like(a, postId);
        like(b, postId);
        like(c, postId).andExpect(jsonPath("$.likeCount").value(3));
        unlike(b, postId).andExpect(jsonPath("$.likeCount").value(2));

        assertThat(kit.likeRows(postId)).isEqualTo(2);
        assertThat(kit.likeCount(postId)).isEqualTo(2);
    }

    @Test
    void anAuthorMayLikeTheirOwnPost() throws Exception {
        User author = kit.verifiedUser();
        UUID postId = kit.insertPost(author, "mine", ApiTestKit.BASE);

        like(author, postId).andExpect(status().isOk()).andExpect(jsonPath("$.likeCount").value(1));
    }

    @Test
    void missingDeletedHiddenAndSuspendedAuthorPostsAreJustNotFound() throws Exception {
        User fan = kit.verifiedUser();
        User author = kit.verifiedUser();
        UUID deleted = kit.insertPost(author, "gone", ApiTestKit.BASE);
        UUID hidden = kit.insertPost(author, "hidden", ApiTestKit.BASE.plusSeconds(1));
        User suspendedAuthor = kit.verifiedUser();
        UUID fromSuspended = kit.insertPost(suspendedAuthor, "from a suspended author", ApiTestKit.BASE.plusSeconds(2));
        kit.setPostStatus(deleted, "DELETED");
        kit.setPostStatus(hidden, "HIDDEN");
        kit.suspend(suspendedAuthor);

        for (UUID id : List.of(UUID.randomUUID(), deleted, hidden, fromSuspended)) {
            like(fan, id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
            unlike(fan, id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
        assertThat(kit.count("SELECT count(*) FROM post_likes", java.util.Map.of())).isZero();
    }

    @Test
    void aMalformedPostIdIsAClientError_neverAServerError() throws Exception {
        User fan = kit.verifiedUser();
        for (String bad : List.of("not-a-uuid", "123", "00000000-0000-0000-0000-00000000000g")) {
            mvc.perform(kit.authed(put("/api/posts/" + bad + "/like"), fan)).andExpect(status().isBadRequest());
            mvc.perform(kit.authed(delete("/api/posts/" + bad + "/like"), fan)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void anAccountWithAnUnverifiedEmailCannotLike() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);
        User unverified = kit.unverifiedUser();

        like(unverified, postId).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        assertThat(kit.likeRows(postId)).isZero();
        assertThat(kit.likeCount(postId)).isZero();
    }

    @Test
    void aRoleClaimInTheTokenChangesNothing_likesAreAlwaysTheCallersOwn() throws Exception {
        UUID postId = kit.insertPost(kit.verifiedUser(), "hello", ApiTestKit.BASE);
        User student = kit.verifiedUser();

        mvc.perform(put("/api/posts/" + postId + "/like")
                        .header("Authorization", "Bearer " + kit.tokenFor(student.id(), "ADMIN")))
                .andExpect(status().isOk());

        // The like row belongs to the token's subject and nobody else.
        assertThat(kit.count("SELECT count(*) FROM post_likes WHERE post_id = :p AND user_id = :u",
                java.util.Map.of("p", postId, "u", student.id()))).isEqualTo(1);
        assertThat(kit.likeRows(postId)).isEqualTo(1);
    }

    @Test
    void likeCountsAndLikedByMeShowInTheFeedAndInAUsersPosts() throws Exception {
        User author = kit.verifiedUser();
        User fan = kit.verifiedUser();
        UUID liked = kit.insertPost(author, "liked", ApiTestKit.BASE);
        kit.insertPost(author, "not liked", ApiTestKit.BASE.minusSeconds(60));
        like(fan, liked);
        like(kit.verifiedUser(), liked);

        for (String url : List.of("/api/posts", "/api/users/" + author.username() + "/posts")) {
            mvc.perform(kit.authed(get(url), fan))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].likeCount").value(2))
                    .andExpect(jsonPath("$.items[0].likedByMe").value(true))
                    .andExpect(jsonPath("$.items[1].likeCount").value(0))
                    .andExpect(jsonPath("$.items[1].likedByMe").value(false));
        }
    }

    // ---- helpers ----

    private ResultActions like(User user, UUID postId) throws Exception {
        return mvc.perform(kit.authed(put("/api/posts/" + postId + "/like"), user));
    }

    private ResultActions unlike(User user, UUID postId) throws Exception {
        return mvc.perform(kit.authed(delete("/api/posts/" + postId + "/like"), user));
    }
}
