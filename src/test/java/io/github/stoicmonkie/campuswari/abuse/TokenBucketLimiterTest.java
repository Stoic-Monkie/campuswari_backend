package io.github.stoicmonkie.campuswari.abuse;

import io.github.stoicmonkie.campuswari.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class TokenBucketLimiterTest {

    private static final Duration HOUR = Duration.ofHours(1);

    private MutableClock clock;
    private TokenBucketLimiter limiter;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        limiter = new TokenBucketLimiter(clock, 1_000);
    }

    @Test
    void allowsTheBurstThenRefuses() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).as("request %d", i).isTrue();
        }
        assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isFalse();
    }

    @Test
    void retryAfterIsTheTimeUntilTheNextToken() {
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("k", 3, HOUR);
        }
        // 3 per hour = one token every 20 minutes.
        assertThat(limiter.tryConsume("k", 3, HOUR).retryAfter()).isEqualTo(Duration.ofMinutes(20));

        clock.advance(Duration.ofMinutes(5));
        assertThat(limiter.tryConsume("k", 3, HOUR).retryAfter()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void retryAfterIsNeverLessThanOneSecond() {
        limiter.tryConsume("k", 1, Duration.ofSeconds(1));
        clock.advance(Duration.ofMillis(900));
        var refused = limiter.tryConsume("k", 1, Duration.ofSeconds(1));
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfter()).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void tokensComeBackSteadilyAndNeverExceedCapacity() {
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("k", 3, HOUR);
        }
        clock.advance(Duration.ofMinutes(19));
        assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isFalse();

        clock.advance(Duration.ofHours(10));   // long idle: refills to capacity, not beyond
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isTrue();
        }
        assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isFalse();
    }

    @Test
    void keysAreIndependent() {
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("a", 3, HOUR);
        }
        assertThat(limiter.tryConsume("a", 3, HOUR).allowed()).isFalse();
        assertThat(limiter.tryConsume("b", 3, HOUR).allowed()).isTrue();
    }

    @Test
    void onlyTheFirstRefusalOfAnEpisodeIsFlagged() {
        for (int i = 0; i < 3; i++) {
            limiter.tryConsume("k", 3, HOUR);
        }
        assertThat(limiter.tryConsume("k", 3, HOUR).firstDenial()).isTrue();
        assertThat(limiter.tryConsume("k", 3, HOUR).firstDenial()).isFalse();
        assertThat(limiter.tryConsume("k", 3, HOUR).firstDenial()).isFalse();

        clock.advance(Duration.ofMinutes(20));   // a success ends the episode
        assertThat(limiter.tryConsume("k", 3, HOUR).allowed()).isTrue();
        assertThat(limiter.tryConsume("k", 3, HOUR).firstDenial()).isTrue();
    }

    @Test
    void memoryStaysBoundedWhenAttackersInventKeys() {
        TokenBucketLimiter small = new TokenBucketLimiter(clock, 100);
        for (int i = 0; i < 5_000; i++) {
            small.tryConsume("key-" + i, 2, HOUR);
            clock.advance(Duration.ofMillis(10));
        }
        assertThat(small.size()).isLessThanOrEqualTo(100);
    }

    @Test
    void fullyRecoveredKeysAreForgottenBeforeActiveOnes() {
        TokenBucketLimiter small = new TokenBucketLimiter(clock, 1_000);
        for (int i = 0; i < 1_000; i++) {
            small.tryConsume("idle-" + i, 5, Duration.ofSeconds(10));
        }
        clock.advance(Duration.ofMinutes(1));        // all of them have refilled completely
        for (int i = 0; i < 3; i++) {
            small.tryConsume("busy", 1, HOUR);        // 1 token per hour: "busy" is refused and stays tracked
        }
        small.tryConsume("one-more", 5, HOUR);        // crosses the limit and triggers cleanup
        assertThat(small.size()).isLessThan(10);
        assertThat(small.tryConsume("busy", 1, HOUR).allowed()).isFalse();   // its state survived
    }
}
