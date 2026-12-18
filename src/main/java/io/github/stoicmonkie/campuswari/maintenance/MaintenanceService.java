package io.github.stoicmonkie.campuswari.maintenance;

import io.github.stoicmonkie.campuswari.media.UploadCleanup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * The cleanup job: expired tokens, old audit rows, accounts that never verified, abandoned uploads, and a
 * safety check on the like and comment counters.
 *
 * <ul>
 *   <li><b>Steps are independent.</b> If one fails, the rest still run and the failure is listed in the report
 *       (and logged without any row contents).</li>
 *   <li><b>Never overlaps itself</b> in this process: a second call while one is running returns at once.
 *       (The app runs as a single instance; see the Patch 11a log for what changes with several.)</li>
 *   <li><b>Short statements.</b> Deletes run in batches, each its own transaction, with a ceiling on batches
 *       per step so one run cannot go on forever.</li>
 *   <li><b>Only ids and counts are logged.</b></li>
 * </ul>
 */
@Service
public class MaintenanceService {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceService.class);
    private static final int MAX_BATCHES_PER_STEP = 200;

    /** What one run did. A negative-free summary: a failed step shows up in {@code failedSteps}, with 0 here. */
    public record Report(boolean skipped, long refreshTokens, long oneTimeTokens, long auditRows, long rateLimitAuditRows,
                         long unverifiedAccounts, long pendingUploads, long rejectedUploads, long unusedUploads,
                         long orphanedUploads, long counterDrift, List<String> failedSteps) {

        static Report skippedRun() {
            return new Report(true, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of());
        }

        public boolean ok() {
            return failedSteps.isEmpty();
        }
    }

    private final MaintenanceRepository repo;
    private final MaintenanceProperties props;
    private final UploadCleanup uploadCleanup;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean(false);

    MaintenanceService(MaintenanceRepository repo, MaintenanceProperties props, UploadCleanup uploadCleanup,
                       TransactionTemplate tx, Clock clock) {
        this.repo = repo;
        this.props = props;
        this.uploadCleanup = uploadCleanup;
        this.tx = tx;
        this.clock = clock;
    }

    public Report run() {
        if (!running.compareAndSet(false, true)) {
            log.warn("maintenance_skipped reason=already_running");
            return Report.skippedRun();
        }
        try {
            Instant now = clock.instant();
            int batch = props.batchSize();
            List<String> failed = new ArrayList<>();

            long refresh = step("refresh_tokens", failed,
                    () -> loop(batch, () -> repo.deleteExpiredRefreshTokens(now.minus(props.expiredTokenGrace()), batch)));
            long oneTime = step("one_time_tokens", failed,
                    () -> loop(batch, () -> repo.deleteSpentOneTimeTokens(now.minus(props.expiredTokenGrace()), batch)));
            long audit = step("audit_log", failed,
                    () -> loop(batch, () -> repo.deleteAuditOlderThan(now.minus(props.auditRetention()), batch)));
            long rateAudit = step("audit_log_rate_limited", failed,
                    () -> loop(batch, () -> repo.deleteRateLimitAuditOlderThan(now.minus(props.rateLimitAuditRetention()), batch)));
            long unverified = step("unverified_accounts", failed,
                    () -> loop(batch, () -> repo.deleteStaleUnverifiedUsers(now.minus(props.unverifiedAccountMaxAge()), batch)));

            UploadCleanup.Result uploads = stepValue("uploads", failed,
                    () -> uploadCleanup.run(props.uploadGrace(), batch), new UploadCleanup.Result(0, 0, 0, 0));

            long drift = step("counters", failed, () -> reconcileCounters(batch));

            Report report = new Report(false, refresh, oneTime, audit, rateAudit, unverified, uploads.pending(),
                    uploads.rejected(), uploads.unused(), uploads.orphaned(), drift, List.copyOf(failed));
            log.info("maintenance_done refreshTokens={} oneTimeTokens={} auditRows={} rateLimitAuditRows={} "
                            + "unverifiedAccounts={} pendingUploads={} rejectedUploads={} unusedUploads={} orphanedUploads={} "
                            + "counterDrift={} failedSteps={}",
                    refresh, oneTime, audit, rateAudit, unverified, uploads.pending(), uploads.rejected(), uploads.unused(),
                    uploads.orphaned(), drift, failed);
            return report;
        } finally {
            running.set(false);
        }
    }

    // ---- helpers ----

    /** Repeats a batch delete until a batch comes back short (or the per-step ceiling is reached). */
    private static long loop(int batch, IntSupplier deleteBatch) {
        long total = 0;
        for (int i = 0; i < MAX_BATCHES_PER_STEP; i++) {
            int n = deleteBatch.getAsInt();
            total += n;
            if (n < batch) {
                break;
            }
        }
        return total;
    }

    /**
     * Fixes counters that disagree with the rows they count. Any hit means some code path changed a row without
     * changing the counter, which is a bug worth knowing about, so each one is logged (post id only) as a warning.
     */
    private long reconcileCounters(int batch) {
        long fixed = 0;
        List<UUID> drifted = repo.findPostsWithDriftedCounters(batch);
        for (UUID id : drifted) {
            Boolean changed = tx.execute(status -> repo.reconcilePost(id));
            if (Boolean.TRUE.equals(changed)) {
                fixed++;
                log.warn("counter_drift_fixed postId={}", id);
            }
        }
        return fixed;
    }

    private long step(String name, List<String> failed, java.util.function.LongSupplier body) {
        try {
            return body.getAsLong();
        } catch (RuntimeException e) {
            failed.add(name);
            log.error("maintenance_step_failed step={} error={}", name, e.getClass().getSimpleName());
            log.debug("maintenance_step_failure_detail step={}", name, e);
            return 0;
        }
    }

    private <T> T stepValue(String name, List<String> failed, Supplier<T> body, T onFailure) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            failed.add(name);
            log.error("maintenance_step_failed step={} error={}", name, e.getClass().getSimpleName());
            log.debug("maintenance_step_failure_detail step={}", name, e);
            return onFailure;
        }
    }
}
