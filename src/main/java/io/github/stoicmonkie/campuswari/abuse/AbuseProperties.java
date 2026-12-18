package io.github.stoicmonkie.campuswari.abuse;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Settings under {@code app.abuse}. Every field has a safe default, so existing configs keep working.
 *
 * <ul>
 *   <li>{@code enabled}: rate limiting on or off (default on). Auditing is not affected. Tests turn
 *       it off so many requests from one address do not trip the limits.</li>
 *   <li>{@code trustedProxies}: addresses or CIDR ranges of <b>your own</b> reverse proxies. Only a
 *       request whose TCP peer is in this list may say who the real client is via
 *       {@code X-Forwarded-For}. Empty (default) means the header is never trusted, which is the
 *       only safe value when nothing sits in front of the app: otherwise anyone could send
 *       {@code X-Forwarded-For: 1.2.3.4} and choose their own rate-limit identity.</li>
 *   <li>{@code limits}: per-rule overrides, keyed by {@link RateRule#id()}.</li>
 *   <li>{@code maxTrackedKeys}: upper bound on rate-limit buckets held in memory.</li>
 * </ul>
 */
@ConfigurationProperties("app.abuse")
public record AbuseProperties(Boolean enabled, List<String> trustedProxies, Map<String, Limit> limits,
                              Integer maxTrackedKeys) {

    /** {@code capacity} requests allowed per {@code period}; the bucket starts full. */
    public record Limit(Integer capacity, Duration period) {

        public Limit {
            if (capacity == null || capacity < 1 || capacity > 100_000) {
                throw new IllegalArgumentException("rate limit capacity must be between 1 and 100000");
            }
            if (period == null || period.compareTo(Duration.ofSeconds(1)) < 0 || period.compareTo(Duration.ofDays(7)) > 0) {
                throw new IllegalArgumentException("rate limit period must be between 1s and 7d");
            }
        }
    }

    public AbuseProperties {
        enabled = enabled == null || enabled;

        trustedProxies = trustedProxies == null ? List.of()
                : trustedProxies.stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
        trustedProxies.forEach(IpAddresses::parseCidr);   // fail at startup on a typo, not at the first request

        limits = limits == null ? Map.of() : Map.copyOf(limits);
        Set<String> known = Arrays.stream(RateRule.values()).map(RateRule::id).collect(Collectors.toSet());
        for (String key : limits.keySet()) {
            if (!known.contains(key)) {
                throw new IllegalArgumentException("unknown rate limit 'app.abuse.limits." + key
                        + "'; known: " + known.stream().sorted().toList());
            }
        }

        maxTrackedKeys = maxTrackedKeys == null ? 100_000 : maxTrackedKeys;
        if (maxTrackedKeys < 1_000) {
            throw new IllegalArgumentException("app.abuse.max-tracked-keys must be at least 1000");
        }
    }

    /** The configured limit for a rule, or its default. */
    public Limit limit(RateRule rule) {
        return limits.getOrDefault(rule.id(), rule.defaultLimit());
    }
}
