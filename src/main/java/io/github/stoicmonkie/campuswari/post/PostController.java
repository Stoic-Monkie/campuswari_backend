package io.github.stoicmonkie.campuswari.post;

import io.github.stoicmonkie.campuswari.abuse.RateLimits;
import io.github.stoicmonkie.campuswari.abuse.RateRule;
import io.github.stoicmonkie.campuswari.audit.AuditEvent;
import io.github.stoicmonkie.campuswari.audit.AuditService;
import io.github.stoicmonkie.campuswari.auth.ClientInfo;
import io.github.stoicmonkie.campuswari.exception.UnauthorizedException;
import io.github.stoicmonkie.campuswari.post.dto.CreatePostRequest;
import io.github.stoicmonkie.campuswari.post.dto.PostPageResponse;
import io.github.stoicmonkie.campuswari.post.dto.PostResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

/**
 * Every endpoint requires a valid access token (see {@code SecurityConfig}: {@code anyRequest().authenticated()}).
 * The caller's id always comes from the token. No endpoint accepts a user id to act as.
 *
 * <p>The per-account rate limit on creating posts runs here, keyed by the caller's id, because the
 * per-address filter only covers {@code /api/auth}.
 */
@RestController
public class PostController {

    private final PostService posts;
    private final RateLimits limits;
    private final AuditService audit;

    public PostController(PostService posts, RateLimits limits, AuditService audit) {
        this.posts = posts;
        this.limits = limits;
        this.audit = audit;
    }

    @PostMapping("/api/posts")
    public ResponseEntity<PostResponse> create(@AuthenticationPrincipal Jwt jwt,
                                               @Valid @RequestBody CreatePostRequest request,
                                               HttpServletRequest http) {
        UUID userId = currentUserId(jwt);
        limits.enforce(RateRule.POST_CREATE_USER, "u:" + userId, ClientInfo.from(http));
        PostResponse created = posts.create(userId, request.content(), request.imageUploadId());
        return ResponseEntity.created(URI.create("/api/posts/" + created.id())).body(created);
    }

    @GetMapping("/api/posts/{id}")
    public PostResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return posts.get(currentUserId(jwt), id);
    }

    @DeleteMapping("/api/posts/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                                       HttpServletRequest http) {
        PostService.Deletion deletion = posts.delete(currentUserId(jwt), id);
        if (deletion.byModerator()) {
            // After the service's transaction has committed: moderators acting on other people's
            // content always leave a trace, and a failed audit write cannot undo the delete.
            audit.record(AuditEvent.POST_DELETED_BY_MODERATOR, deletion.deletedBy(), ClientInfo.from(http),
                    Map.of("postId", deletion.postId().toString(), "authorId", deletion.authorId().toString()));
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/posts")
    public PostPageResponse feed(@AuthenticationPrincipal Jwt jwt,
                                 @RequestParam(required = false) String cursor,
                                 @RequestParam(required = false) Integer limit) {
        return posts.feed(currentUserId(jwt), cursor, limit);
    }

    @GetMapping("/api/users/{username}/posts")
    public PostPageResponse byUser(@AuthenticationPrincipal Jwt jwt, @PathVariable String username,
                                   @RequestParam(required = false) String cursor,
                                   @RequestParam(required = false) Integer limit) {
        return posts.byAuthor(currentUserId(jwt), username, cursor, limit);
    }

    private static UUID currentUserId(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException e) {
            throw new UnauthorizedException("Authentication is required.");
        }
    }
}
