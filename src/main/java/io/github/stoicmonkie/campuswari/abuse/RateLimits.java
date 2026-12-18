package io.github.stoicmonkie.campuswari.abuse;

import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.common.SecureTokens;
import io.github.stoicmonkie.campuswari.exception.TooManyRequestsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Base64;
import java.util.Map;

/**
 * The one entry point for rate limiting: the filter uses {@link #check} (per client address) and the
 * auth controller uses {@link #enforce} (per account).
 *
 * <p>Account keys are a SHA-256 of the normalised email, never the email itself, so addresses do not
 * sit in memory as map keys and a long input cannot become a long key. The key depends only on what
 * the request <i>says</i>, not on whether the account exists, so the response is the same for real and
 * invented accounts (no enumeration through the limiter).
 *
 * <p><b>Known trade-off:</b> an account limit lets someone who knows a victim's email use up the victim's
 * login allowance for a while (the same property the existing failed-login lockout has). The allowance
 * is large (10 per 15 minutes) and refills steadily, so it is a nuisance, not a lock-out; per-IP limits
 * stop a single source from sustaining it.
 */
@Component
public class RateLimits {

    private static final Logger log = LoggerFactory.getLogger(RateLimits.class);

    private final AbuseProperties props;
    private final AuditService audit;
    private final TokenBucketLimiter limiter;

    public RateLimits(AbuseProperties props, AuditService audit, Clock clock) {
        this.props = props;
        this.audit = audit;
        this.limiter = new TokenBucketLimiter(clock, props.maxTrackedKeys());
    }

    /** Takes a token for {@code key} under {@code rule}. Audits the first refusal of each episode. */
    public TokenBucketLimiter.Decision check(RateRule rule, String key, ClientInfo client) {
        if (!props.enabled()) {
            return TokenBucketLimiter.Decision.ALLOWED;
        }
        AbuseProperties.Limit limit = props.limit(rule);
        TokenBucketLimiter.Decision decision = limiter.tryConsume(rule.id() + ":" + key, limit.capacity(), limit.period());
        if (!decision.allowed() && decision.firstDenial()) {
            log.warn("rate_limited rule={} retryAfterSeconds={}", rule.id(), decision.retryAfter().toSeconds());
            audit.record(AuditEvent.RATE_LIMITED, null, client, Map.of("rule", rule.id()));
        }
        return decision;
    }

    /** Like {@link #check}, but refuses by throwing; the exception handler adds {@code Retry-After}. */
    public void enforce(RateRule rule, String key, ClientInfo client) {
        TokenBucketLimiter.Decision decision = check(rule, key, client);
        if (!decision.allowed()) {
            throw new TooManyRequestsException(decision.retryAfter());
        }
    }

    /** Key for the per-account rules. {@code scope} separates endpoints that share a rule. */
    public static String accountKey(String scope, String normalisedEmail) {
        byte[] hash = SecureTokens.hash(normalisedEmail == null ? "" : normalisedEmail);
        return scope + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }

    /** Key for the per-address rules. */
    public static String ipKey(String ip) {
        return IpAddresses.rateLimitKey(ip);
    }
}
