package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.moderation.dto.ReportPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.ReportResponse;
import io.github.stoicmonkie.campuswari.comment.CommentService;
import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.common.Paging;
import io.github.stoicmonkie.campuswari.common.TextChecks;
import io.github.stoicmonkie.campuswari.common.TextRules;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ConflictException;
import io.github.stoicmonkie.campuswari.exception.EmailNotVerifiedException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.post.PostService;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Reports: students file them, staff read and close them.
 *
 * <p>The staff methods ({@link #list}, {@link #resolve}) do <b>not</b> check the caller's role: they are
 * called only by {@code ModerationService}, which does ({@link StaffGuard}). Filing a report ({@link #create})
 * is the one method a student reaches directly.
 *
 * <p><b>Filing rules.</b> The reporter must be verified (like posting, so a throwaway account cannot flood the
 * queue). The target must be something the reporter can see: a post or comment that is hidden, deleted, or
 * across a block gives the same 404 it would everywhere else, so reporting cannot be used to probe for
 * content. One report per reporter per target; repeating it is not an error and returns the original.
 */
@Service
@Transactional(readOnly = true)
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);

    static final int DETAILS_MAX = 500;

    private final ReportRepository reports;
    private final UserService users;
    private final PostService posts;
    private final CommentService comments;
    private final BlockService blocks;

    public ReportService(ReportRepository reports, UserService users, PostService posts, CommentService comments,
                         BlockService blocks) {
        this.reports = reports;
        this.users = users;
        this.posts = posts;
        this.comments = comments;
        this.blocks = blocks;
    }

    /** @param isNew false when this reporter had already reported this target (the original is returned) */
    public record Filed(UUID id, String status, boolean isNew) {
    }

    @Transactional
    public Filed create(UUID reporterId, String rawTargetType, UUID targetId, String rawReason, String rawDetails) {
        User reporter = users.getActiveUser(reporterId);
        if (!reporter.isEmailVerified()) {
            throw new EmailNotVerifiedException();
        }
        ReportTarget type = parse(ReportTarget.class, rawTargetType, "targetType");
        ReportReason reason = parse(ReportReason.class, rawReason, "reason");
        String details = cleanDetails(rawDetails);

        switch (type) {
            case POST -> posts.requireLive(reporter.id(), targetId);
            case COMMENT -> comments.requireVisibleTo(reporter.id(), targetId);
            case USER -> {
                if (reporter.id().equals(targetId)) {
                    throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "You cannot report yourself.");
                }
                users.getActiveUserById(targetId);               // unknown, suspended, deleted: 404
                blocks.requireNoBlock(reporter.id(), targetId);  // blocked either way: the same 404
            }
        }

        Optional<UUID> inserted = reports.insert(reporter.id(), type.name(), targetId, reason.name(), details);
        if (inserted.isPresent()) {
            log.info("report_filed reportId={} reporterId={} targetType={} targetId={}",
                    inserted.get(), reporter.id(), type, targetId);
            return new Filed(inserted.get(), "OPEN", true);
        }
        var existing = reports.findExisting(reporter.id(), type.name(), targetId).orElseThrow();
        return new Filed(existing.id(), existing.status(), false);
    }

    // ---- staff (the caller's role was checked by ModerationService) ----

    public ReportPageResponse list(String rawStatus, String rawCursor, Integer rawLimit) {
        String status = rawStatus == null || rawStatus.isBlank() ? "OPEN" : rawStatus.strip().toUpperCase(Locale.ROOT);
        if (!List.of("OPEN", "ACTIONED", "DISMISSED").contains(status)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "status must be OPEN, ACTIONED or DISMISSED.");
        }
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = Paging.clampLimit(rawLimit);
        List<ReportResponse> rows = reports.list(status, after, limit + 1);

        boolean hasMore = rows.size() > limit;
        List<ReportResponse> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String next = null;
        if (hasMore) {
            ReportResponse last = pageRows.get(pageRows.size() - 1);
            next = new Cursor(last.createdAt(), last.id()).encode();
        }
        return new ReportPageResponse(pageRows, next);
    }

    /** Closes an OPEN report. 404 if there is no such report; 409 if it was already closed. */
    @Transactional
    public ReportResolution resolve(UUID staffId, UUID reportId, String rawResolution) {
        ReportResolution resolution = parse(ReportResolution.class, rawResolution, "resolution");
        if (!reports.resolve(reportId, resolution.name(), staffId)) {
            if (!reports.exists(reportId)) {
                throw new NotFoundException("Report not found.");
            }
            throw new ConflictException("This report has already been resolved.");
        }
        log.info("report_resolved reportId={} staffId={} resolution={}", reportId, staffId, resolution);
        return resolution;
    }

    // ---- helpers ----

    private static String cleanDetails(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = TextRules.clean("details", raw, true);
        if (TextChecks.isBlank(cleaned)) {
            return null;
        }
        if (TextChecks.length(cleaned) > DETAILS_MAX) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    "details must be at most " + DETAILS_MAX + " characters.");
        }
        return cleaned;
    }

    /** The name is never echoed back: only the field's name, so submitted text cannot be reflected. */
    private static <E extends Enum<E>> E parse(Class<E> type, String raw, String field) {
        try {
            return Enum.valueOf(type, raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, field + " is not valid.");
        }
    }
}
