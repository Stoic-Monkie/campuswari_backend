package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.moderation.dto.ReportPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffCommentPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffPostPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.StaffUserPageResponse;
import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.auth.RefreshTokenRepository;
import io.github.stoicmonkie.campuswari.comment.CommentService;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.post.PostService;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

/**
 * Everything staff can do. The front door for the admin endpoints.
 *
 * <ul>
 *   <li><b>Moderators and admins:</b> read and resolve reports, hide and unhide posts and comments, list hidden
 *       posts and comments.</li>
 *   <li><b>Admins only:</b> suspend and reinstate accounts, list accounts by status.</li>
 * </ul>
 *
 * <p>Every method starts by checking the caller's role in the database ({@link StaffGuard}), then calls the
 * feature that owns the data (posts, comments, users): feature packages go through each other's services.
 *
 * <p><b>This class is deliberately not {@code @Transactional}.</b> Each step it calls is its own transaction,
 * and the audit row is written <i>after</i> that transaction has committed, so a failed audit write can
 * never undo a moderation action (and a moderation action that failed is never audited). Only actions that
 * really changed something are audited; a repeated request is a quiet no-op.
 *
 * <p>Audit metadata holds ids only, never content or free text.
 */
@Service
public class ModerationService {

    private static final Logger log = LoggerFactory.getLogger(ModerationService.class);

    private final StaffGuard guard;
    private final ReportService reports;
    private final StaffListingService listings;
    private final PostService posts;
    private final CommentService comments;
    private final UserService users;
    private final RefreshTokenRepository refreshTokens;
    private final AuditService audit;
    private final Clock clock;

    public ModerationService(StaffGuard guard, ReportService reports, StaffListingService listings, PostService posts,
                             CommentService comments, UserService users, RefreshTokenRepository refreshTokens,
                             AuditService audit, Clock clock) {
        this.guard = guard;
        this.reports = reports;
        this.listings = listings;
        this.posts = posts;
        this.comments = comments;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.audit = audit;
        this.clock = clock;
    }

    // ---- reports (moderator or admin) ----

    public ReportPageResponse listReports(UUID callerId, String status, String cursor, Integer limit) {
        guard.requireStaff(callerId);
        return reports.list(status, cursor, limit);
    }

    public void resolveReport(UUID callerId, UUID reportId, String resolution, ClientInfo client) {
        User staff = guard.requireStaff(callerId);
        ReportResolution done = reports.resolve(staff.id(), reportId, resolution);
        audit.record(AuditEvent.REPORT_RESOLVED, staff.id(), client,
                Map.of("reportId", reportId.toString(), "resolution", done.name()));
    }

    // ---- listings (read only, not audited) ----

    /** Hidden posts, for moderators and admins. */
    public StaffPostPageResponse listPosts(UUID callerId, String status, String cursor, Integer limit) {
        guard.requireStaff(callerId);
        return listings.hiddenPosts(status, cursor, limit);
    }

    /** Hidden comments, for moderators and admins. */
    public StaffCommentPageResponse listComments(UUID callerId, String status, String cursor, Integer limit) {
        guard.requireStaff(callerId);
        return listings.hiddenComments(status, cursor, limit);
    }

    /** Accounts by status, <b>admins only</b>: moderators cannot act on accounts, so they do not get the list. */
    public StaffUserPageResponse listUsers(UUID callerId, String status, String query, String cursor, Integer limit) {
        guard.requireAdmin(callerId);
        return listings.users(status, query, cursor, limit);
    }

    // ---- content (moderator or admin) ----

    public void hidePost(UUID callerId, UUID postId, ClientInfo client) {
        User staff = guard.requireStaff(callerId);
        PostService.Moderated result = posts.hide(postId);
        auditPost(AuditEvent.POST_HIDDEN, staff, result, client);
    }

    public void unhidePost(UUID callerId, UUID postId, ClientInfo client) {
        User staff = guard.requireStaff(callerId);
        PostService.Moderated result = posts.unhide(postId);
        auditPost(AuditEvent.POST_UNHIDDEN, staff, result, client);
    }

    public void hideComment(UUID callerId, UUID commentId, ClientInfo client) {
        User staff = guard.requireStaff(callerId);
        CommentService.Moderated result = comments.hide(commentId);
        auditComment(AuditEvent.COMMENT_HIDDEN, staff, result, client);
    }

    public void unhideComment(UUID callerId, UUID commentId, ClientInfo client) {
        User staff = guard.requireStaff(callerId);
        CommentService.Moderated result = comments.unhide(commentId);
        auditComment(AuditEvent.COMMENT_UNHIDDEN, staff, result, client);
    }

    // ---- accounts (admin only) ----

    /**
     * Suspends an account. Effects, all immediate: the account's access tokens stop working (the token check
     * sees the status on every request), every refresh token is revoked, tokens issued before now stay void
     * even after a later reinstatement, and the account's posts, comments and profile disappear from every
     * read. Posts and comments are kept, not deleted.
     *
     * <p>Refresh tokens are revoked even when the account was already suspended, so repeating the request
     * repairs a half-finished earlier attempt.
     */
    public void suspendUser(UUID callerId, UUID targetId, ClientInfo client) {
        User admin = guard.requireAdmin(callerId);
        if (admin.id().equals(targetId)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "You cannot suspend yourself.");
        }
        boolean changed = users.suspend(targetId);   // 404 unknown or deleted; 403 for an admin account
        int revoked = refreshTokens.revokeAllForUser(targetId, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        log.info("user_suspended targetId={} byAdminId={} changed={} refreshTokensRevoked={}",
                targetId, admin.id(), changed, revoked);
        if (changed) {
            audit.record(AuditEvent.USER_SUSPENDED, admin.id(), client, Map.of("targetUserId", targetId.toString()));
        }
    }

    public void reinstateUser(UUID callerId, UUID targetId, ClientInfo client) {
        User admin = guard.requireAdmin(callerId);
        boolean changed = users.reinstate(targetId);   // 404 unknown or deleted
        log.info("user_reinstated targetId={} byAdminId={} changed={}", targetId, admin.id(), changed);
        if (changed) {
            audit.record(AuditEvent.USER_REINSTATED, admin.id(), client, Map.of("targetUserId", targetId.toString()));
        }
    }

    // ---- helpers ----

    private void auditPost(AuditEvent event, User staff, PostService.Moderated result, ClientInfo client) {
        log.info("post_moderated event={} postId={} byUserId={} changed={}", event, result.postId(), staff.id(), result.changed());
        if (result.changed()) {
            audit.record(event, staff.id(), client,
                    Map.of("postId", result.postId().toString(), "authorId", result.authorId().toString()));
        }
    }

    private void auditComment(AuditEvent event, User staff, CommentService.Moderated result, ClientInfo client) {
        log.info("comment_moderated event={} commentId={} byUserId={} changed={}", event, result.commentId(), staff.id(), result.changed());
        if (result.changed()) {
            audit.record(event, staff.id(), client,
                    Map.of("commentId", result.commentId().toString(),
                            "postId", result.postId().toString(),
                            "authorId", result.authorId().toString()));
        }
    }
}
