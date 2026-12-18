package io.github.stoicmonkie.campuswari.abuse;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory token buckets, one per key.
 *
 * <p><b>How a bucket works.</b> It holds up to {@code capacity} tokens and starts full. Each request
 * takes one token; with none left the request is refused. Tokens come back at a steady
 * {@code capacity / period}, so a client can burst up to {@code capacity} and then sustain
 * {@code capacity} requests per {@code period}. Time comes from the injected {@link Clock}, so
 * tests can move it.
 *
 * <p><b>Limits of this design (on purpose, for a single instance).</b> State lives in this JVM:
 * it resets on restart and is not shared between instances. Two app instances would each allow the
 * full rate. If the app is ever scaled out, this class is the one to replace with a shared store
 * (for example Redis); callers only see {@link #tryConsume}.
 *
 * <p><b>Memory is bounded.</b> Keys come from the network (addresses, emails), so an attacker can
 * invent endless ones. Past {@code maxKeys}, buckets that have refilled completely (nothing to
 * remember about them) are dropped first, then the least recently used. Dropping a bucket gives
 * that one key a fresh allowance: a bounded loss of strictness, in exchange for never running out
 * of memory.
 */
public final class TokenBucketLimiter {

    /**
     * @param allowed      whether the request may proceed
     * @param retryAfter   when denied, how long until a token is available (at least one second)
     * @param firstDenial  true for the first denial since this key last succeeded, so callers can log
     *                     one event per episode instead of one per refused request
     */
    public record Decision(boolean allowed, Duration retryAfter, boolean firstDenial) {
        static final Decision ALLOWED = new Decision(true, Duration.ZERO, false);
    }

    private static final class Bucket {
        final int capacity;
        final long periodMillis;
        double tokens;
        long lastMillis;
        boolean denying;

        Bucket(int capacity, long periodMillis, long nowMillis) {
            this.capacity = capacity;
            this.periodMillis = periodMillis;
            this.tokens = capacity;
            this.lastMillis = nowMillis;
        }

        /** Tokens available at {@code nowMillis}, without changing anything. */
        double projected(long nowMillis) {
            long elapsed = Math.max(0, nowMillis - lastMillis);
            return Math.min(capacity, tokens + elapsed * ((double) capacity / periodMillis));
        }
    }

    private final Clock clock;
    private final int maxKeys;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Object evictionLock = new Object();

    public TokenBucketLimiter(Clock clock, int maxKeys) {
        this.clock = clock;
        this.maxKeys = maxKeys;
    }

    /** Takes one token from {@code key}'s bucket if there is one. */
    public Decision tryConsume(String key, int capacity, Duration period) {
        long now = clock.millis();
        long periodMillis = Math.max(1, period.toMillis());

        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(capacity, periodMillis, now));
        Decision decision;
        synchronized (bucket) {
            bucket.tokens = bucket.projected(now);
            bucket.lastMillis = now;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                bucket.denying = false;
                decision = Decision.ALLOWED;
            } else {
                boolean first = !bucket.denying;
                bucket.denying = true;
                double perMilli = (double) bucket.capacity / bucket.periodMillis;
                long waitMillis = (long) Math.ceil((1.0 - bucket.tokens) / perMilli);
                long seconds = Math.max(1, (waitMillis + 999) / 1000);
                decision = new Decision(false, Duration.ofSeconds(seconds), first);
            }
        }

        if (buckets.size() > maxKeys) {
            evict(now);
        }
        return decision;
    }

    /** Number of keys currently remembered (for tests and monitoring). */
    public int size() {
        return buckets.size();
    }

    private void evict(long now) {
        synchronized (evictionLock) {
            if (buckets.size() <= maxKeys) {
                return;   // another thread already made room
            }
            // 1. Forget keys that have fully recovered: they behave exactly like a new key.
            buckets.entrySet().removeIf(entry -> {
                Bucket b = entry.getValue();
                synchronized (b) {
                    return b.projected(now) >= b.capacity;
                }
            });
            // 2. Still too many: drop the least recently used down to 90%, so this scan is not
            //    repeated on every single insert during an attack.
            int target = (int) (maxKeys * 0.9);
            if (buckets.size() > target) {
                List<Map.Entry<String, Long>> byAge = new ArrayList<>();
                buckets.forEach((key, b) -> {
                    synchronized (b) {
                        byAge.add(Map.entry(key, b.lastMillis));
                    }
                });
                byAge.sort(Comparator.comparingLong(Map.Entry::getValue));
                int toRemove = buckets.size() - target;
                for (int i = 0; i < toRemove && i < byAge.size(); i++) {
                    buckets.remove(byAge.get(i).getKey());
                }
            }
        }
    }
}
