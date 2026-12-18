package io.github.stoicmonkie.campuswari.maintenance;

import io.github.stoicmonkie.campuswari.config.AppProperties;
import io.github.stoicmonkie.campuswari.support.ApiTestKit;
import io.github.stoicmonkie.campuswari.support.IntegrationTest;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The cleanup job against the real test database. Rows are written directly with chosen ages, relative to the
 * application's own clock. Assertions look at the specific rows each test created, never at table totals.
 */
@IntegrationTest
class MaintenanceIntegrationTest {

    @Autowired
    private MaintenanceService maintenance;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private UserRepository users;
    @Autowired
    private JwtEncoder encoder;
    @Autowired
    private AppProperties props;
    @Autowired
    private Clock clock;
    @Autowired
    private ApplicationContext context;

    private ApiTestKit kit;
    private Instant now;

    @BeforeEach
    void setUp() {
        kit = new ApiTestKit(jdbc, users, encoder, props);
        now = clock.instant();
    }

    private static OffsetDateTime ts(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private Instant ago(Duration d) {
        return now.minus(d);
    }

    private boolean exists(String table, UUID id) {
        return kit.count("SELECT count(*) FROM " + table + " WHERE id = :id", Map.of("id", id)) == 1;
    }

    // ---- the schedule ----

    @Test
    void theSchedulerIsNotCreatedWhenMaintenanceIsDisabled() {
        assertThat(context.getBeanNamesForType(MaintenanceScheduler.class)).isEmpty();
        assertThat(context.getBeanNamesForType(MaintenanceService.class)).hasSize(1);
    }

    // ---- tokens ----

    private UUID refreshToken(User user, Instant expiresAt) {
        return jdbc.sql("INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at, created_at) "
                        + "VALUES (:u, gen_random_uuid(), decode(md5(random()::text) || md5(random()::text), 'hex'), :e, :c) RETURNING id")
                .param("u", user.id()).param("e", ts(expiresAt)).param("c", ts(expiresAt.minus(Duration.ofDays(14))))
                .query(UUID.class).single();
    }

    private UUID oneTimeToken(User user, Instant expiresAt, Instant consumedAt) {
        return jdbc.sql("INSERT INTO one_time_tokens (user_id, purpose, token_hash, expires_at, consumed_at) "
                        + "VALUES (:u, 'EMAIL_VERIFY', decode(md5(random()::text) || md5(random()::text), 'hex'), :e, :c) RETURNING id")
                .param("u", user.id()).param("e", ts(expiresAt)).param("c", consumedAt == null ? null : ts(consumedAt))
                .query(UUID.class).single();
    }

    @Test
    void expiredRefreshTokensAreRemovedAndLiveOnesKept() {
        User user = kit.verifiedUser();
        UUID longExpired = refreshToken(user, ago(Duration.ofDays(3)));
        UUID justExpired = refreshToken(user, ago(Duration.ofHours(2)));     // inside the one-day grace
        UUID live = refreshToken(user, now.plus(Duration.ofDays(10)));

        MaintenanceService.Report report = maintenance.run();

        assertThat(exists("refresh_tokens", longExpired)).isFalse();
        assertThat(exists("refresh_tokens", justExpired)).isTrue();
        assertThat(exists("refresh_tokens", live)).isTrue();
        assertThat(report.refreshTokens()).isGreaterThanOrEqualTo(1);
        assertThat(report.ok()).isTrue();
    }

    @Test
    void spentOneTimeTokensAreRemovedAndPendingOnesKept() {
        User user = kit.unverifiedUser();
        UUID expired = oneTimeToken(user, ago(Duration.ofDays(3)), null);
        UUID consumedLongAgo = oneTimeToken(user, now.plus(Duration.ofHours(5)), ago(Duration.ofDays(3)));
        UUID consumedJustNow = oneTimeToken(user, now.plus(Duration.ofHours(5)), ago(Duration.ofMinutes(5)));
        UUID waiting = oneTimeToken(user, now.plus(Duration.ofHours(5)), null);

        maintenance.run();

        assertThat(exists("one_time_tokens", expired)).isFalse();
        assertThat(exists("one_time_tokens", consumedLongAgo)).isFalse();
        assertThat(exists("one_time_tokens", consumedJustNow)).isTrue();
        assertThat(exists("one_time_tokens", waiting)).isTrue();
    }

    // ---- audit log ----

    private long audit(String event, Instant createdAt) {
        return jdbc.sql("INSERT INTO audit_log (event, created_at) VALUES (:e, :c) RETURNING id")
                .param("e", event).param("c", ts(createdAt)).query(Long.class).single();
    }

    private boolean auditExists(long id) {
        return kit.count("SELECT count(*) FROM audit_log WHERE id = :id", Map.of("id", id)) == 1;
    }

    @Test
    void oldAuditRowsAreRemovedAndRateLimitNoiseGoesSooner() {
        long ancient = audit("LOGIN_FAILURE", ago(Duration.ofDays(400)));
        long recent = audit("LOGIN_FAILURE", ago(Duration.ofDays(10)));
        long oldNoise = audit("RATE_LIMITED", ago(Duration.ofDays(45)));
        long freshNoise = audit("RATE_LIMITED", ago(Duration.ofDays(2)));
        long moderate = audit("USER_SUSPENDED", ago(Duration.ofDays(100)));      // under the 180-day retention

        maintenance.run();

        assertThat(auditExists(ancient)).isFalse();
        assertThat(auditExists(recent)).isTrue();
        assertThat(auditExists(oldNoise)).isFalse();
        assertThat(auditExists(freshNoise)).isTrue();
        assertThat(auditExists(moderate)).isTrue();
    }

    // ---- accounts that never verified ----

    private void ageUser(User user, Duration age) {
        jdbc.sql("UPDATE users SET created_at = :t WHERE id = :id").param("t", ts(ago(age))).param("id", user.id()).update();
    }

    @Test
    void staleUnverifiedStudentAccountsAreRemovedWithTheirData() {
        User stale = kit.unverifiedUser();
        ageUser(stale, Duration.ofDays(30));
        UUID refresh = refreshToken(stale, now.plus(Duration.ofDays(5)));
        UUID otp = oneTimeToken(stale, now.plus(Duration.ofHours(1)), null);
        long auditRow = audit("LOGIN_BLOCKED", ago(Duration.ofDays(1)));
        jdbc.sql("UPDATE audit_log SET user_id = :u WHERE id = :id").param("u", stale.id()).param("id", auditRow).update();

        maintenance.run();

        assertThat(exists("users", stale.id())).isFalse();
        assertThat(exists("refresh_tokens", refresh)).isFalse();
        assertThat(exists("one_time_tokens", otp)).isFalse();
        assertThat(auditExists(auditRow)).isTrue();            // the audit row stays, without the user id
        assertThat(kit.count("SELECT count(*) FROM audit_log WHERE id = :id AND user_id IS NULL", Map.of("id", auditRow))).isEqualTo(1);
    }

    @Test
    void recentUnverifiedVerifiedAndStaffAccountsAreKept() {
        User recent = kit.unverifiedUser();
        ageUser(recent, Duration.ofDays(2));
        User verified = kit.verifiedUser();
        ageUser(verified, Duration.ofDays(400));
        User staff = kit.unverifiedUser();
        kit.setRole(staff, "MODERATOR");
        ageUser(staff, Duration.ofDays(400));

        maintenance.run();

        assertThat(exists("users", recent.id())).isTrue();
        assertThat(exists("users", verified.id())).isTrue();
        assertThat(exists("users", staff.id())).isTrue();
    }

    // ---- counters ----

    @Test
    void driftedLikeAndCommentCountersAreCorrected() {
        User author = kit.verifiedUser();
        User fan = kit.verifiedUser();
        UUID post = kit.insertPost(author, "hello", ApiTestKit.BASE);
        jdbc.sql("INSERT INTO post_likes (post_id, user_id) VALUES (:p, :u)").param("p", post).param("u", fan.id()).update();   // row without counter
        kit.insertComment(post, fan, "one", ApiTestKit.BASE.plusSeconds(1));
        UUID hidden = kit.insertComment(post, fan, "two", ApiTestKit.BASE.plusSeconds(2));
        kit.hideComment(hidden);                                                                                                // counter already right
        jdbc.sql("UPDATE posts SET comment_count = 9 WHERE id = :id").param("id", post).update();                              // counter too high

        MaintenanceService.Report report = maintenance.run();

        assertThat(kit.likeCount(post)).isEqualTo(1);
        assertThat(kit.commentCount(post)).isEqualTo(1);
        assertThat(report.counterDrift()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void correctCountersAreLeftAlone() {
        User author = kit.verifiedUser();
        User fan = kit.verifiedUser();
        UUID post = kit.insertPost(author, "fine", ApiTestKit.BASE);
        jdbc.sql("INSERT INTO post_likes (post_id, user_id) VALUES (:p, :u)").param("p", post).param("u", fan.id()).update();
        jdbc.sql("UPDATE posts SET like_count = 1 WHERE id = :id").param("id", post).update();
        kit.insertComment(post, fan, "c", ApiTestKit.BASE.plusSeconds(1));

        maintenance.run();

        assertThat(kit.likeCount(post)).isEqualTo(1);
        assertThat(kit.commentCount(post)).isEqualTo(1);
        assertThat(kit.visibleCommentRows(post)).isEqualTo(1);
    }

    @Test
    void deletedPostsAreNotTouched() {
        User author = kit.verifiedUser();
        UUID post = kit.insertPost(author, "gone", ApiTestKit.BASE);
        kit.setPostStatus(post, "DELETED");
        jdbc.sql("UPDATE posts SET like_count = 5 WHERE id = :id").param("id", post).update();

        maintenance.run();

        assertThat(kit.likeCount(post)).isEqualTo(5);
    }

    // ---- the run itself ----

    @Test
    void runningTwiceDoesNothingTheSecondTime() {
        User user = kit.verifiedUser();
        refreshToken(user, ago(Duration.ofDays(3)));
        long ancient = audit("LOGIN_FAILURE", ago(Duration.ofDays(400)));

        maintenance.run();
        MaintenanceService.Report second = maintenance.run();

        assertThat(auditExists(ancient)).isFalse();
        assertThat(second.skipped()).isFalse();
        assertThat(second.ok()).isTrue();
        assertThat(second.refreshTokens()).isZero();
        assertThat(second.auditRows()).isZero();
    }
}
