package io.github.stoicmonkie.campuswari.media;

import io.github.stoicmonkie.campuswari.media.ObjectStorage.Area;
import io.github.stoicmonkie.campuswari.media.UploadRepository.Removed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.IntFunction;

/**
 * Removes uploads nobody can use any more, together with their files.
 *
 * <p>The four kinds, each only after {@code grace} has passed:
 * <ol>
 *   <li><b>Pending</b>: the slot expired and the client never finished. The raw file (if any) is deleted.</li>
 *   <li><b>Rejected</b>: the file failed checks. The raw file is normally gone already; this makes sure.</li>
 *   <li><b>Unused</b>: finished and cleaned but never attached to a post or profile. The public copy is deleted.</li>
 *   <li><b>Orphaned</b>: attached once, but the post was deleted or the avatar replaced. The public copy is deleted.</li>
 * </ol>
 *
 * <p><b>Row first, file second.</b> The row is deleted in one statement that also checks its state, then the files
 * are removed. A claim racing with the cleanup either wins (the row is no longer in the state the cleanup wants, so
 * it is left alone) or finds the row gone and fails cleanly; a still-used image can never lose its file. If a file
 * delete then fails, the file is leaked (logged, counted), never the other way round.
 *
 * <p>"Used" is decided from the image keys found in {@code posts.image_url} and {@code users.avatar_url}, not from
 * the full URL, so changing the public base URL later cannot make live images look unused. A hidden post still uses
 * its image; only a deleted post releases it.
 */
@Service
public class UploadCleanup {

    private static final Logger log = LoggerFactory.getLogger(UploadCleanup.class);
    private static final int MAX_BATCHES = 200;

    public record Result(long pending, long rejected, long unused, long orphaned) {
    }

    private final UploadRepository uploads;
    private final ObjectStorage storage;
    private final Clock clock;

    UploadCleanup(UploadRepository uploads, ObjectStorage storage, Clock clock) {
        this.uploads = uploads;
        this.storage = storage;
        this.clock = clock;
    }

    public Result run(Duration grace, int batch) {
        Instant cutoff = clock.instant().minus(grace);
        long pending = drain(batch, limit -> uploads.deleteStalePending(cutoff, limit));
        long rejected = drain(batch, limit -> uploads.deleteOldRejected(cutoff, limit));
        long unused = drain(batch, limit -> uploads.deleteUnusedReady(cutoff, limit));
        long orphaned = drain(batch, limit -> uploads.deleteOrphanedAttached(cutoff, limit));
        return new Result(pending, rejected, unused, orphaned);
    }

    private long drain(int batch, IntFunction<List<Removed>> deleteBatch) {
        long total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            List<Removed> removed = deleteBatch.apply(batch);
            for (Removed r : removed) {
                removeFile(Area.INCOMING, r.incomingKey());
                removeFile(Area.PUBLIC, r.publicKey());
            }
            total += removed.size();
            if (removed.size() < batch) {
                break;
            }
        }
        return total;
    }

    private void removeFile(Area area, String key) {
        if (key == null) {
            return;
        }
        try {
            storage.delete(area, key);
        } catch (RuntimeException e) {
            // The row is already gone, so this file will not be retried by this job. The incoming bucket's
            // lifecycle rule is the backstop for raw files.
            log.warn("upload_file_delete_failed area={} error={}", area, e.getClass().getSimpleName());
        }
    }
}
