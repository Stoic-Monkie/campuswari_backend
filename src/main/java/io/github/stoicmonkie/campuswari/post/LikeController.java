package io.github.stoicmonkie.campuswari.post;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.common.CurrentUser;
import io.github.stoicmonkie.campuswari.post.dto.LikeStateResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * {@code PUT} likes, {@code DELETE} unlikes; both answer 200 with the caller's new state and the
 * post's count. Every endpoint requires a valid access token (see {@code SecurityConfig}), and the
 * per-account limit is applied here because the per-address filter only covers {@code /api/auth}.
 */
@RestController
public class LikeController {

    private final LikeService likes;
    private final RateLimits limits;

    public LikeController(LikeService likes, RateLimits limits) {
        this.likes = likes;
        this.limits = limits;
    }

    @PutMapping("/api/posts/{id}/like")
    public LikeStateResponse like(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.LIKE_USER, "u:" + userId, ClientInfo.from(http));
        return likes.like(userId, id);
    }

    @DeleteMapping("/api/posts/{id}/like")
    public LikeStateResponse unlike(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, HttpServletRequest http) {
        UUID userId = CurrentUser.id(jwt);
        limits.enforce(RateRule.LIKE_USER, "u:" + userId, ClientInfo.from(http));
        return likes.unlike(userId, id);
    }
}
