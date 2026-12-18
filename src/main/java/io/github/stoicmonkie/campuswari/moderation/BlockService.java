package io.github.stoicmonkie.campuswari.moderation;

import io.github.stoicmonkie.campuswari.moderation.dto.BlockedUserPageResponse;
import io.github.stoicmonkie.campuswari.moderation.dto.BlockedUserResponse;
import io.github.stoicmonkie.campuswari.common.Cursor;
import io.github.stoicmonkie.campuswari.common.Paging;
import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Blocking, and the questions the other features ask about blocks.
 *
 * <p><b>Blocks hide both ways</b> and look like "does not exist": a blocked person gets the same 404 they
 * would get for a deleted post or an unknown username, so they cannot tell they were blocked.
 *
 * <p>The caller is always the token's user. Blocking and unblocking are <b>idempotent</b>: repeating
 * either leaves the same result, so a client that retries cannot break anything.
 *
 * <p>The query filtering itself lives in {@link BlockFilter} (one SQL fragment used by the post and
 * comment queries); this class is for the checks that are not list queries.
 */
@Service
@Transactional(readOnly = true)
public class BlockService {

    private static final Logger log = LoggerFactory.getLogger(BlockService.class);

    private final BlockRepository blocks;
    private final UserService users;

    public BlockService(BlockRepository blocks, UserService users) {
        this.blocks = blocks;
        this.users = users;
    }

    @Transactional
    public void block(UUID callerId, UUID targetId) {
        User caller = users.getActiveUser(callerId);
        if (caller.id().equals(targetId)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "You cannot block yourself.");
        }
        User target = users.getActiveUserById(targetId);   // unknown, suspended, deleted: 404
        if (blocks.insert(caller.id(), target.id())) {
            log.info("user_blocked blockerId={} blockedId={}", caller.id(), target.id());
        }
    }

    /**
     * Removes the caller's own block of {@code targetId}. Works for any id, even one that does not exist,
     * and always answers the same: nothing here tells the caller anything about other accounts.
     */
    @Transactional
    public void unblock(UUID callerId, UUID targetId) {
        User caller = users.getActiveUser(callerId);
        if (blocks.delete(caller.id(), targetId)) {
            log.info("user_unblocked blockerId={} blockedId={}", caller.id(), targetId);
        }
    }

    /** The people the caller blocked. Needed because a blocked person's profile is hidden, so the id would be lost. */
    public BlockedUserPageResponse list(UUID callerId, String rawCursor, Integer rawLimit) {
        Cursor after = Cursor.decodeNullable(rawCursor);
        int limit = Paging.clampLimit(rawLimit);
        List<BlockedUserView> rows = blocks.listBlockedBy(callerId, after, limit + 1);

        boolean hasMore = rows.size() > limit;
        List<BlockedUserView> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String next = null;
        if (hasMore) {
            BlockedUserView last = pageRows.get(pageRows.size() - 1);
            next = new Cursor(last.blockedAt(), last.id()).encode();
        }
        return new BlockedUserPageResponse(pageRows.stream()
                .map(v -> new BlockedUserResponse(v.id(), v.username(), v.displayName(), v.avatarUrl(), v.blockedAt()))
                .toList(), next);
    }

    /** Whether either user has blocked the other. */
    public boolean isBlockedEitherWay(UUID a, UUID b) {
        return blocks.existsEitherWay(a, b);
    }

    /** 404 "User not found." if either user has blocked the other. For profile-style lookups by username. */
    public void requireNoBlock(UUID viewerId, UUID otherUserId) {
        if (!viewerId.equals(otherUserId) && blocks.existsEitherWay(viewerId, otherUserId)) {
            throw new NotFoundException("User not found.");
        }
    }
}
