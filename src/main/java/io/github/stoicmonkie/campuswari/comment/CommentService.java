package io.github.stoicmonkie.campuswari.comment;

import io.github.stoicmonkie.campuswari.comment.dto.CommentPageResponse;
import io.github.stoicmonkie.campuswari.comment.dto.CommentResponse;
import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.common.Paging;
import io.github.stoicmonkie.campuswari.common.TextChecks;
import io.github.stoicmonkie.campuswari.common.TextRules;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.EmailNotVerifiedException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.ForbiddenException;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.moderation.BlockService;
import io.github.stoicmonkie.campuswari.post.PostService;
import io.github.stoicmonkie.campuswari.post.dto.AuthorResponse;
import io.github.stoicmonkie.campuswari.user.Role;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Comments on posts.
 *
 * <p><b>Counter rule:</b> {@code posts.comment_count} is the number of {@code VISIBLE} comments on the
 * post. It changes in the same transaction as the comment, through {@link PostService} (this feature
 * never reaches into the post repository): +1 when a comment is created, -1 when a
 * <i>visible</i> comment is deleted. Deleting a comment that is already hidden changes nothing,
 * because hiding it (Patch 9) already took it off the counter.
 *
 * <p><b>Who the caller is comes from the token.</b> The role is read from the database, not the token's
 * {@code role} claim. Object-level authorisation lives here, so no controller can forget it.
 */
@Service
@Transactional(readOnly = true)
public class CommentService {

    private static final Logger log = LoggerFactory.getLogger(CommentService.class);

    static final int CONTENT_MAX = 1000;

    private final CommentRepository comments;
    private final PostService posts;
    private final UserService users;
    private final BlockService blocks;

    public CommentService(CommentRepository comments, PostService posts, UserService users, BlockService blocks) {
        this.comments = comments;
        this.posts = posts;
        this.users = users;
        this.blocks = blocks;
    }

    // ---- create ----

    @Transactional
    public CommentResponse create(UUID authorId, UUID postId, String rawContent) {
        User author = users.getActiveUser(authorId);
        if (!author.isEmailVerified()) {
            throw new EmailNotVerifiedException();
        }
        String content = TextRules.clean("content", rawContent, true);
        if (TextChecks.isBlank(content)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "content must not be blank.");
        }
        if (TextChecks.length(content) > CONTENT_MAX) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    "content must be at most " + CONTENT_MAX + " characters.");
        }
        // First: count it against the post, which also proves the post is live (404 otherwise) and locks
        // its row. If anything below fails, the whole transaction rolls back and the count with it.
        posts.commentAdded(author.id(), postId);
        UUID id = comments.insert(postId, author.id(), content);
        log.info("comment_created commentId={} postId={} authorId={}", id, postId, author.id());
        return toResponse(comments.findVisible(id).orElseThrow());
    }

    // ---- read ----

    // Reads do not re-load the caller: AccountStateJwtDecoder already rejects tokens of suspended or
    // deleted accounts on every request.

    public CommentPageResponse list(UUID viewerId, UUID postId, String rawCursor, Integer rawLimit) {
        // A missing, deleted, hidden or suspended-author post, or one blocked either way, has no comments to see.
        posts.requireLive(viewerId, postId);
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = Paging.clampLimit(rawLimit);
        return page(comments.forPost(viewerId, postId, after, limit + 1), limit);
    }

    // ---- delete ----

    /**
     * What a successful delete did, so the caller can leave an audit trail <i>after</i> this
     * transaction has committed (an audit failure must never undo or block a delete).
     *
     * @param byModerator true when someone other than the author deleted it
     */
    public record Deletion(UUID commentId, UUID postId, UUID authorId, UUID deletedBy, boolean byModerator) {
    }

    @Transactional
    public Deletion delete(UUID callerId, UUID commentId) {
        User caller = users.getActiveUser(callerId);
        var comment = comments.lockOwnership(commentId).orElseThrow(CommentService::commentNotFound);
        boolean isAuthor = comment.authorId().equals(caller.id());
        boolean isModerator = caller.role() == Role.MODERATOR || caller.role() == Role.ADMIN;

        if ("DELETED".equals(comment.status())) {
            throw commentNotFound();
        }
        if (!isAuthor && !isModerator) {
            // The author of the post has no special power over comments on it; only staff do. A visible
            // comment is public, so 403 is honest; a hidden one does not exist for anyone else, and neither
            // does one whose author has a block with the caller.
            if ("VISIBLE".equals(comment.status()) && !blocks.isBlockedEitherWay(caller.id(), comment.authorId())) {
                throw new ForbiddenException("You can only delete your own comments.");
            }
            throw commentNotFound();
        }
        comments.markDeleted(commentId);
        if ("VISIBLE".equals(comment.status())) {
            posts.commentRemoved(comment.postId());
        }
        log.info("comment_deleted commentId={} postId={} byUserId={} asModerator={}",
                commentId, comment.postId(), caller.id(), !isAuthor);
        return new Deletion(commentId, comment.postId(), comment.authorId(), caller.id(), !isAuthor);
    }

    /** 404 unless this reader may see the comment (used before accepting a report about it). */
    public void requireVisibleTo(UUID viewerId, UUID commentId) {
        if (!comments.isVisibleTo(commentId, viewerId)) {
            throw commentNotFound();
        }
    }

    // ---- moderation (called by ModerationService, which has already checked the caller is staff) ----

    /**
     * @param changed false if the comment was already in the wanted state (a repeat request)
     */
    public record Moderated(UUID commentId, UUID postId, UUID authorId, boolean changed) {
    }

    /**
     * VISIBLE becomes HIDDEN and the comment comes off the post's counter, in one transaction under the
     * comment's row lock, so the rule "count = visible comments" holds even if two moderators race.
     */
    @Transactional
    public Moderated hide(UUID commentId) {
        var comment = comments.lockOwnership(commentId).orElseThrow(CommentService::commentNotFound);
        if ("DELETED".equals(comment.status())) {
            throw commentNotFound();
        }
        boolean changed = "VISIBLE".equals(comment.status());
        if (changed) {
            comments.setStatus(commentId, "HIDDEN");
            posts.commentRemoved(comment.postId());
        }
        return new Moderated(commentId, comment.postId(), comment.authorId(), changed);
    }

    /** HIDDEN becomes VISIBLE and the comment goes back on the counter. */
    @Transactional
    public Moderated unhide(UUID commentId) {
        var comment = comments.lockOwnership(commentId).orElseThrow(CommentService::commentNotFound);
        if ("DELETED".equals(comment.status())) {
            throw commentNotFound();
        }
        boolean changed = "HIDDEN".equals(comment.status());
        if (changed) {
            comments.setStatus(commentId, "VISIBLE");
            posts.commentRestored(comment.postId());
        }
        return new Moderated(commentId, comment.postId(), comment.authorId(), changed);
    }

    // ---- helpers ----

    /** Same idea as the feed: one row more than the page size was asked for; if it came back, there is a next page. */
    private static CommentPageResponse page(List<CommentView> rows, int limit) {
        boolean hasMore = rows.size() > limit;
        List<CommentView> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String next = null;
        if (hasMore) {
            CommentView last = pageRows.get(pageRows.size() - 1);
            next = new Cursor(last.createdAt(), last.id()).encode();
        }
        return new CommentPageResponse(pageRows.stream().map(CommentService::toResponse).toList(), next);
    }

    private static CommentResponse toResponse(CommentView v) {
        return new CommentResponse(v.id(), v.postId(),
                new AuthorResponse(v.authorId(), v.authorUsername(), v.authorDisplayName(), v.authorAvatarUrl()),
                v.content(), v.createdAt());
    }

    private static NotFoundException commentNotFound() {
        return new NotFoundException("Comment not found.");
    }
}
