package io.github.stoicmonkie.campuswari.post;

import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.common.Paging;
import io.github.stoicmonkie.campuswari.common.TextChecks;
import io.github.stoicmonkie.campuswari.common.TextRules;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.EmailNotVerifiedException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.ForbiddenException;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.media.UploadClaims;
import io.github.stoicmonkie.campuswari.media.UploadPurpose;
import io.github.stoicmonkie.campuswari.moderation.BlockService;
import io.github.stoicmonkie.campuswari.post.dto.AuthorResponse;
import io.github.stoicmonkie.campuswari.post.dto.PostPageResponse;
import io.github.stoicmonkie.campuswari.post.dto.PostResponse;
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
 * Posts and the feed.
 *
 * <p><b>Who the caller is comes from the verified token, never from the request.</b> Every method takes
 * the caller's id, and the role is read from the database (not from the token's {@code role} claim,
 * which is up to 15 minutes old), so a demoted moderator loses the power at once.
 *
 * <p><b>Object-level authorisation</b> (the "IDOR" class of bug: acting on someone else's object by
 * guessing its id) lives here, in the service, so no controller can forget it. Deleting checks that the
 * caller is the author or a moderator/admin on <i>every</i> call.
 */
@Service
@Transactional(readOnly = true)
public class PostService {

    private static final Logger log = LoggerFactory.getLogger(PostService.class);

    static final int CONTENT_MAX = 2000;
    static final int DEFAULT_LIMIT = Paging.DEFAULT_LIMIT;
    static final int MAX_LIMIT = Paging.MAX_LIMIT;

    private final PostRepository posts;
    private final UserService users;
    private final BlockService blocks;
    private final UploadClaims uploads;

    public PostService(PostRepository posts, UserService users, BlockService blocks, UploadClaims uploads) {
        this.posts = posts;
        this.users = users;
        this.blocks = blocks;
        this.uploads = uploads;
    }

    // ---- create ----

    /** A text-only post. */
    @Transactional
    public PostResponse create(UUID authorId, String rawContent) {
        return create(authorId, rawContent, null);
    }

    /**
     * @param imageUploadId a READY, unused POST_IMAGE upload owned by the author, or null. It is claimed in this
     *                      same transaction, so a post that fails to save never uses up the upload.
     */
    @Transactional
    public PostResponse create(UUID authorId, String rawContent, UUID imageUploadId) {
        User author = users.getActiveUser(authorId);
        if (!author.isEmailVerified()) {
            // Login already requires this; checked again here so a future token path cannot skip it.
            throw new EmailNotVerifiedException();
        }
        String content = TextRules.clean("content", rawContent, true);
        if (isBlank(content)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "content must not be blank.");
        }
        if (TextChecks.length(content) > CONTENT_MAX) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    "content must be at most " + CONTENT_MAX + " characters.");
        }
        String imageUrl = imageUploadId == null ? null : uploads.claim(author.id(), imageUploadId, UploadPurpose.POST_IMAGE);
        UUID id = posts.insert(author.id(), content, imageUrl);
        log.info("post_created postId={} authorId={}", id, author.id());
        return toResponse(posts.findLive(id, author.id()).orElseThrow());
    }

    // ---- read ----

    // Reads do not re-load the caller: AccountStateJwtDecoder already rejects tokens of suspended or
    // deleted accounts on every request.

    public PostResponse get(UUID viewerId, UUID postId) {
        return posts.findLive(postId, viewerId).map(PostService::toResponse).orElseThrow(PostService::postNotFound);
    }

    public PostPageResponse feed(UUID viewerId, String rawCursor, Integer rawLimit) {
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = clampLimit(rawLimit);
        return page(posts.feed(viewerId, after, limit + 1), limit);
    }

    public PostPageResponse byAuthor(UUID viewerId, String rawUsername, String rawCursor, Integer rawLimit) {
        User author = users.getPublicProfile(rawUsername);   // unknown, suspended and deleted all give 404
        blocks.requireNoBlock(viewerId, author.id());        // a block in either direction gives the same 404
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = clampLimit(rawLimit);
        return page(posts.byAuthor(author.id(), viewerId, after, limit + 1), limit);
    }

    // ---- called by the comment feature (it must not touch our repository) ----

    /**
     * Counts a new comment against a post <i>and</i> checks that the viewer may see the post (live, and
     * no block either way with its author), in one atomic statement. Throws 404 if not. Must run in the
     * same transaction as the comment insert, so a comment that fails or is refused is never counted.
     */
    @Transactional
    public void commentAdded(UUID viewerId, UUID postId) {
        if (!posts.incrementCommentCountIfLive(postId, viewerId)) {
            throw postNotFound();
        }
    }

    /** Takes a removed (previously visible) comment off the post's counter. The post may itself be gone. */
    @Transactional
    public void commentRemoved(UUID postId) {
        posts.decrementCommentCount(postId);
    }

    /** Puts a comment that became visible again (unhidden by a moderator) back on the counter. */
    @Transactional
    public void commentRestored(UUID postId) {
        posts.incrementCommentCount(postId);
    }

    /** 404 unless this reader may see the post (visible, live author, no block either way). */
    public void requireLive(UUID viewerId, UUID postId) {
        if (!posts.isLive(postId, viewerId)) {
            throw postNotFound();
        }
    }

    // ---- delete ----

    /**
     * What a successful delete did, so the caller can leave an audit trail <i>after</i> this
     * transaction has committed (an audit failure must never undo or block a delete).
     *
     * @param byModerator true when someone other than the author deleted it
     */
    public record Deletion(UUID postId, UUID authorId, UUID deletedBy, boolean byModerator) {
    }

    @Transactional
    public Deletion delete(UUID callerId, UUID postId) {
        User caller = users.getActiveUser(callerId);
        var post = posts.findOwnership(postId).orElseThrow(PostService::postNotFound);
        boolean isAuthor = post.authorId().equals(caller.id());
        boolean isModerator = caller.role() == Role.MODERATOR || caller.role() == Role.ADMIN;

        if ("DELETED".equals(post.status())) {
            throw postNotFound();
        }
        if (!isAuthor && !isModerator) {
            // A visible post is public, so its existence is no secret and 403 is honest. A hidden
            // (moderated) post is not public: to everyone but its author and moderators it does not exist.
            // Likewise a post whose author has a block with the caller does not exist for the caller.
            if ("VISIBLE".equals(post.status()) && !blocks.isBlockedEitherWay(caller.id(), post.authorId())) {
                throw new ForbiddenException("You can only delete your own posts.");
            }
            throw postNotFound();
        }
        if (!posts.softDelete(postId)) {
            throw postNotFound();   // lost a race with another delete
        }
        log.info("post_deleted postId={} byUserId={} asModerator={}", postId, caller.id(), !isAuthor);
        return new Deletion(postId, post.authorId(), caller.id(), !isAuthor);
    }

    // ---- moderation (called by ModerationService, which has already checked the caller is staff) ----

    /**
     * @param changed false if the post was already in the wanted state (a repeat request)
     */
    public record Moderated(UUID postId, UUID authorId, boolean changed) {
    }

    /** VISIBLE becomes HIDDEN. A deleted or unknown post is 404; hiding twice is a no-op. */
    @Transactional
    public Moderated hide(UUID postId) {
        var post = posts.findOwnership(postId).orElseThrow(PostService::postNotFound);
        if ("DELETED".equals(post.status())) {
            throw postNotFound();
        }
        return new Moderated(postId, post.authorId(), posts.changeStatus(postId, "VISIBLE", "HIDDEN"));
    }

    /** HIDDEN becomes VISIBLE. A deleted or unknown post is 404; unhiding twice is a no-op. */
    @Transactional
    public Moderated unhide(UUID postId) {
        var post = posts.findOwnership(postId).orElseThrow(PostService::postNotFound);
        if ("DELETED".equals(post.status())) {
            throw postNotFound();
        }
        return new Moderated(postId, post.authorId(), posts.changeStatus(postId, "HIDDEN", "VISIBLE"));
    }

    // ---- helpers ----

    static boolean isBlank(String text) {
        return TextChecks.isBlank(text);
    }

    static int clampLimit(Integer requested) {
        return Paging.clampLimit(requested);
    }

    /**
     * The query asked for one row more than the page size. If it came back, there is a next page, and
     * the cursor points at the last row we actually return (not the extra one).
     */
    private static PostPageResponse page(List<PostView> rows, int limit) {
        boolean hasMore = rows.size() > limit;
        List<PostView> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String next = null;
        if (hasMore) {
            PostView last = pageRows.get(pageRows.size() - 1);
            next = new Cursor(last.createdAt(), last.id()).encode();
        }
        return new PostPageResponse(pageRows.stream().map(PostService::toResponse).toList(), next);
    }

    private static PostResponse toResponse(PostView v) {
        return new PostResponse(
                v.id(),
                new AuthorResponse(v.authorId(), v.authorUsername(), v.authorDisplayName(), v.authorAvatarUrl()),
                v.content(), v.imageUrl(), v.likeCount(), v.commentCount(), v.likedByMe(), v.createdAt());
    }

    private static NotFoundException postNotFound() {
        return new NotFoundException("Post not found.");
    }
}
