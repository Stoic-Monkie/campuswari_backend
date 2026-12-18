package io.github.stoicmonkie.campuswari.maintenance;

import org.springframework.scheduling.support.CronExpression;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings under {@code app.maintenance}: the nightly cleanup job.
 *
 * <ul>
 *   <li>{@code enabled}: run the job on a schedule (default true). The tests switch it off; the job can still
 *       be run directly.</li>
 *   <li>{@code cron}: when, in Spring's six-field format and the server's time zone (default 03:17 every day).</li>
 *   <li>{@code expiredTokenGrace}: refresh and one-time tokens are deleted this long after they expired or were
 *       used (default 1 day).</li>
 *   <li>{@code auditRetention}: audit rows older than this are deleted (default 180 days).</li>
 *   <li>{@code rateLimitAuditRetention}: the noisy {@code RATE_LIMITED} rows are deleted sooner (default 30 days).</li>
 *   <li>{@code unverifiedAccountMaxAge}: a student account whose email was never verified is deleted after this
 *       (default 7 days; must be at least 2 days, longer than the verification link lives).</li>
 *   <li>{@code uploadGrace}: upload slots and files are removed this long after they became useless (default 1 day).</li>
 *   <li>{@code batchSize}: rows handled per database statement (default 1000), so no single statement runs long.</li>
 * </ul>
 */
@ConfigurationProperties("app.maintenance")
public record MaintenanceProperties(Boolean enabled, String cron, Duration expiredTokenGrace, Duration auditRetention,
                                    Duration rateLimitAuditRetention, Duration unverifiedAccountMaxAge,
                                    Duration uploadGrace, Integer batchSize) {

    public static final String DEFAULT_CRON = "0 17 3 * * *";

    public MaintenanceProperties {
        enabled = enabled == null || enabled;
        cron = cron == null || cron.isBlank() ? DEFAULT_CRON : cron.strip();
        expiredTokenGrace = expiredTokenGrace == null ? Duration.ofDays(1) : expiredTokenGrace;
        auditRetention = auditRetention == null ? Duration.ofDays(180) : auditRetention;
        rateLimitAuditRetention = rateLimitAuditRetention == null ? Duration.ofDays(30) : rateLimitAuditRetention;
        unverifiedAccountMaxAge = unverifiedAccountMaxAge == null ? Duration.ofDays(7) : unverifiedAccountMaxAge;
        uploadGrace = uploadGrace == null ? Duration.ofDays(1) : uploadGrace;
        batchSize = batchSize == null ? 1000 : batchSize;

        if (!CronExpression.isValidExpression(cron)) {
            throw new IllegalArgumentException("app.maintenance.cron is not a valid six-field cron expression");
        }
        if (expiredTokenGrace.isNegative() || expiredTokenGrace.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("app.maintenance.expired-token-grace must be between 0 and 30 days");
        }
        if (auditRetention.compareTo(Duration.ofDays(7)) < 0) {
            throw new IllegalArgumentException("app.maintenance.audit-retention must be at least 7 days");
        }
        if (rateLimitAuditRetention.compareTo(Duration.ofDays(1)) < 0) {
            throw new IllegalArgumentException("app.maintenance.rate-limit-audit-retention must be at least 1 day");
        }
        if (unverifiedAccountMaxAge.compareTo(Duration.ofDays(2)) < 0) {
            throw new IllegalArgumentException("app.maintenance.unverified-account-max-age must be at least 2 days");
        }
        if (uploadGrace.compareTo(Duration.ofHours(1)) < 0 || uploadGrace.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("app.maintenance.upload-grace must be between 1 hour and 30 days");
        }
        if (batchSize < 10 || batchSize > 10_000) {
            throw new IllegalArgumentException("app.maintenance.batch-size must be between 10 and 10000");
        }
    }
}
