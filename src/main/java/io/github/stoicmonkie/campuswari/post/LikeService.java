package io.github.stoicmonkie.campuswari.post;

import io.github.stoicmonkie.campuswari.exception.EmailNotVerifiedException;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.post.dto.LikeStateResponse;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Liking and unliking. Both are <b>idempotent</b>: doing the same thing twice leaves the same result
 * and the same count, so a client that retries after a dropped connection cannot corrupt anything.
 *
 * <p>The invariant, checked by the concurrency tests: {@code posts.like_count} always equals the
 * number of rows in {@code post_likes} for that post.
 *
 * <p>The caller is the token's user, never a request field, so nobody can like or unlike on behalf of
 * someone else.
 */
@Service
@Transactional
public class LikeService {

    private final PostRepository posts;
    private final LikeRepository likes;
    private final UserService users;

    public LikeService(PostRepository posts, LikeRepository likes, UserService users) {
        this.posts = posts;
        this.likes = likes;
        this.users = users;
    }

    public LikeStateResponse like(UUID userId, UUID postId) {
        User user = users.getActiveUser(userId);
        if (!user.isEmailVerified()) {
            throw new EmailNotVerifiedException();   // same rule as posting; login already requires it
        }
        requireLivePost(user.id(), postId);
        if (likes.insert(postId, user.id())) {
            likes.addToLikeCount(postId, 1);
        }
        return new LikeStateResponse(true, likes.likeCount(postId));
    }

    public LikeStateResponse unlike(UUID userId, UUID postId) {
        User user = users.getActiveUser(userId);
        requireLivePost(user.id(), postId);
        if (likes.delete(postId, user.id())) {
            likes.addToLikeCount(postId, -1);
        }
        return new LikeStateResponse(false, likes.likeCount(postId));
    }

    /**
     * A missing, deleted, hidden or suspended-author post, or one whose author has a block with this
     * user (either direction), is just "not found". If the post disappears
     * between this check and the insert, the like row is still added together with its count, so the
     * invariant holds; the like is simply on a post nobody can see.
     */
    private void requireLivePost(UUID viewerId, UUID postId) {
        if (!posts.isLive(postId, viewerId)) {
            throw new NotFoundException("Post not found.");
        }
    }
}
