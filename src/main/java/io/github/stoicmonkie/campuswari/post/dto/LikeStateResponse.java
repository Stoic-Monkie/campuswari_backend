package io.github.stoicmonkie.campuswari.post.dto;

/**
 * The result of liking or unliking: the caller's own state and the post's total. It names nobody
 * else, so the endpoints cannot be used to find out who liked a post.
 */
public record LikeStateResponse(boolean likedByMe, int likeCount) {
}
