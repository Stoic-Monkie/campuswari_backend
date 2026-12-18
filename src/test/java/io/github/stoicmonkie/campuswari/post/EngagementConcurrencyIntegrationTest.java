package io.github.stoicmonkie.campuswari.post;

import io.github.stoicmonkie.campuswari.comment.CommentService;
import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.CommittingIntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.github.stoicmonkie.campuswari.support.ApiTestKit.BASE;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Patch 8's counters under real races. Unlike the other integration tests these <b>commit</b> (see
 * {@link CommittingIntegrationTest}), because each thread has its own connection and transaction and
 * can only compete for rows the others can see. They call the services directly: the controllers add
 * nothing to the race, and this way no request has to be faked from many threads.
 *
 * <p>The invariants, which must hold however the threads interleave:
 * <ul>
 *   <li>{@code posts.like_count} = number of rows in {@code post_likes} for the post</li>
 *   <li>{@code posts.comment_count} = number of {@code VISIBLE} comments on the post</li>
 * </ul>
 *
 * <p>Eight threads at most, so they all fit in the connection pool (10) at once.
 */
@CommittingIntegrationTest
class EngagementConcurrencyIntegrationTest {

    private static final int THREADS = 8;

    @Autowired
    private LikeService likes;
    @Autowired
    private CommentService comments;
    @Autowired
    private PostService posts;
    @Autowired
    private UserRepository users;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private AppProperties props;
    @Autowired
    private JdbcClient jdbc;

    private ApiTestKit kit;
    private User author;
    private UUID postId;

    @BeforeEach
    void setUp() {
        kit = new ApiTestKit(jdbc, users, encoder, props);
        author = kit.verifiedUser();
        postId = kit.insertPost(author, "a popular post", BASE);
    }

    /** These tests really commit, so remove everything they created (users take their posts, comments and likes with them). */
    @AfterEach
    void cleanUp() {
        kit.deleteCreatedUsers();
    }

    // =====================================================================================
    // Likes
    // =====================================================================================

    @Test
    void manyUsersLikingAtOnce_theCountIsExact() throws Exception {
        List<User> fans = verifiedUsers(THREADS);

        List<Throwable> failures = runTogether(fans.stream().map(fan -> (Runnable) () -> likes.like(fan.id(), postId)).toList());

        assertThat(failures).containsOnlyNulls();
        assertThat(kit.likeRows(postId)).isEqualTo(THREADS);
        assertThat(kit.likeCount(postId)).isEqualTo(THREADS);
    }

    @Test
    void oneUserLikingManyTimesAtOnce_countsOnce() throws Exception {
        User fan = kit.verifiedUser();

        List<Throwable> failures = runTogether(repeat(THREADS, () -> likes.like(fan.id(), postId)));

        assertThat(failures).containsOnlyNulls();   // a duplicate is not an error, just nothing new
        assertThat(kit.likeRows(postId)).isEqualTo(1);
        assertThat(kit.likeCount(postId)).isEqualTo(1);
    }

    @Test
    void likingAndUnlikingAtOnce_theCounterAlwaysMatchesTheRows() throws Exception {
        User fan = kit.verifiedUser();
        List<Runnable> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(i % 2 == 0 ? () -> likes.like(fan.id(), postId) : () -> likes.unlike(fan.id(), postId));
        }

        List<Throwable> failures = runTogether(tasks);

        assertThat(failures).containsOnlyNulls();
        assertThat(kit.likeCount(postId)).isEqualTo(kit.likeRows(postId));
        assertThat(kit.likeCount(postId)).isBetween(0, 1);
    }

    // =====================================================================================
    // Comments
    // =====================================================================================

    @Test
    void manyCommentsAtOnce_theCountIsExact() throws Exception {
        List<User> writers = verifiedUsers(THREADS);

        List<Throwable> failures = runTogether(writers.stream()
                .map(w -> (Runnable) () -> comments.create(w.id(), postId, "hello from " + w.username())).toList());

        assertThat(failures).containsOnlyNulls();
        assertThat(kit.visibleCommentRows(postId)).isEqualTo(THREADS);
        assertThat(kit.commentCount(postId)).isEqualTo(THREADS);
    }

    @Test
    void deletingTheSameCommentAtOnce_takesOffTheCounterOnce() throws Exception {
        User writer = kit.verifiedUser();
        UUID goes = comments.create(writer.id(), postId, "goes").id();
        comments.create(writer.id(), postId, "stays");
        assertThat(kit.commentCount(postId)).isEqualTo(2);

        List<Throwable> outcomes = runTogether(repeat(THREADS, () -> comments.delete(writer.id(), goes)));

        // Exactly one delete wins; every other one finds it already gone.
        assertThat(outcomes.stream().filter(t -> t == null).count()).isEqualTo(1);
        assertThat(outcomes.stream().filter(t -> t != null).toList()).allSatisfy(t -> assertThat(t).isInstanceOf(NotFoundException.class));
        assertThat(kit.commentCount(postId)).isEqualTo(1);
        assertThat(kit.visibleCommentRows(postId)).isEqualTo(1);
    }

    @Test
    void commentingWhileThePostIsBeingDeleted_neverLeavesACountWithoutAComment() throws Exception {
        List<User> writers = verifiedUsers(THREADS - 1);
        List<Runnable> tasks = new ArrayList<>();
        tasks.add(() -> posts.delete(author.id(), postId));
        writers.forEach(w -> tasks.add(() -> comments.create(w.id(), postId, "racing the delete")));

        List<Throwable> outcomes = runTogether(tasks);

        // A comment either made it in (and was counted) or was refused with 404 (and left nothing behind).
        assertThat(outcomes.stream().filter(t -> t != null).toList())
                .allSatisfy(t -> assertThat(t).isInstanceOf(NotFoundException.class));
        assertThat(kit.postStatus(postId)).isEqualTo("DELETED");
        assertThat(kit.commentCount(postId)).isEqualTo(kit.visibleCommentRows(postId));
    }

    // =====================================================================================
    // helpers
    // =====================================================================================

    private List<User> verifiedUsers(int n) {
        List<User> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            list.add(kit.verifiedUser());
        }
        return list;
    }

    private static List<Runnable> repeat(int times, Runnable task) {
        List<Runnable> list = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            list.add(task);
        }
        return list;
    }

    /**
     * Starts every task on its own thread, holds them all at a gate, opens the gate once they are all
     * ready, and returns what each one threw (null for a task that finished normally).
     */
    private static List<Throwable> runTogether(List<Runnable> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch ready = new CountDownLatch(tasks.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Throwable>> futures = new ArrayList<>();
            for (Runnable task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        task.run();
                        return null;
                    } catch (Throwable t) {
                        return t;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).as("all threads started").isTrue();
            go.countDown();
            List<Throwable> outcomes = new ArrayList<>();
            for (Future<Throwable> future : futures) {
                outcomes.add(future.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }
}
