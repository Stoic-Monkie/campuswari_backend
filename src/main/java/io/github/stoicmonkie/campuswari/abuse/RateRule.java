package io.github.stoicmonkie.campuswari.abuse;

import java.time.Duration;

/**
 * Every rate limit the app applies, with its default. A limit is "capacity" requests per "period":
 * the bucket starts full (that is the allowed burst) and refills evenly over the period.
 *
 * <p>Three kinds, because they stop different attacks:
 * <ul>
 *   <li><b>{@code *_IP}</b>: one client address hammering many accounts (credential stuffing,
 *       mass registration, inbox flooding). Defaults are generous on purpose: on a campus network
 *       hundreds of students can share one public address.</li>
 *   <li><b>{@code *_USER}</b>: one signed-in account doing too much (keyed by user id).</li>
 *   <li><b>{@code *_ACCOUNT}</b>: many addresses hammering one account (a botnet guessing one
 *       password). Keyed by the email the request <i>names</i>, whether or not it exists, so the
 *       answer is identical for real and made-up accounts.</li>
 * </ul>
 *
 * <p>Override any of them in YAML with the kebab-case {@link #id()}:
 * {@code app.abuse.limits.login-ip.capacity: 100} and {@code app.abuse.limits.login-ip.period: 10m}.
 */
public enum RateRule {
    LOGIN_IP("login-ip", 60, Duration.ofMinutes(10)),
    LOGIN_ACCOUNT("login-account", 10, Duration.ofMinutes(15)),
    REGISTER_IP("register-ip", 20, Duration.ofHours(1)),
    REGISTER_ACCOUNT("register-account", 3, Duration.ofHours(1)),
    /** resend-verification and forgot-password: both send mail. */
    EMAIL_IP("email-ip", 20, Duration.ofHours(1)),
    EMAIL_ACCOUNT("email-account", 3, Duration.ofHours(1)),
    /** verify-email and reset-password: guessing tokens is hopeless (256 bits) but costs us work. */
    TOKEN_IP("token-ip", 30, Duration.ofMinutes(15)),
    REFRESH_IP("refresh-ip", 120, Duration.ofMinutes(10)),
    /** Creating posts, per signed-in account. Generous for people, tight for spam bots. */
    POST_CREATE_USER("post-create-user", 10, Duration.ofMinutes(10)),
    /** Creating comments, per signed-in account. */
    COMMENT_CREATE_USER("comment-create-user", 20, Duration.ofMinutes(10)),
    /** Liking and unliking share one bucket, per signed-in account (a script toggling a like is also spam). */
    LIKE_USER("like-user", 120, Duration.ofMinutes(10)),
    /** Blocking and unblocking share one bucket, per signed-in account. */
    BLOCK_USER("block-user", 60, Duration.ofMinutes(10)),
    /** Filing reports, per signed-in account. */
    REPORT_USER("report-user", 20, Duration.ofHours(1)),
    /** Asking for an upload slot and finishing an upload (the server downloads and re-encodes), per account. */
    UPLOAD_USER("upload-user", 30, Duration.ofHours(1)),
    /** logout and logout-all, and any other POST under /api/auth. */
    AUTH_OTHER_IP("auth-other-ip", 60, Duration.ofMinutes(10));

    private final String id;
    private final AbuseProperties.Limit defaultLimit;

    RateRule(String id, int capacity, Duration period) {
        this.id = id;
        this.defaultLimit = new AbuseProperties.Limit(capacity, period);
    }

    public String id() {
        return id;
    }

    public AbuseProperties.Limit defaultLimit() {
        return defaultLimit;
    }
}
